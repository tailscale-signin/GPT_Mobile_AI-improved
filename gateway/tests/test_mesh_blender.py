"""Host admission regressions plus opt-in real Blender integration tests."""
from io import BytesIO
import json
import os
from pathlib import Path
import struct
import sys
import tempfile
import unittest
from unittest.mock import patch
from xml.etree import ElementTree
from zipfile import ZipFile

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
                    self.assertNotIn('API_TOKEN', create.call_args.kwargs['env'])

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
