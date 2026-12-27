"""Host admission regressions plus opt-in real Blender integration tests."""
from contextlib import contextmanager
import errno
from io import BytesIO
import json
import os
from pathlib import Path
import runpy
import struct
import sys
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch
from xml.etree import ElementTree
from zipfile import ZipFile
import zlib

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from v14 import mesh_blender as worker


def tetrahedron(change=None):
    # Four consistently wound triangles. Generated here so no network or asset license is required.
    positions = struct.pack('<12f', -1, -1, -1, 1, -1, -1, 0, 1, -1, 0, 0, 1)
    indices = struct.pack('<12H', 0, 2, 1, 0, 1, 3, 1, 2, 3, 2, 0, 3)
    raw = positions + indices
    doc = dict(asset={'version': '2.0'}, buffers=[dict(byteLength=len(raw))],
               bufferViews=[dict(buffer=0, byteLength=len(positions)),
                            dict(buffer=0, byteOffset=len(positions), byteLength=len(indices))],
               accessors=[dict(bufferView=0, componentType=5126, count=4, type='VEC3',
                               min=[-1, -1, -1], max=[1, 1, 1]),
                          dict(bufferView=1, componentType=5123, count=12, type='SCALAR')],
               meshes=[dict(primitives=[dict(attributes={'POSITION': 0}, indices=1, material=0)])],
               materials=[dict(pbrMetallicRoughness=dict(baseColorFactor=[.5, .1, .05, 1]))],
               nodes=[dict(mesh=0)], scenes=[dict(nodes=[0])], scene=0)
    if change:
        change(doc)
    header = json.dumps(doc).encode()
    header += b' ' * (-len(header) % 4)
    return (struct.pack('<4sIII4s', b'glTF', 2, len(header) + len(raw) + 28, len(header), b'JSON') +
            header + struct.pack('<I4s', len(raw), b'BIN\0') + raw)


