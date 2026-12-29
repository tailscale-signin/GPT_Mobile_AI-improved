"""Bounded local 3D worker. Only the operator can select the Blender installation."""
import errno
from io import BytesIO
import json
import logging
import math
import os
from pathlib import Path
import re
import shutil
import struct
import subprocess
import tempfile
import threading
import time
from zipfile import BadZipFile, ZipFile, ZIP_STORED
import zlib

from .voice_process import child_environment, external_dll_search

_MIB = 1024 * 1024
_MAX_BYTES = 96 * _MIB
_WORKER = Path(__file__).resolve().with_name('mesh_blender_worker.py')
_OUTPUTS = {
    'render': ('preview.png', 'image/png'),
    'turntable': ('turntable.zip', 'application/zip'),
    'obj': ('obj.zip', 'application/zip'),
    'fbx': ('model.fbx', 'application/octet-stream'),
    'blend': ('model.blend', 'application/octet-stream'),
    'stl': ('model.stl', 'model/stl'),
    '3mf': ('model.3mf', 'model/3mf'),
    'usdz': ('model.usdz', 'model/vnd.usdz+zip'),
    'lod': ('lod.glb', 'model/gltf-binary'),
    'remesh': ('remesh.glb', 'model/gltf-binary'),
    'bake': ('bake.glb', 'model/gltf-binary'),
}
BLENDER_OPERATIONS = tuple(_OUTPUTS)


class BlenderError(ValueError):
    """Only static, user-safe messages cross the Gateway boundary."""


def _require(ok, message='Use a valid GLB 2.0 with embedded, uncompressed triangle meshes.'):
    if not ok:
        raise BlenderError(message)


def validate_options(operation, options=None):
    _require(isinstance(operation, str) and operation in _OUTPUTS, 'Unsupported Blender operation.')
    options = {} if options is None else options
    _require(isinstance(options, dict), 'Expected 3D settings.')
    ranges = {}
    values = {}
    if operation in ('render', 'turntable'):
        movie = operation == 'turntable'
        device = options.get('device', 'auto')
        _require(device in ('auto', 'cpu', 'gpu'), 'Select auto, cpu or gpu for Cycles.')
        values['device'] = device
        ranges['size'] = (128, 1024 if movie else 2048, 512 if movie else 1024)
        ranges['samples'] = (1, 32 if movie else 128, 4 if movie else 16)
        if movie:
            ranges['frames'] = (8, 48, 16)
    elif operation in ('lod', 'remesh'):
        ranges['targetTriangles'] = (100, 500000, 20000)
    elif operation == 'bake':
        ranges['size'] = (128, 2048, 1024)
    for name, (low, high, default) in ranges.items():
        value = options.get(name, default)
        _require(type(value) is int and low <= value <= high, f'Choose {name} from {low} to {high}.')
        values[name] = value
    _require(not set(options) - set(values), 'Unsupported 3D setting.')
    return values


def _integer(value, minimum=0):
    _require(type(value) is int and value >= minimum)
    return value


def _object(pairs):
    result = dict(pairs)
    _require(len(result) == len(pairs))
    _require('uri' not in result, 'Embed all resources inside the GLB. External references are disabled.')
    return result


def _float(value):
    number = float(value)
    _require(math.isfinite(number))
    return number


def _image_size(b):
    if b[:8] == b'\x89PNG\r\n\x1a\n' and b[12:16] == b'IHDR':
        return struct.unpack_from('>II', b, 16)
    if b[:2] == b'\xff\xd8':
        pos = 2
        while pos + 9 <= len(b) and b[pos] == 255:
            if b[pos + 1] == 255:
                pos += 1
                continue
            size = struct.unpack_from('>H', b, pos + 2)[0]
            _require(size >= 2 and pos + 2 + size <= len(b))
            if b[pos + 1] in (192, 193, 194):
                return struct.unpack_from('>HH', b, pos + 5)
            pos += size + 2
    raise BlenderError('Use embedded PNG or JPEG textures.')


