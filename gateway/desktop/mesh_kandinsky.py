"""Private Python 3.12 + CUDA build for the pinned Kandinsky3D ComfyUI extension."""
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile

import httpx

from desktop import image_access
from desktop.mesh_setup import checked, environment, mc_path, run, signature, source, unpack
from v14.image_download import DINO_HELP, DownloadError
from v14.mesh_catalog import KANDI as KANDINSKY_MODEL, _DINO

UV = ('https://github.com/astral-sh/uv/releases/download/0.10.9/uv-x86_64-pc-windows-msvc.zip',
      'f58dc40896000229db7c52b8bdd931394040ef2ad59abd1eda841f6d70b13d7a')
COMFY = ('https://codeload.github.com/Comfy-Org/ComfyUI/zip/refs/tags/v0.49.2',
         '210b3dddbdc35e9c58343b112f3f39d54a0ce8bf85ebfc7744cbc40211d94a49')
KANDI = ('https://codeload.github.com/ai-forever/Kandinsky3D/zip/9e93523d15308afc4dfe6a247b8640a82958b531',
         'f311d2c8d15e66965b723704e94be1e923b4528b3550813279071b65f2c5aed4')
FLEX = ('https://codeload.github.com/JeffreyXiang/FlexGEMM/zip/b1965ad0ae4bc8488d13b5280afb54439ce27359',
        '37e187681ddf413349a238604eca4d6de88a1dd0b3070e60261fd49633e37ca8')
LOCK = Path(__file__).resolve().parents[1] / 'v14/kandinsky-windows.json'
TOOLS = 'Kandinsky needs the CUDA 12.8 Toolkit and Visual Studio 2022 Build Tools with Desktop development with C++.'


def layout(root):
    key = hashlib.sha256(LOCK.read_bytes() + str((UV, COMFY, KANDI, FLEX)).encode()).hexdigest()[:12]
    base = checked(root, 'k-' + key)
    return base / 'env/Scripts/python.exe', base / 'ComfyUI', 'GatewayKandinsky3D'


def _validate(data):
    # Upstream tracks this small JSON as a Git blob, not a large-file object.
    if (len(data) != 744 or hashlib.sha1(b'blob 744\0' + data, usedforsecurity=False).hexdigest()
            != '136174e19cf92f5af441d1b42b4534a81e831b97' or 'auto_map' in json.loads(data)):
        raise DownloadError('MESH_DINO_CONFIG', 'DINOv3 configuration changed. Update Gateway before retrying.')


def configure_dino(root):
    path = mc_path(root, 'dino/config.json')
    if path.is_file():
        with path.open('rb') as stream:
            _validate(stream.read(745))
        return
    token = image_access.read(root, dino=True)
    if not token:
        raise DownloadError('MESH_DINO_ACCESS', DINO_HELP)
    url = httpx.URL(_DINO.url.rsplit('/', 1)[0] + '/config.json')
    with httpx.Client(trust_env=False, follow_redirects=False, timeout=30) as client:
        for hop in range(6):
            if url.scheme != 'https' or url.userinfo:
                break
            headers = {'Authorization': 'Bearer ' + token} if not hop else {}
            with client.stream('GET', url, headers=headers) as response:
                if response.is_redirect:
                    url = response.url.join(response.headers['location'])
                    continue
                if response.status_code != 200:
                    break
                data = bytearray()
                for part in response.iter_bytes():
                    data.extend(part)
                    if len(data) > 744:
                        break
                _validate(bytes(data))
                path.parent.mkdir(parents=True, exist_ok=True)
                with tempfile.TemporaryDirectory(dir=path.parent) as folder:
                    staged = Path(folder) / path.name
                    staged.write_bytes(data)
                    staged.rename(path)
                return
    raise DownloadError('MESH_DINO_ACCESS', DINO_HELP)