class AdmissionTests(unittest.TestCase):
    def test_glb_admission(self):
        meta = worker.validate_glb(tetrahedron())
        self.assertEqual((meta['triangles'], meta['vertices'], meta['materials']), (4, 4, 1))

    def test_rejects_nonfinite_vertices_and_indices_beyond_vertex_buffer(self):
        data = tetrahedron()
        first_position = 28 + struct.unpack_from('<I', data, 12)[0]
        corrupt = data[:first_position] + struct.pack('<f', float('nan')) + data[first_position + 4:]
        for model in (corrupt, data[:-2] + struct.pack('<H', 4)):
            with self.assertRaises(worker.BlenderError):
                worker.validate_glb(model)

    def test_rejects_external_resources_invalid_counts_and_cycles_before_starting(self):
        invalid = [
            lambda d: d['buffers'][0].update(uri='file:///private.glb'),
            lambda d: d.update(images=[dict(uri='https://example.invalid/test.png')]),
            lambda d: d['nodes'][0].update(children=[0]),
            lambda d: d['bufferViews'][0].update(byteLength=2**32),
            lambda d: d['accessors'][1].update(count=2**31),
            lambda d: d['accessors'][0].update(bufferView=-1),
            lambda d: d['meshes'][0]['primitives'][0].update(mode=1),
            lambda d: d['meshes'][0].update(primitives=[]),
            lambda d: d.update(images=[dict(bufferView=0, mimeType='image/png')]),
        ]
        with patch.object(worker, '_run') as start:
            for data in [b'glTF', tetrahedron()[:-1], b'not a mesh' * 20] + [tetrahedron(f) for f in invalid]:
                with self.assertRaises(worker.BlenderError):
                    worker.process_glb(data, 'render')
            start.assert_not_called()

    def test_only_bounded_numeric_options(self):
        for operation, settings in [('render', {'samples': True}), ('render', {'device': 'fake'}),
                                    ('bake', {'size': 2049}), ('remesh', {'targetTriangles': -1}),
                                    ('obj', {'path': 'somewhere'}), ('lod', {'targetTriangles': 100.5}),
                                    ('turntable', {'frames': 49}), ('render', {'frames': 8}), ('script', {})]:
            with self.subTest(operation=operation, settings=settings), self.assertRaises(worker.BlenderError):
                worker.validate_options(operation, settings)
        self.assertEqual(worker.validate_options('turntable')['frames'], 16)

    def test_disabled_worker_and_early_cancel(self):
        with patch.dict(os.environ, NEXUS_BLENDER='relative-command'):
            self.assertFalse(worker.blender_available())
            with self.assertRaisesRegex(worker.BlenderError, 'Install Blender'):
                worker.process_glb(tetrahedron(), 'render')
            with self.assertRaisesRegex(worker.BlenderError, 'cancelled'):
                worker.process_glb(tetrahedron(), 'obj', cancelled=lambda: True)

    def test_cancel_during_validation_does_not_launch_blender(self):
        cancelled = False
        validate = worker.validate_glb

        def revoke(data):
            nonlocal cancelled
            result = validate(data)
            cancelled = True
            return result

        with patch.object(worker, 'validate_glb', revoke), patch.object(worker, '_executable', return_value='blender'), \
                patch.object(worker, '_run') as run:
            with self.assertRaisesRegex(worker.BlenderError, 'cancelled'):
                worker.process_glb(tetrahedron(), 'render', cancelled=lambda: cancelled)
            run.assert_not_called()

    def test_forced_exit_never_replays_or_publishes_an_incomplete_result(self):
        def killed(executable, root, cancelled):
            job = json.loads((root / 'job.json').read_text())
            self.assertEqual(job['options'], dict(device='gpu', size=1024, samples=32))
            (root / 'preview.png').write_bytes(b'PRIVATE pixels')
            (root / 'receipt.json').write_text('{"operation":')
            return -9

        with patch.object(worker, '_executable', return_value='blender'), patch.object(worker, '_run', side_effect=killed) as run:
            with self.assertRaisesRegex(worker.BlenderError, 'forcibly stopped.*lower resolution') as error:
                worker.process_glb(tetrahedron(), 'render', dict(device='gpu', size=1024, samples=32))
            run.assert_called_once()
            self.assertFalse(run.call_args.args[1].exists())
            self.assertNotIn('out of memory', str(error.exception).lower())
            self.assertNotIn('PRIVATE', str(error.exception))

    def test_resource_failures_have_distinct_recovery_steps_and_hide_private_paths(self):
        for error, guidance in [(OSError(errno.ENOMEM, 'PRIVATE'), 'memory'),
                                (MemoryError('PRIVATE'), 'memory'), (OSError(errno.ENOSPC, 'PRIVATE'), 'disk space')]:
            with self.subTest(error=error), patch.object(worker, '_executable', return_value='blender'), \
                    patch.object(worker, '_run', side_effect=error) as run:
                with self.assertRaisesRegex(worker.BlenderError, guidance) as raised:
                    worker.process_glb(tetrahedron(), 'blend')
                self.assertNotIn('PRIVATE', str(raised.exception))
                run.assert_called_once()
                self.assertFalse(run.call_args.args[1].exists())

    def test_turntable_marker_is_bounded_and_only_advances_on_new_frames(self):
        seen = []
        with tempfile.TemporaryDirectory() as folder:
            marker = Path(folder) / 'frames.done'
            poll = worker._frame_monitor(marker.parent, 8, seen.append)
            poll()  # No frame yet.
            for payload in (b'', bytes([0]), bytes([3]), bytes([3]), bytes([2]), bytes([9]),
                            bytes([5]) * 1024, bytes([6]), bytes([8]), bytes([8])):
                marker.write_bytes(payload)
                poll()
        self.assertEqual(seen, [3, 6, 8])

    def test_timeout_and_cancellation_stop_process_and_filter_environment(self):
        with tempfile.TemporaryDirectory() as folder, patch.dict(os.environ, API_TOKEN='private'):
            for timeout, cancelled in ((-1, None), (60, lambda: True)):
                with patch.object(worker.subprocess, 'Popen') as create:
                    running = create.return_value.__enter__.return_value
                    running.poll.return_value = None
                    with self.assertRaises(worker.BlenderError):
                        worker._run('blender', Path(folder), cancelled, timeout)
                    running.kill.assert_called_once()
                    running.wait.assert_called_once()
                    command = create.call_args.args[0]
                    self.assertIn('--disable-autoexec', command)
                    self.assertIn('--factory-startup', command)
                    env = create.call_args.kwargs['env']
                    self.assertNotIn('API_TOKEN', env)
                    self.assertEqual(env['MALLOC_ARENA_MAX'], '2')
                    for key in ('OPENBLAS_NUM_THREADS', 'OMP_NUM_THREADS', 'MKL_NUM_THREADS'):
                        self.assertEqual(env[key], '1')

    def test_failure_tail_is_bounded_projected_and_only_safe_advice_is_released(self):
        data = (b'PRIVATE' * 10000 + b'File "/private/name/mesh_blender_worker.py", line 42, in wavefront\n'
                b'AttributeError: Calling operator obj_export could not be found C:\\private\\file.fbx')
        tail = bytearray()
        worker._drain_output(BytesIO(data), tail)
        self.assertEqual(data[-4096:], bytes(tail))
        with tempfile.TemporaryDirectory() as folder, patch.object(worker.subprocess, 'Popen') as create:
            process = create.return_value.__enter__.return_value
            process.stdout = BytesIO(data)
            process.returncode = process.poll.return_value = 17
            with self.assertLogs(worker.__name__, 'WARNING') as log, self.assertRaisesRegex(worker.BlenderError, 'exporter') as failure:
                worker._run('blender', Path(folder), None)
            self.assertIn('worker_lines=[42]', log.output[0])
            self.assertIn('AttributeError', log.output[0])
            self.assertNotIn('private', (log.output[0] + str(failure.exception)).lower())
            self.assertNotIn('file.fbx', log.output[0])

    def test_frozen_blender_launch_restores_dll_search_before_waiting(self):
        states = []

        @contextmanager
        def isolate():
            states.append('isolated')
            yield
            states.append('restored')

        with tempfile.TemporaryDirectory() as folder, patch.object(sys, '_MEIPASS', folder, create=True), \
                patch.object(sys, 'frozen', True, create=True), patch.object(worker, 'external_dll_search', isolate), \
                patch.object(worker.subprocess, 'Popen') as create, patch.dict(os.environ, PATH=os.pathsep.join(
                    (folder, str(Path(folder) / 'lib'), '/system/blender'))):
            def spawn(*args, **kwargs):
                self.assertEqual(states, ['isolated'])
                return create.return_value

            def poll():
                self.assertEqual(states, ['isolated', 'restored'])
                return 0

            create.side_effect = spawn
            create.return_value.__enter__.return_value.poll.side_effect = poll
            worker._run('blender', Path(folder), None)
            self.assertTrue(create.return_value.__enter__.return_value.poll.called)
            self.assertEqual(create.call_args.kwargs['env']['PATH'], '/system/blender')

    def test_failed_graphics_device_reruns_only_auto_and_reports_actual_backend(self):
        with patch.dict(sys.modules, bpy=SimpleNamespace(), mathutils=SimpleNamespace(Vector=None)):
            script = runpy.run_path(str(worker._WORKER))
        unavailable = script['MissingGPU']
        run = script['render_device']
        scene = SimpleNamespace(cycles=SimpleNamespace(device='GPU'))
        calls = []

        def draw():
            calls.append(scene.cycles.device)
            if scene.cycles.device == 'GPU':
                raise unavailable()

        with self.assertRaises(unavailable):
            run(scene, 'gpu', 'OPTIX', 'GPU 0', draw)
        self.assertEqual(calls, ['GPU'])
        calls.clear()
        receipt = run(scene, 'auto', 'OPTIX', 'GPU 0', draw)
        self.assertEqual(calls, ['GPU', 'CPU'])
        self.assertEqual(receipt['device'], 'CPU')
        self.assertIn('OPTIX', receipt['fallbackReason'])
        receipt = run(scene, 'cpu', 'CPU', 'CPU', draw)
        self.assertIsNone(receipt['fallbackReason'])

    def test_invalid_png_or_partial_frame_sequence_is_not_released(self):
        def chunk(kind, payload):
            return struct.pack('>I', len(payload)) + kind + payload + struct.pack('>I', zlib.crc32(kind + payload))

        frame = (b'\x89PNG\r\n\x1a\n' + chunk(b'IHDR', struct.pack('>IIBBBBB', 128, 128, 8, 6, 0, 0, 0))
                 + chunk(b'IDAT', zlib.compress(bytes((128 * 4 + 1) * 128))) + chunk(b'IEND', b''))
        opts = dict(device='cpu', size=128, samples=1)
        receipt = dict(device='CPU', requestedDevice='cpu', size=128, samples=1, frames=1)
        worker._verify_render(frame, opts, receipt)
        pixels = bytes((128 * 4 + 1) * 128)
        stream = zlib.compress(pixels)
        def png(*blocks):
            return frame[:33] + b''.join(chunk(b'IDAT', block) for block in blocks) + chunk(b'IEND', b'')
        worker._verify_render(png(stream[:5], stream[5:]), opts, receipt)
        # All outer chunk checksums are valid, even when the actual pixels are incomplete.
        for broken in (stream[:-1], stream + stream, b'not compressed', zlib.compress(pixels[:-1]),
                       zlib.compress(pixels + b'\x00'), zlib.compress(pixels[:-513] + b'\x05' + bytes(512))):
            with self.assertRaisesRegex(worker.BlenderError, 'PNG'):
                worker._verify_render(png(broken), opts, receipt)
        for invalid in (frame[:-1], frame + b'trailing bytes', frame[:-5] + b'X' + frame[-4:]):
            with self.assertRaises(worker.BlenderError):
                worker._verify_render(invalid, opts, receipt)
        with self.assertRaises(worker.BlenderError):
            worker._verify_render(frame, dict(opts, device='gpu'), dict(receipt, requestedDevice='gpu'))
        with self.assertRaises(worker.BlenderError):
            worker._verify_render(frame, dict(opts, size=512), dict(receipt, size=512))
        opts.update(frames=8)
        receipt.update(frames=8)
        for count, bad_frame in [(7, False), (8, True), (8, False)]:
            data = BytesIO()
            with ZipFile(data, 'w') as archive:
                for index in range(count):
                    archive.writestr(f'frame-{index:03}.png', frame[:-2] if index == 5 and bad_frame else frame)
            if count == 8 and not bad_frame:
                worker._verify_render(data.getvalue(), opts, receipt)
            else:
                with self.assertRaises(worker.BlenderError):
                    worker._verify_render(data.getvalue(), opts, receipt)

    def test_no_receipt_does_not_publish_and_removes_private_input(self):
        with patch.object(worker, '_executable', return_value='blender'), patch.object(worker, '_run', return_value=0) as run:
            with self.assertRaisesRegex(worker.BlenderError, 'without a result'):
                worker.process_glb(tetrahedron(), 'blend')
            self.assertFalse(run.call_args.args[1].exists())