def _inspect(data):
    _require(isinstance(data, bytes) and 28 <= len(data) <= _MAX_BYTES, 'Use a GLB up to 96 MiB.')
    magic, version, length, size, tag = struct.unpack_from('<4sIII4s', data)
    _require(magic == b'glTF' and version == 2 and length == len(data) and tag == b'JSON')
    _require(size <= 4 * _MIB and size % 4 == 0 and size + 28 <= length)
    doc = json.loads(data[20:20 + size].decode('utf-8'), object_pairs_hook=_object,
                     parse_float=_float, parse_constant=_float)
    bin_size, tag = struct.unpack_from('<I4s', data, 20 + size)
    _require(tag == b'BIN\0' and bin_size % 4 == 0 and size + 28 + bin_size == length)
    _require(doc['asset']['version'] == '2.0' and len(doc['buffers']) == 1)
    n = _integer(doc['buffers'][0]['byteLength'], 1)
    _require(0 <= bin_size - n <= 3)
    raw = memoryview(data)[28 + size:]
    views, acc = doc['bufferViews'], doc['accessors']
    _require(0 < len(views) <= 8192 and 0 < len(acc) <= 8192)
    for v in views:
        _require(_integer(v['buffer']) == 0 and _integer(v.get('byteOffset', 0)) + _integer(v['byteLength'], 1) <= n)
        _require('EXT_meshopt_compression' not in v.get('extensions', {}))
    total = 0
    for a in acc:
        _require('sparse' not in a, 'Expand sparse GLB accessors first.')
        v = views[_integer(a['bufferView'])]
        count = _integer(a['count'], 1)
        total += count
        _require(total <= 24000000)
        width = {'SCALAR': 1, 'VEC2': 2, 'VEC3': 3, 'VEC4': 4, 'MAT2': 4, 'MAT3': 9, 'MAT4': 16}[a['type']]
        unit = {5120: 1, 5121: 1, 5122: 2, 5123: 2, 5125: 4, 5126: 4}[a['componentType']]
        stride = _integer(v.get('byteStride', width * unit), width * unit)
        offset = _integer(a.get('byteOffset', 0))
        _require(stride <= 252 and offset + (count - 1) * stride + width * unit <= v['byteLength'])
    def entries(accessor, fmt):
        view = views[accessor['bufferView']]
        start = view.get('byteOffset', 0) + accessor.get('byteOffset', 0)
        record = struct.Struct('<' + fmt)
        stride = view.get('byteStride', record.size)
        for index in range(accessor['count']):
            yield record.unpack_from(raw, start + index * stride)

    pixels = 0
    for image in doc.get('images', []):
        v = views[_integer(image['bufferView'])]
        start = v.get('byteOffset', 0)
        width, height = _image_size(raw[start:start + v['byteLength']])
        pixels += width * height
        _require(0 < width <= 8192 and 0 < height <= 8192 and pixels <= 64 * 1024 * 1024,
                 'Reduce texture dimensions before importing.')
    meshes = doc['meshes']
    _require(0 < len(meshes) <= 2048 and len(doc.get('materials', [])) <= 1024)
    counts, checked_positions, index_limits = [], set(), {}
    for mesh in meshes:
        verts = tris = 0
        for p in mesh['primitives']:
            _require(p.get('mode', 4) == 4 and 'KHR_draco_mesh_compression' not in p.get('extensions', {}))
            ref = _integer(p['attributes']['POSITION'])
            pos = acc[ref]
            _require(pos['type'] == 'VEC3' and pos['componentType'] == 5126)
            if ref not in checked_positions:
                _require(pos['count'] <= 4000000 and all(math.isfinite(x) and math.isfinite(y) and math.isfinite(z)
                                                          for x, y, z in entries(pos, '3f')))
                checked_positions.add(ref)
            _require(all(acc[_integer(i)]['count'] == pos['count'] for i in p['attributes'].values()))
            if 'material' in p:
                _require(_integer(p['material']) < len(doc.get('materials', [])))
            verts += pos['count']
            if 'indices' in p:
                ref = _integer(p['indices'])
                indices = acc[ref]
                _require(indices['type'] == 'SCALAR' and indices['componentType'] in (5121, 5123, 5125))
                size = indices['count']
                if ref not in index_limits:
                    _require(size <= 6000000)
                    code = {5121: 'B', 5123: 'H', 5125: 'I'}[indices['componentType']]
                    index_limits[ref] = max(i for i, in entries(indices, code))
                _require(index_limits[ref] < pos['count'])
            else:
                size = pos['count']
            _require(size % 3 == 0)
            tris += size // 3
        _require(tris > 0)
        counts.append((verts, tris))
    nodes = doc.get('nodes', [])
    _require(len(nodes) <= 4096)
    parents = {}
    for index, node in enumerate(nodes):
        _require('EXT_mesh_gpu_instancing' not in node.get('extensions', {}))
        for child in node.get('children', []):
            _require(_integer(child) < len(nodes) and child not in parents)
            parents[child] = index
    vertices = triangles = 0
    for index, node in enumerate(nodes):
        for _ in range(128):
            if index not in parents:
                break
            index = parents[index]
        else:
            raise BlenderError('Remove cycles or reduce the GLB node depth.')
        if 'mesh' in node:
            v, t = counts[_integer(node['mesh'])]
            vertices += v
            triangles += t
    if not nodes:
        vertices, triangles = map(sum, zip(*counts))
    _require(0 < triangles <= 2000000 and vertices <= 4000000,
             'Use a model with at most two million triangles and four million vertices.')
    return dict(format='glb', triangles=triangles, vertices=vertices, bytes=length,
                materials=len(doc.get('materials', [])), textures=len(doc.get('images', [])))