def toolchain():
    env = environment()
    cuda = Path(os.environ['ProgramFiles']) / 'NVIDIA GPU Computing Toolkit/CUDA/v12.8'
    locator = Path(os.environ['ProgramFiles(x86)']) / 'Microsoft Visual Studio/Installer/vswhere.exe'
    if locator.is_file() and (cuda / 'bin/nvcc.exe').is_file():
        result = subprocess.run([locator, '-latest', '-products', '*', '-version', '[17,18)', '-requires',
                                 'Microsoft.VisualStudio.Component.VC.Tools.x86.x64', '-property', 'installationPath',
                                 '-utf8'], env=env, capture_output=True, timeout=20, creationflags=subprocess.CREATE_NO_WINDOW)
        folder = Path(result.stdout.decode('utf-8-sig').strip())
        script = folder / 'VC/Auxiliary/Build/vcvars64.bat'
        if folder.is_absolute() and script.is_file() and not any(c in str(script) for c in '"%&|<>^!\r\n'):
            cmd = Path(os.environ['SystemRoot']) / 'System32/cmd.exe'
            env['GATEWAY_VC_SETUP'] = str(script)
            result = subprocess.run(f'"{cmd}" /d /u /c call "%GATEWAY_VC_SETUP%" >nul && set',
                                    executable=str(cmd), cwd=folder, env=env, capture_output=True, timeout=120,
                                    creationflags=subprocess.CREATE_NO_WINDOW)
            for line in result.stdout.decode('utf-16-le').splitlines():
                key, sep, value = line.partition('=')
                if sep and key:
                    env[key.upper()] = value
            if result.returncode == 0 and shutil.which('cl.exe', path=env['PATH']):
                env.update(CUDA_PATH=str(cuda), CUDA_HOME=str(cuda), MAX_JOBS='2', DISTUTILS_USE_SDK='1',
                           PATH=str(cuda / 'bin') + os.pathsep + env['PATH'])
                return env
    raise DownloadError('MESH_TOOLCHAIN', TOOLS)


def preflight(root, report):
    report('Checking Kandinsky requirements and Meta DINOv3 access')
    configure_dino(root)
    if not signature(root, KANDINSKY_MODEL):
        toolchain()


def build(root, report):
    python, comfy, node = layout(root)
    base = comfy.parent
    marker = base / 'complete'
    if signature(root, KANDINSKY_MODEL):
        return
    env = toolchain()
    base.mkdir(parents=True, exist_ok=True)
    if marker.exists():
        marker.rename(base / ('previous-marker-' + os.urandom(6).hex()))
    profile = base / 'profile'
    profile.mkdir(exist_ok=True)
    env.update(UV_PYTHON_INSTALL_DIR=str(base / 'python'), UV_CACHE_DIR=str(base / 'uvcache'),
               PIP_CONFIG_FILE=os.devnull, PIP_DISABLE_PIP_VERSION_CHECK='1')
    with tempfile.TemporaryDirectory(dir=base) as tmp:
        work = Path(tmp)
        for pkg, name, label in ((UV, '', 'uv for Windows'), (KANDI, 'k', 'Kandinsky3D extension'),
                                 (FLEX, 'flex', 'FlexGEMM'), (COMFY, 'comfy', 'ComfyUI for Kandinsky')):
            unpack(source(root, pkg, report, label=label), work / name, single='uv.exe' if pkg == UV else None)
        uv = [work / 'uv.exe', '--no-config']
        lock = work / 'wheels.txt'
        lock.write_text('\n'.join(json.loads(LOCK.read_bytes())) + '\n', encoding='utf-8')
        run(uv + ['venv', '--managed-python', '--python', '3.12', '--clear', base / 'env'],
            work, env, report, 'Preparing private Python 3.12')
        run(uv + ['pip', 'install', '--python', python, '--only-binary', ':all:', '--require-hashes', '-r', lock],
            work, env, report, 'Verifying and installing CUDA 12.8 wheels')
        env['PATH'] = str(python.parent) + os.pathsep + env['PATH']
        run([python, '-c', 'import sys, torch; sys.exit(0 if torch.cuda.is_available() and '
             'torch.cuda.get_device_capability()[0] >= 8 else 1)'], work, env, report,
            'Checking for an NVIDIA GPU with CUDA compute capability 8.0 or newer')
        env.update(HOME=str(profile), USERPROFILE=str(profile))
        pip = [python, '-m', 'pip', 'install', '--no-deps', '--no-index', '--no-build-isolation', '--no-cache-dir']
        package = work / 'k/kandinsky3d'
        run(pip + [work / 'flex'], work, env, report, 'Building FlexGEMM for this GPU', 3600)
        run(pip + [package / 'ops', package], work, env, report, 'Building Kandinsky CUDA nodes', 3600)
        run([python, '-m', 'pip', 'check'], work, env, report, 'Checking Kandinsky dependencies')
        run([python, '-c', 'import torch, flex_gemm, triton, igl, libmesh, libsparse, librope, librepair_ops'],
            work, env, report, 'Checking CUDA extensions')
        target = work / 'comfy/custom_nodes' / node
        target.mkdir()
        shutil.copyfile(work / 'k/comfyui/__init__.py', target / '__init__.py')
        # Interrupted activation can leave an incomplete tree. Preserve it for recovery.
        if comfy.exists():
            comfy.rename(base / ('previous-' + os.urandom(6).hex()))
        (work / 'comfy').rename(comfy)
        marker.write_text('ok', encoding='ascii')