@unittest.skipUnless(os.getenv('NEXUS_TEST_BLENDER') == '1', 'Set NEXUS_TEST_BLENDER=1 for real Blender integration.')
class LocalBlenderTests(unittest.TestCase):
    def test_all_derivatives_from_real_geometry(self):
        source = tetrahedron()
        for operation in worker.BLENDER_OPERATIONS:
            with self.subTest(operation=operation):
                settings = {'render': dict(size=128, device='cpu', samples=1),
                            'turntable': dict(size=128, device='cpu', samples=1, frames=8),
                            'remesh': dict(targetTriangles=200), 'bake': dict(size=128)}.get(operation)
                data, name, mime, receipt = worker.process_glb(source, operation, settings)
                self.assertEqual(receipt['sourceTriangles'], 4)
                self.assertEqual(receipt['operation'], operation)
                self.assertEqual(receipt['bytes'], len(data))
                self.assertEqual(Path(name).name, name)
                if operation == 'render':
                    self.assertEqual(receipt['device'], 'CPU')
                    self.assertEqual(receipt['requestedDevice'], 'cpu')
                    self.assertEqual(receipt['deviceName'], 'CPU')
                    self.assertIsNone(receipt['fallbackReason'])
                    self.assertEqual(mime, 'image/png')
                    self.assertTrue(data.startswith(b'\x89PNG\r\n\x1a\n'))
                elif operation in ('turntable', 'obj', '3mf', 'usdz'):
                    with ZipFile(BytesIO(data)) as archive:
                        self.assertIsNone(archive.testzip())
                        if operation == 'turntable':
                            frames = {archive.read(n) for n in archive.namelist()}
                            self.assertEqual(len(archive.namelist()), 8)
                            self.assertGreater(len(frames), 1)
                            self.assertTrue(all(f.startswith(b'\x89PNG') for f in frames))
                        elif operation == '3mf':
                            model = ElementTree.fromstring(archive.read('3D/3dmodel.model'))
                            self.assertEqual(model.get('unit'), 'millimeter')
                            self.assertEqual(len(model.findall('.//{*}triangle')), 4)
                        elif operation == 'obj':
                            self.assertIn(b'\nf ', archive.read('model.obj'))
                            self.assertIn('model.mtl', archive.namelist())
                        else:
                            self.assertTrue(archive.namelist()[0].endswith(('.usd', '.usda', '.usdc')))
                            filename_len, extra_len = struct.unpack_from('<HH', data, 26)
                            self.assertEqual((30 + filename_len + extra_len) % 64, 0)
                elif operation == 'stl':
                    self.assertEqual(struct.unpack_from('<I', data, 80)[0], 4)
                elif operation == 'fbx':
                    self.assertTrue(data.startswith(b'Kaydara FBX Binary'))
                elif operation == 'blend':
                    self.assertTrue(data.startswith(b'BLENDER'))
                else:
                    meta = worker.validate_glb(data)
                    if operation == 'bake':
                        self.assertEqual(meta['textures'], 1)
                    elif operation == 'remesh':
                        self.assertNotEqual(meta['triangles'], 4)
                        reduced, _, _, _ = worker.process_glb(data, 'lod', dict(targetTriangles=100))
                        self.assertLess(worker.validate_glb(reduced)['triangles'], meta['triangles'])


if __name__ == '__main__':
    unittest.main()