def validate_glb(data):
    """Admission checks for bounded, self-contained core GLB. Not a topology certificate."""
    try:
        return _inspect(data)
    except BlenderError:
        raise
    except (ValueError, TypeError, KeyError, IndexError, AttributeError, RecursionError, struct.error):
        raise BlenderError('Invalid GLB structure. Re-export as embedded GLB 2.0.') from None


def _executable():
    configured = os.environ.get('NEXUS_BLENDER')
    if configured:
        path = Path(configured)
        if path.is_absolute() and path.is_file() and os.access(path, os.X_OK):
            return str(path)
        return None
    path = shutil.which('blender')
    if path:
        return str(Path(path).resolve())
    if os.name == 'nt':
        base = Path(os.environ.get('ProgramFiles', r'C:\Program Files')) / 'Blender Foundation'
        for path in sorted(base.glob('Blender */blender.exe'), reverse=True):
            if path.is_file():
                return str(path)
    return None


def blender_available():
    return _WORKER.is_file() and bool(_executable())


def _frame_monitor(root, total, on_frame):
    marker = root / 'frames.done'
    last = 0

    def poll():
        nonlocal last
        try:
            with marker.open('rb') as stream:
                raw = stream.read(2)  # One byte for 1–48 frames, plus an overrun check.
        except OSError:
            return
        # Ignore partial writes, duplicates and earlier frames during CPU fallback.
        if len(raw) == 1 and last < raw[0] <= total:
            last = raw[0]
            on_frame(last)

    return poll


def _drain_output(stream, tail):
    # Blender can write more than a pipe buffer before it exits. Keep only the
    # last 4 KiB in memory and never persist the raw text (paths and mesh names).
    try:
        while True:
            chunk = stream.read(4096)
            if not isinstance(chunk, bytes) or not chunk:
                break
            tail.extend(chunk)
            del tail[:-4096]
    except (OSError, ValueError):
        pass


def _diagnose(code, tail):
    # Log only a projection of known failure categories and worker source lines.
    # Provider-supplied geometry names and paths can appear anywhere in a traceback.
    text = tail.decode('utf-8', errors='replace')
    frames = re.findall(r'mesh_blender_worker[.]py", line ([0-9]{1,5})\b', text)[-12:]
    frames = list(map(int, frames))
    errors = re.findall(r'^(RuntimeError|AttributeError|ValueError|TypeError|MemoryError|OSError|ImportError):',
                        text, re.MULTILINE)[-4:]
    lower = text.lower()
    kind, advice = 'unknown', None
    if 'out of memory' in lower or 'memoryerror:' in lower or 'bad_alloc' in lower:
        kind, advice = 'memory', 'Blender ran out of memory. Try lower detail or a smaller render.'
    elif 'no space left on device' in lower or 'not enough space on the disk' in lower:
        kind, advice = 'storage', 'Free disk space on the Gateway PC before retrying this 3D job.'
    elif ('export' in lower and ('could not be found' in lower or 'unsupported' in lower or
                                'not available' in lower or 'unrecognized' in lower)):
        kind, advice = 'exporter', 'Check the Blender exporter for this format. Update Blender or try another format.'
    logging.getLogger(__name__).warning('Blender exit=%s category=%s worker_lines=%s exceptions=%s',
                                        code, kind, frames, errors)
    return advice


def _run(executable, directory, cancelled, timeout=600, *, poll_progress=None):
    # No client-provided path, shell text, code, or environment reaches the process.
    command = [executable, '--background', '--factory-startup', '--disable-autoexec', '--threads', '4',
               '--python-exit-code', '17', '--python', str(_WORKER), '--', str(directory)]
    # Strip PyInstaller DLL paths from both the environment and Windows loader
    # while starting Blender. The Gateway DLL lock must not cover rendering.
    env = child_environment()
    # Bound auxiliary importer and numeric thread pools separately from Cycles.
    env.update(MALLOC_ARENA_MAX='2', OPENBLAS_NUM_THREADS='1', OMP_NUM_THREADS='1', MKL_NUM_THREADS='1')
    env.update({key: value for key, value in os.environ.items()
                if key.upper() in {'PROGRAMFILES', 'HIP_VISIBLE_DEVICES', 'ROCR_VISIBLE_DEVICES'}})
    env.update({key: str(directory) for key in ('HOME', 'TEMP', 'TMP', 'TMPDIR', 'USERPROFILE', 'APPDATA',
                                                'LOCALAPPDATA', 'BLENDER_USER_CONFIG', 'BLENDER_USER_SCRIPTS')})
    with external_dll_search():
        child = subprocess.Popen(command, cwd=directory, env=env, stdin=subprocess.DEVNULL,
                                 stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                 creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
    with child as process:
        tail = bytearray()
        drain = threading.Thread(target=_drain_output, args=(process.stdout, tail), daemon=True)
        drain.start()
        end = time.monotonic() + timeout
        try:
            while process.poll() is None:
                _require(not (cancelled and cancelled()), '3D job cancelled.')
                _require(time.monotonic() < end, 'Blender timed out. Try lower detail or fewer frames.')
                if poll_progress:
                    poll_progress()
                try:
                    process.wait(timeout=0.25)
                except subprocess.TimeoutExpired:
                    pass
        finally:
            if process.poll() is None:
                process.kill()
                process.wait()
            drain.join(timeout=1)
        if isinstance(process.returncode, int) and process.returncode not in (0, -9) and not (cancelled and cancelled()):
            advice = _diagnose(process.returncode, bytes(tail))
            if advice and not (directory / 'receipt.json').exists():
                raise BlenderError(advice)
        if poll_progress and process.returncode == 0 and not (cancelled and cancelled()):
            poll_progress()  # The last frame can land between polls and process exit.
        return process.returncode


def _verify_png(data, size):
    # Blender writes non-interlaced 8-bit RGBA. A chunk CRC alone cannot tell
    # whether the compressed stream actually contains all requested scanlines.
    message = 'Blender produced an incomplete or incorrectly sized PNG. Check available disk space.'
    _require(data.startswith(b'\x89PNG\r\n\x1a\n'), message)
    view = memoryview(data)
    offset, decoded = 8, 0
    stride = 1 + 4 * size  # One filter byte followed by RGBA pixels.
    expected = size * stride
    stream = zlib.decompressobj()
    chunk_limit = 64 * 1024
    while offset + 12 <= len(data):
        length, tag = struct.unpack_from('>I4s', data, offset)
        end = offset + 8 + length
        _require(end + 4 <= len(data), message)
        _require(zlib.crc32(view[offset + 4:end]) == struct.unpack_from('>I', data, end)[0], message)
        if offset == 8 or tag == b'IHDR':
            _require(offset == 8 and tag == b'IHDR' and length == 13 and
                     struct.unpack_from('>IIBBBBB', data, offset + 8) == (size, size, 8, 6, 0, 0, 0), message)
        if tag == b'IDAT' and length:
            # Bound both output and the compressed bytes copied by unconsumed_tail.
            for start in range(offset + 8, end, chunk_limit):
                pending = view[start:min(end, start + chunk_limit)]
                while pending:
                    try:
                        block = stream.decompress(pending, min(chunk_limit, expected - decoded + 1))
                    except zlib.error:
                        raise BlenderError(message) from None
                    _require(not stream.unused_data and decoded + len(block) <= expected, message)
                    _require(all(value <= 4 for value in block[(-decoded) % stride::stride]), message)
                    decoded += len(block)
                    pending = stream.unconsumed_tail
        if tag == b'IEND':
            _require(length == 0 and stream.eof and decoded == expected and end + 4 == len(data), message)
            return
        offset = end + 4
    raise BlenderError(message)


def _verify_render(result, settings, meta):
    frames, size = settings.get('frames', 1), settings['size']
    _require(meta.get('size') == size and meta.get('frames') == frames and
             meta.get('samples') == settings['samples'] and meta.get('requestedDevice') == settings['device'] and
             meta.get('device') in ('CPU', 'OPTIX', 'CUDA', 'HIP', 'METAL', 'ONEAPI') and
             (settings['device'] == 'auto' or (settings['device'] == 'cpu') == (meta['device'] == 'CPU')),
             'The renderer settings could not be verified.')
    if frames == 1:
        _verify_png(result, size)
        return
    message = 'The rendered turntable is incomplete. Check free disk space or reduce the frame count.'
    try:
        with ZipFile(BytesIO(result)) as archive:
            _require(archive.namelist() == [f'frame-{i:03}.png' for i in range(frames)], message)
            for entry in archive.infolist():
                _require(entry.compress_type == ZIP_STORED and
                         entry.compress_size == entry.file_size <= size * size * 4 + _MIB, message)
                _verify_png(archive.read(entry), size)
    except (BadZipFile, RuntimeError, ValueError, OSError):
        raise BlenderError(message) from None


def process_glb(data, operation, options=None, cancelled=None, *, on_frame=None):
    """Return (bytes, safe basename, media type, metadata). No persistent plaintext files."""
    settings = validate_options(operation, options)
    _require(not (cancelled and cancelled()), '3D job cancelled.')
    source = validate_glb(data)
    executable = _executable()
    _require(executable and _WORKER.is_file(), 'Install Blender 4.2+ or set NEXUS_BLENDER on the Gateway.')
    name, mime = _OUTPUTS[operation]
    recovery = ('Close unused apps or choose a lower resolution before retrying.'
                if operation in ('render', 'turntable', 'bake')
                else 'Close unused apps or simplify the model before retrying.')
    try:
        with tempfile.TemporaryDirectory(prefix='nexus-3d-') as work:
            root = Path(work).resolve()
            (root / 'input.glb').write_bytes(data)
            (root / 'job.json').write_text(json.dumps(dict(operation=operation, output=name, options=settings)),
                                           encoding='utf-8')
            # Validation and staging can outlive a cancellation or an owner's grant.
            _require(not (cancelled and cancelled()), '3D job cancelled.')
            if operation == 'turntable' and on_frame is not None:
                poll = _frame_monitor(root, settings['frames'], on_frame)
                code = _run(executable, root, cancelled, poll_progress=poll)
            else:
                code = _run(executable, root, cancelled)
            _require(not (cancelled and cancelled()), '3D job cancelled.')
            # A SIGKILL does not identify its sender or prove an out-of-memory condition.
            if code == -9:
                raise BlenderError('Blender was forcibly stopped. ' + recovery)
            receipt = root / 'receipt.json'
            _require(receipt.is_file() and receipt.stat().st_size <= 8192,
                     'Blender stopped without a result. Check Blender 4.2+ and available memory.')
            meta = json.loads(receipt.read_text(encoding='utf-8'))
            if meta.get('error') == 'gpu':
                raise BlenderError('Cycles GPU unavailable or failed during rendering. Check drivers and free VRAM, or select CPU.')
            if meta.get('error') == 'geometry':
                raise BlenderError('No usable geometry for this operation. Try a clean, closed static mesh.')
            if meta.get('error') == 'version':
                raise BlenderError('Update the Gateway to Blender 4.2 or later.')
            target = root / name
            _require(not code and meta.get('operation') == operation and target.is_file() and not target.is_symlink(),
                     'Blender could not complete the requested conversion.')
            _require(0 < target.stat().st_size <= _MAX_BYTES, 'Reduce detail. Export must fit within 96 MiB.')
            result = target.read_bytes()
            if operation in ('render', 'turntable'):
                _verify_render(result, settings, meta)
            if name.endswith('.glb'):
                meta.update(validate_glb(result))
            meta.update(sourceTriangles=source['triangles'], bytes=len(result))
            return result, name, mime, meta
    except (MemoryError, OSError, json.JSONDecodeError, subprocess.SubprocessError) as error:
        if isinstance(error, MemoryError) or isinstance(error, OSError) and error.errno == errno.ENOMEM:
            raise BlenderError('Insufficient memory for this 3D job. ' + recovery) from None
        if isinstance(error, OSError) and error.errno == errno.ENOSPC:
            raise BlenderError('Free disk space on the Gateway PC before retrying this 3D job.') from None
        raise BlenderError('The local Blender worker could not read or save the model. Check the installation and disk.') from None
