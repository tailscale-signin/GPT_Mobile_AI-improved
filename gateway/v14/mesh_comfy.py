"""Local, server-owned image-to-mesh graphs for the Windows 3D Studio worker."""
import base64
import json
import math
import os
import re
import struct
import time
from contextlib import closing, suppress

import httpx

from desktop import mesh_setup
from v14 import mesh_catalog as mc
from v14.image_jobs import fingerprint, settings
from v14.image_comfy import Comfy, ImageError, MIB, require

MAX_INPUT = 32 * MIB
MAX_OUTPUT = 96 * MIB
MAX_REQUEST = (MAX_INPUT + 2) // 3 * 4 + 8192
MESH_WORKING_MIB = 2048
UUID = r'[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}'
FILENAME = r'[A-Za-z0-9_][A-Za-z0-9_.-]{1,99}'
MODEL = 'trellis.2-int8'
WEIGHTS = mc.TRELLIS
SHAPE = 'trellis_2_shape_vae_bf16.safetensors'
TEXTURE = 'trellis_2_texture_vae_bf16.safetensors'
ENCODERS = ('dino_v3_vit_l.safetensors', 'dino_v3_L_naf_fp32.safetensors')
MASK = 'birefnet.safetensors'
OFFLINE = 'Start the local ComfyUI server on this PC and install the TRELLIS.2 weights.'


SMOKE_OPTIONS = dict(faces=3000, texture_size=512, seed=42)
TEST_REQUIRED = 'Run the local GPU test with the sample mug before using your own PNG.'
# Original blue mug drawn in Pillow. Embed the PNG so packaged Gateway needs no imaging dependency.
SMOKE_PNG = base64.b64decode(
    b'iVBORw0KGgoAAAANSUhEUgAAAUAAAAFACAIAAABC8jL9AAAIuklEQVR42u3dP4hURxzA8XdyjQiiYEDJWURQSxvLSCC2KUICVmKb'
    b'BIVUIUVAMWAhqQQlsZVUQiRFWtOYMs2ViaCFBxEiKELWzqRY2Bx6t/f29s28+c18PqTY+Gc5377v/mbe7d6uTCaTDohpj0MAAgYE'
    b'DAgYBAwIGBAwIGAQMCBgQMAgYEDAgIABAYOAAQEDAgYEDAIGBAwIGAQMCBgQMCBgEDAgYEDAgIBBwICAAQGDgAEBAwIGBAwCBgQM'
    b'CBgEDAgYEDAgYBAwULZVhyCP6+srSe//61P/OsgNWplMJo5C+X0qHAE3EaqwBUy1uUpawIrVMwJurNgfvvoi6f1//t33ehawaEuM'
    b's9jIxSzgSN1GCTV/2EoWcHHd1ppr0qSVLODRum252MF7VrKAc3Qr2tQxK1nAA3cr2lFiVrKAd5+uaAuJWcYCXiBd3ZZZsoybDnjH'
    b'dHUbomQZNxfw/HR1G7FkGTcRsHRlTNSA59Qr3Woy1nCFAUtXxkQNeLt6pVt3xhquIeA66t135ESKu/3nrz81TKEBB0o3UZ+tFS7j'
    b'egIutt5iW62jag3XEHA59VaQa7ikNRw74NHrbSTakmPWcG0Bp6638WgLjHnLhgVcesCZ69VtySVrOFjA2erVbZSSNdxToR9uNni9'
    b'+46cUG+gA+i1Oj2N/+FmSX8ys2gTHc9RltbX11cM4QATeJBnXyM3+kA2hAMEnGj8SjfzQK5jvSbgRs8qDdPuHtjJVMdhr+b9FSaw'
    b'eo1iBOzs8SjQ4B4YBDymRT+8wxN/lUM42yceCxgYx/ivhV7+XYQmcFEGuRy93fj95bct7vzBxeMCLi7g/g0LuLKA5yyetwy45Z7H'
    b'D/jYuSufffPtMg0LuKaA59R7+9rldz84v9C9VR9z6XvgPlcyvISghXp358yth9P/BJzQ7WuXcz6oRHyynn+S9CxZwIU2bAhHH79J'
    b'6614IIf5NpKGm603hWoyLuIi1uz2nKtZMzte1nJNq7J0N4/fRS9i9RH6QldZE7jPSskobrbedNN47ewlE3iACdx/Du84is3hkuvt'
    b'uWZ+u94UE3jm8b0bG/dvCnjZgLuu23v01IULn8pYujkDjthwuQF3XdezYRvjahbMOy6bUwccLuMSA57WO9W/YRlXkO6Om948AQdq'
    b'uPSA9+w/2HXd+Y8/XOg+lRyu267f9apsAU8b7rqu8IyLC/jteqcWbVjJUbrtX2/mgEOM4jABL5Nx500RiaPtlngxxkLfKMofcOEN'
    b'Bwt4yYzFXEi0u0h3xIBLXk6HDHiQjPvHXE3SSd9qnzrdcQMutuHAAQ+Y8aIxl1/1sC9HG/C1ynfu/NR13asn6+ECLrPh8AF3XXfg'
    b'0NpH7w8f0lAf0VR+n0mLfSPdqaABF9hwJQHPbqcoedikC5T0zUCbu10+4Ed3r27+31HeUVRUw7UFnKfkoGHnfNfelt0OHvBYMZfT'
    b'cFWfjbTZ079fTm8cfmd/CWGkjryQn1syv9ukZu8KzFby2tlLozdc7QQ+ffLwG7+SoeRmLdptigmceSBPh/Doc3i1nZMs50zW7eim'
    b'Azldxu998uW04XHn8GqDp93mny2cc6ss2soynjVsAhcRs54rKDZzxtOGRxzCq05QPb/hx59/nd54/fJ5Tf+uBxePp1tRj9WwgBfo'
    b'ucqkZ7m2IEXD426GBbxs0lHCbirUsRo2gWsLO1vhb38BL55teFwyr6XzD2EBl1I4oRseayHtA75pt+EK/hUCRsODDeHZQlrAEHgO'
    b'Z2tYwGh4sIZnQ9gEhthzOM8QFjAM2XDmISxgSCXDEBYwBB7CAobAQ1jAEHgICxiSNJxnCAsYAhMwJBnCeVbRAobk0q2iBQyW0GAV'
    b'LWCoyeZtcKJVtIAh8BAWMNgDAztJsYoWMGTaBpvAYBssYLAHBkbfBgsYTGBAwFCa5a9jJb0QLWAwgQEBQ/WGvRAtYDCBAQEDAgYB'
    b'AwIGBAwIGAQMCBgQMKR05tZDAQMChoAe37shYEDAIGBoROFXsAQMJjDQ28b9mwKGGJJeghYwBN4ACxjsgcH4FTDYAAsYyjXsJWgB'
    b'Q+D1s4AhNgFDkvGbYQMsYMi3eB58AyxgsIQG43eM9bOAIZMU62cBQ+DxK2AYuF57YAhc75bjN9H6WcCo92Hor1/AqDft+BUwBJ69'
    b'6dbPAka9gcevgFFv4PErYNQbePwKGPUGHr8CRr2Bx2/XdaseV6Sbot4M41fASDc2ASPdqONXwEg3cL0CRrcD12sJDaVvcefUm3P8'
    b'ChjFDilzvZ3vA0PQxbOAIfDiWcAQu14BQ+B6BQzx9r0ChsHqHXH8ChgC19v5PjDsetk8er0mMASuV8AQuF5LaFgs3aLqNYEhcL0m'
    b'MPRNt8B6BQwhB6+AIfDgFTDS7aLXK2B0GzVdASPd2PUKGN1GTVfAiDZ2vQKm9WLjpitgGm21jnQFTNNCdytgpNsJGHQrYBCtgKH6'
    b'YgWMPuvhDf0gYEDAgIBBwICAAQEDAgYBAwIGBAwCBgQMCBgQMAgYEDDQQsCvnqzPbr9++bzPX3nxbMMDOfgx6Xnwl3yIMYFBwIaw'
    b'8Wv8ChhoK+BHd68awsbvrk8VARdKw+olRsDbPbMu0/Dvfzzd8g9s9+vqLbxe43dLK5PJpJAv5di5K9v91t6jp/5/ytl/sM+9HTi0'
    b'dvrk4UYCrn7wqjdAwPMbXj5j6QZdM6s3TMA7Nkxr1BtgD+wBw8lQScAeNpwGsQP24OEEiLoHtiWWroMQfgJ7ONVLDRPYKJYuNQQs'
    b'Y+kSPmAZS5fwActYuoQPWMm6pYaAlaxbAVdFyboVsJLRrYDFLFoELGbRImA9K1bAelYsApa0XBGwtlUqYOJHLk4BA5H4bCQQMCBg'
    b'QMAgYEDAgIABAYOAAQEDAgYBAwIGBAwIGAQMCBgQMCBgEDAgYEDAIGBAwICAAQGDgAEBAwIGBAwCBgQMCBgEDAgYEDAgYBAwIGBA'
    b'wCBgQMCAgAEBg4ABAQMCBgQMNfkPKT8JUiozvMsAAAAASUVORK5CYII='
)


def mesh_path(path, method):
    if path.startswith('/v1/gateway/3d/unreal/'):
        path = path.removeprefix('/v1')
    if not path.startswith('/gateway/3d/') or '..' in path:
        return False
    tail = path.removeprefix('/gateway/3d/')
    if tail.startswith('bundles/'):
        parts = tail.split('/')
        return method == 'POST' and len(parts) == 3 and (
            (parts[1] in mc.BUNDLES and parts[2] in ('install', 'pause')) or parts[1:] == ['all', 'install'])
    if tail.startswith('marketplace/'):
        parts = tail.split('/')
        return method == 'POST' and len(parts) == 3 and parts[1] in mc.PACKS and parts[2] in ('install', 'pause')
    if tail.startswith('unreal/'):
        from v14.unreal_mcp import UUID4
        job = 'unreal/jobs/' + UUID4
        if method == 'GET':
            return tail == 'unreal/status' or bool(re.fullmatch(job + '(?:/frames/(?:before|after))?', tail))
        return method == 'POST' and (tail == 'unreal/jobs' or bool(re.fullmatch(job + '/(?:chunk|submit|cancel)', tail)))
    if method == 'GET':
        return tail in {'models', 'jobs', 'marketplace', 'bundles'} or bool(re.fullmatch('jobs/' + UUID + '(?:/artifacts/' + FILENAME + ')?', tail))
    return method == 'POST' and (tail == 'jobs' or bool(re.fullmatch('jobs/' + UUID + '/(?:cancel|forget)', tail)))


def managed_renderer():
    config = settings(os.getenv('GATEWAY_DESKTOP_ROOT'))
    return config if config and isinstance(config[0], int) and config[1] is not None else None


def local_port():
    address = os.getenv('NEXUS_COMFYUI_URL')
    if address is None:
        managed = managed_renderer()
        return managed[0] if managed else 8188
    match = re.fullmatch(r'http://(?:127\.0\.0\.1|localhost):([0-9]{1,5})/?', address)
    require(match and 1 <= int(match[1]) <= 65535, 'Set NEXUS_COMFYUI_URL to http://127.0.0.1:8188 or another local port.', 409)
    return int(match[1])


def working_mib(model):
    # Admission floor for staged execution, not an estimate of every input's peak.
    return {mc.KANDI: 15053, mc.DIRECT: 11264, mc.HI3D: 8192}.get(model, MESH_WORKING_MIB)


def workflow(uid, encoder, *, model=WEIGHTS, faces=20000, texture_size=1024, seed=42, managed=False):
    """Fixed 512 shape pass. No arbitrary nodes, external files, URLs or user-supplied paths."""
    graph = {}

    def add(key, kind, **params):
        graph[key] = dict(class_type=kind, inputs=params)
        return [key, 0]

    def sampler(key, model, condition, latent, steps, cfg):
        return add(key, 'KSampler', model=model, positive=condition, negative=[condition[0], 1],
                   latent_image=latent, seed=seed, steps=steps, cfg=cfg, sampler_name='euler',
                   scheduler='normal', denoise=1.0)

    def guided(key, scale, start):
        override = add(key + '_cfg', 'CFGOverride', model=model, cfg=1.0, start_percent=start, end_percent=1.0)
        return add(key, 'RescaleCFG', model=override, multiplier=scale)

    image = add('image', 'LoadImage', image=f'nexus_{uid}.png')
    mask = add('mask', 'RemoveBackground', image=image,
               bg_removal_model=add('segment', 'LoadBackgroundRemovalModel', bg_removal_name=MASK))
    if model == mc.KANDI:
        # This extension returns its own mesh type. Its saver exports a geometry-only GLB.
        snapshot = mc.desktop_root() / 'mesh-studio/models' / mc.KANDI
        pipeline = add('model', 'LoadKandinsky3D', model=str(snapshot),
                       dino=str(snapshot.parent / 'dino') if managed else '')
        transparent = add('transparent', 'InvertMask', mask=mask)
        mesh = add('generate', 'GenerateKandinsky3DMesh', pipeline=pipeline, image=image, mask=transparent,
                   seed=seed, coarse_steps=50, detail_steps=30, target_faces=faces)
        add('save', 'SaveKandinsky3DMesh', mesh=mesh, filename_prefix='nexus_' + uid)
        return graph
    refine = model
    if refine in (mc.DIRECT, mc.HI3D):
        model = WEIGHTS
    crop = add('crop', 'ImageCropToMask', images=image, masks=mask, width=1024, height=1024,
               pad_factor=1.1, grow_mask=0, background='#000000')
    cond = add('conditioning', 'Trellis2Conditioning', image=crop,
               clip_vision_model=add('vision', 'CLIPVisionLoader', clip_name=encoder))
    model = add('model', 'UNETLoader', unet_name=model, weight_dtype='default')
    vae = add('vae', 'VAELoader', vae_name=SHAPE)
    base = add('shift', 'ModelSamplingSD3', model=guided('guide_structure', 0.7, 0.667), shift=5.0)
    structure = sampler('structure', base, cond, add('empty', 'EmptyTrellis2LatentStructure', batch_size=1), 12, 7.5)
    voxel = add('voxel', 'VaeDecodeStructureTrellis2', samples=structure, vae=vae, resolution='32')
    shape_stage = add('shape_stage', 'Trellis2ShapeStage', positive=cond, negative=['conditioning', 1], voxel=voxel)
    shape = sampler('shape', guided('guide_shape', 0.5, 0.769), shape_stage, ['shape_stage', 2], 20, 7.5)
    raw = add('raw', 'VaeDecodeShapeTrellis', samples=shape, vae=vae)
    texture_stage = add('texture_stage', 'Trellis2TextureStage', positive=shape_stage,
                        negative=['shape_stage', 1], shape_latent=shape)
    texture = sampler('texture', model, texture_stage, ['texture_stage', 2], 12, 1.0)
    colors = add('colors', 'VaeDecodeTextureTrellis', samples=texture,
                 vae=add('texvae', 'VAELoader', vae_name=TEXTURE), shape_subdivides=['raw', 1])
    # DynamicCombo children are flattened to dotted input names in the API.
    high = add('remesh', 'RemeshMesh', mesh=raw, resolution=256, sign_mode='udf', band=1.0,
               project_back=0.0, fix_poles=False, smooth_iters=2, drop_small_components=0.01,
               precluster_max_verts=20000000, **{'sign_mode.qef': False, 'sign_mode.drop_inverted_components': False,
                                               'sign_mode.drop_enclosed_components': False})
    if refine == mc.HI3D:
        checkpoint = add('hi3d', 'Hi3DCheckpointLoader', ckpt_name=mc.HI_CHECKPOINT)
        white = add('reference', 'ImageCropToMask', images=image, masks=mask, width=1024, height=1024,
                    pad_factor=1.2, grow_mask=0, background='#FFFFFF')
        add('hi_cond', 'Hi3DConditioning', image=white,
            dino_vision=add('dino2', 'CLIPVisionLoader', clip_name=mc.HI_VISION[0]),
            clip_vision=add('clip', 'CLIPVisionLoader', clip_name=mc.HI_VISION[1]))
        for resolution in ('512', '1024', '1536'):
            stage = 'hi_stage_' + resolution
            add(stage, 'Hi3DRefineStage', positive=['hi_cond', 0], negative=['hi_cond', 1],
                resolution=resolution, mesh=high)
            result = add('hi_sample_' + resolution, 'Hi3DSampler', model=checkpoint,
                         positive=[stage, 0], negative=[stage, 1], latent=[stage, 2], seed=seed, steps=25)
            high = add('hi_decode_' + resolution, 'VAEDecodeHi3D', samples=result, vae=['hi3d', 1])
    elif refine == mc.DIRECT and managed:
        vision = add('direct_vision', 'CLIPVisionLoader', clip_name='dino_v3_vit_h_bf16.safetensors')
        cond = add('direct_cond', 'Direct3DV3Conditioning', clip_vision=vision, resolution='512',
                   mesh=high, front_image=image, front_mask=mask)
        for resolution in ('512', '1024'):
            if resolution == '1024':
                cond = add('direct_up', 'Direct3DV3UpsampleStage', positive=cond, samples=samples, resolution=resolution)
            unet = add('direct_' + resolution, 'UNETLoader', weight_dtype='default',
                       unet_name='direct3d_v3_1.1_' + resolution + '_int8_convrot.safetensors')
            cfg = add('direct_cfg_' + resolution, 'CFGOverride', model=unet, cfg=4.0, start_percent=0.1, end_percent=0.9)
            samples = add('sample_' + resolution, 'KSampler', model=cfg, positive=cond, negative=[cond[0], 1],
                          latent_image=[cond[0], 2], seed=seed, steps=15, cfg=1.0, sampler_name='lcm',
                          scheduler='simple', denoise=1.0)
        high = add('refine', 'Direct3DV3Decode', samples=samples)
    elif refine == mc.DIRECT:
        # Use the named local folder only. The upstream loader auto-downloads known model aliases.
        direct = add('direct', 'Direct3DV3ModelLoader', model=mc.DIRECT_FOLDER, precision='auto',
                     offload='model', image_encoder=mc.DINO)
        high = add('refine', 'Direct3DV3RefineMesh', direct3d_model=direct, image=image, mask=mask,
                   coarse_mesh=high, resolution='1024', start_from='512', seed=seed, steps=15, guidance_scale=4.0,
                   target_faces=0, max_tokens=75000, mc_threshold=-1.0, texture='none')
    reduced = add('reduce', 'DecimateMesh', mesh=high, target_face_count=faces, placement_mode='midpoint')
    smooth = add('smooth', 'MeshSmoothNormals', mesh=reduced, crease_angle=180.0)
    uv = add('unwrap', 'UnwrapMesh', mesh=smooth, segmenter='pec', resolution=texture_size,
             padding=1, weld_distance=0.0002)
    albedo = add('bake', 'BakeTextureFromVoxel', mesh=uv, voxel_colors=colors,
                 texture_size=texture_size, reference_mesh=raw)
    normal = add('normal', 'BakeNormalMapFromMesh', low_poly=uv, high_poly=high,
                 resolution=texture_size, cage_distance=0.05, ignore_backfaces=True)
    ao = add('ao', 'BakeAmbientOcclusion', low_poly=uv, high_poly=high, resolution=texture_size,
             samples=32, max_distance=0.71, strength=1.0, bias=0.01)
    result = add('material', 'ApplyTextureToMesh', mesh=uv, base_color=albedo,
                 metallic=['bake', 1], roughness=['bake', 2], normal_map=normal, occlusion=ao)
    add('save', 'SaveGLB', mesh=result, filename_prefix='nexus_' + uid)
    return graph


def generated_model(data, *, smoke=False, geometry=False):
    """Only qualify the actual scene and its base colour, never an unattached image."""
    from v14.mesh_blender import _image_size, validate_glb
    info = validate_glb(data)
    # The general Blender validator has bounded and validated both chunks. The
    # fixed TRELLIS graph has an additional contract with the Android viewer.
    error = 'The generated GLB needs a static mesh with embedded base colour and valid first-set UV maps.'

    if geometry:
        error = 'The geometry model needs a static mesh without texture dependencies.'

    def item(items, index):
        require(isinstance(items, list) and type(index) is int and 0 <= index < len(items), error, 502)
        return items[index]

    try:
        length = struct.unpack_from('<I', data, 12)[0]
        doc = json.loads(data[20:20 + length])
        # Android opens every embedded texture and material, even unused ones.
        # A good albedo cannot make a broken normal, AO or roughness map usable.
        require(not doc.get('skins') and not doc.get('animations') and
                all(ext == 'KHR_materials_unlit' for ext in doc.get('extensionsRequired', [])), error, 502)
        if geometry:
            require(all(not doc.get(key, []) for key in ('textures', 'images', 'materials')), error, 502)
            for key in ('textures', 'images', 'materials'):
                doc.setdefault(key, [])
        if smoke:
            # Only the fixed qualification sample must stay inside phone limits.
            # Larger finished desktop jobs remain downloadable from Windows.
            require(len(data) <= 64 * MIB and length <= 2 * MIB and
                    max(info['triangles'], info['vertices']) <= 500000 and
                    max(len(doc['textures']), len(doc['images'])) <= 16 and len(doc['materials']) <= 256,
                    'The GPU sample exceeds the Android GLB limits. Update the local 3D workflow.', 502)
        binary = memoryview(data)[28 + length:]
        for image in doc['images']:
            view = item(doc['bufferViews'], image['bufferView'])
            start = view.get('byteOffset', 0)
            raw = binary[start:start + view['byteLength']]
            png = raw[:8] == b'\x89PNG\r\n\x1a\n'
            require(image['mimeType'] == ('image/png' if png else 'image/jpeg') and
                    (not png or len(raw) >= 45), error, 502)
            if smoke:
                require(len(raw) <= 20 * MIB and max(_image_size(raw)) <= 4096, error, 502)
        for texture in doc['textures']:
            item(doc['images'], texture['source'])
            if 'sampler' in texture:
                sampler = item(doc['samplers'], texture['sampler'])
                require(all(sampler.get(k, 10497) in (10497, 33071, 33648) for k in ('wrapS', 'wrapT')), error, 502)
        for material in doc['materials']:
            pbr = material.get('pbrMetallicRoughness', {})
            for owner, names in ((pbr, ('baseColorTexture', 'metallicRoughnessTexture')),
                                 (material, ('normalTexture', 'occlusionTexture', 'emissiveTexture'))):
                for name in names:
                    if name in owner:
                        spec = owner[name]
                        require(spec.get('texCoord', 0) == 0 and 'extensions' not in spec, error, 502)
                        item(doc['textures'], spec['index'])
        nodes = doc.get('nodes', [])
        scenes = doc.get('scenes')
        if scenes:
            scene = item(scenes, doc.get('scene', 0))
            pending = list(scene.get('nodes', []))
            visited, visible = set(), set()
            while pending:
                index = pending.pop()
                node = item(nodes, index)
                require(index not in visited, error, 502)
                visited.add(index)
                pending.extend(node.get('children', []))
                if 'mesh' in node:
                    visible.add(node['mesh'])
        elif nodes:
            visible = {node['mesh'] for node in nodes if 'mesh' in node}
        else:
            visible = set(range(len(doc['meshes'])))
        require(visible, error, 502)
        # validate_glb has bounded each accessor and checked the position and
        # index values. Match Android's remaining per-vertex checks here, before
        # a job can unlock personal images or deliver an unreadable result.
        checked = set()

        def attribute(index, semantic):
            accessor = item(doc['accessors'], index)
            if (index, semantic) in checked:
                return
            checked.add((index, semantic))
            vector = accessor['type']
            kind = accessor['componentType']
            if semantic == 'TEXCOORD_0':
                require(vector == 'VEC2' and kind in (5121, 5123, 5126), error, 502)
            elif semantic == 'COLOR_0':
                require(vector in ('VEC3', 'VEC4') and kind in (5121, 5123, 5126), error, 502)
            else:
                require(vector == 'VEC3' and kind == 5126, error, 502)
            unit = {5121: 1, 5123: 2, 5126: 4}[kind]
            offset = accessor.get('byteOffset', 0)
            view = item(doc['bufferViews'], accessor['bufferView'])
            require(accessor.get('normalized', False) is (kind != 5126) and offset % unit == 0
                    and view.get('byteStride', 0) % 4 == 0, error, 502)
            if kind != 5126 or semantic == 'POSITION':
                return
            record = struct.Struct('<' + vector[-1] + 'f')
            stride = view.get('byteStride', record.size)
            start = view.get('byteOffset', 0) + offset
            colour = semantic == 'COLOR_0'
            for i in range(accessor['count']):
                values = record.unpack_from(binary, start + i * stride)
                if not all(map(math.isfinite, values)) or (colour and (min(values) < 0 or max(values) > 1)):
                    raise ImageError(error, 502)

        sources = set()
        for mesh in visible:
            for primitive in item(doc['meshes'], mesh)['primitives']:
                require('targets' not in primitive, error, 502)
                attributes = primitive['attributes']
                attribute(attributes['POSITION'], 'POSITION')
                if not geometry or 'TEXCOORD_0' in attributes:
                    attribute(attributes['TEXCOORD_0'], 'TEXCOORD_0')
                for name in ('NORMAL', 'COLOR_0'):
                    if name in attributes:
                        attribute(attributes[name], name)
                if geometry:
                    require('material' not in primitive, error, 502)
                    continue
                material = item(doc['materials'], primitive['material'])
                color = material['pbrMetallicRoughness']['baseColorTexture']
                sources.add(item(doc['textures'], color['index'])['source'])
        require(geometry or sources, error, 502)
        if geometry:
            info['geometryOnly'] = True
        return dict(info, baseColorMaps=len(sources))
    except (AttributeError, KeyError, TypeError, ValueError, RecursionError):
        raise ImageError(error, 502) from None


def _trellis_file(name):
    # Preserve ComfyUI's exact relative ID for UNETLoader, including Windows separators.
    if not isinstance(name, str) or not 1 <= len(name) <= 200:
        return False
    path = name.replace('\\', '/')
    return (bool(re.fullmatch(r'[\w .()+/\[\]-]+\.safetensors', path, re.IGNORECASE)) and
            all(part and part == part.strip() and not part.endswith('.') for part in path.split('/')) and
            bool(re.search(r'trellis[-_. ]?2(?:[^0-9]|$)', path, re.IGNORECASE)))


def valid_mesh_model(name):
    return isinstance(name, str) and (name in mc.PACKS or _trellis_file(name))


class MeshComfy(Comfy):
    bundle = None

    def __init__(self, port):
        managed = managed_renderer()
        super().__init__(port, managed[1] if managed and managed[0] == port else None)

    def verify_renderer(self):
        if self.bundle:
            self.stats()
            return
        require(local_port() == self.port, 'The local 3D server changed. Start a new job.', 409)
        if self.managed_root:
            require(managed_renderer() == (self.port, self.managed_root), 'The managed renderer changed.', 409)
            self.stats()  # Check the managed input directory and offline flags before sending anything.

    def remove_input(self, uid):
        # Never delete from an external installation or clear unrelated history.
        if self.managed_root and re.fullmatch(UUID, uid):
            folder = self.managed_root / 'input'
            with suppress(OSError):
                if not folder.is_symlink() and not self.managed_root.is_symlink():
                    (folder / f'nexus_{uid}.png').unlink(missing_ok=True)

    def discover_bundle(self, model):
        stats = self.stats()
        require(self.gpu_identity and self.gpu_identity[1] == 'cuda' and
                self.gpu_identity[3] >= working_mib(model) * MIB,
                'Select an NVIDIA GPU with enough VRAM for this model.', 409)
        encoder = ENCODERS[0]
        graph = workflow('sample', encoder, model=model, managed=True, **SMOKE_OPTIONS)
        for node in sorted({value['class_type'] for value in graph.values()}):
            require(node in self.call('/object_info/' + node),
                    f'ComfyUI could not load {node}. Check your GPU driver and retry setup.', 409)
        version = self.call('/system_stats').get('system', {})
        # Per-job ports and temporary directories change. Only bind stable runtime properties.
        self.setup = self.bundle + fingerprint([model, graph, self.gpu_identity, SMOKE_PNG.hex(),
            [version.get(k) for k in ('comfyui_version', 'python_version', 'pytorch_version')],
            [asset.sha256 for asset in mc.BUNDLES[model]['assets']]])
        stats['totalVramMiB'] = self.gpu_identity[3] // MIB
        return encoder, stats

    def discover(self, model=WEIGHTS):
        require(valid_mesh_model(model), 'Select a compatible 3D model.', 400)
        if self.bundle:
            return self.discover_bundle(model)
        if model in mc.PACKS:
            return self.discover_pack(model)
        stats = self.stats()
        require('freeVramMiB' in stats, 'Start ComfyUI with GPU acceleration enabled.', 409)
        for folder, names in (('diffusion_models', [model]), ('vae', [SHAPE, TEXTURE]),
                              ('background_removal', [MASK])):
            files = self.call('/models/' + folder)
            require(isinstance(files, list), 'ComfyUI returned an invalid model list.', 502)
            for name in names:
                require(name in files, f'Install {name} in ComfyUI/models/{folder}.', 409)
        files = self.call('/models/clip_vision')
        encoder = next((item for item in ENCODERS if item in files), None)
        require(encoder, f'Install {ENCODERS[0]} in ComfyUI/models/clip_vision.', 409)
        # Ask for individual core schemas to avoid pulling the entire custom node registry.
        for name in ('Trellis2Conditioning', 'RemeshMesh', 'BakeTextureFromVoxel', 'SaveGLB'):
            require(name in self.call('/object_info/' + name), f'Update ComfyUI to include the {name} node.', 409)
        # Stable fields only. Free memory fluctuates even when nothing has changed.
        system = self.call('/system_stats')
        gpu = next(iter(system.get('devices') or []), {})
        require(gpu.get('name', gpu.get('type')) == stats['device'] and gpu.get('type') != 'cpu',
                'GPU changed during discovery. Check the device and refresh.', 409)
        self.base_setup = fingerprint(['textured-scene-v4', self.port, {k: gpu.get(k) for k in ('name', 'type', 'index', 'vram_total')},
                                  {k: system.get('system', {}).get(k) for k in
                                   ('comfyui_version', 'pytorch_version', 'python_version', 'argv')},
                                  workflow('sample', encoder, **SMOKE_OPTIONS), SMOKE_PNG.hex()])
        self.setup = self.setup_for_model(model)
        return encoder, stats

    def discover_pack(self, model):
        require(mc.installed(model), 'Download or verify this model in 3D Studio first.', 409)
        require(not self.managed_root, 'Use external ComfyUI with the 3D extension on this PC. See 3D model setup.', 409)
        if model in (mc.DIRECT, mc.HI3D):
            encoder, stats = self.discover(WEIGHTS)
            base = self.setup
            if model == mc.HI3D:
                nodes = ('Hi3DCheckpointLoader', 'Hi3DConditioning', 'Hi3DRefineStage', 'Hi3DSampler', 'VAEDecodeHi3D')
                require(mc.HI_CHECKPOINT in self.call('/models/checkpoints') and
                        set(mc.HI_VISION).issubset(self.call('/models/clip_vision')),
                        'Add the Gateway Hi3D folders to external ComfyUI and restart it.', 409)
            else:
                nodes = ('Direct3DV3ModelLoader', 'Direct3DV3RefineMesh')
        else:
            encoder, stats = None, self.stats()
            require(MASK in self.call('/models/background_removal'), 'Add BiRefNet to ComfyUI/models/background_removal.', 409)
            nodes = ('LoadKandinsky3D', 'GenerateKandinsky3DMesh', 'SaveKandinsky3DMesh', 'InvertMask',
                     'LoadBackgroundRemovalModel', 'RemoveBackground')
            base = None
        require(self.gpu_identity and self.gpu_identity[1] == 'cuda' and self.gpu_identity[3] >= working_mib(model) * MIB,
                'Use the NVIDIA GPU and check available VRAM on the Gateway PC.', 409)
        schemas = {}
        for node in nodes:
            entry = self.call('/object_info/' + node).get(node)
            require(isinstance(entry, dict), f'Install the {mc.PACKS[model]["name"]} ComfyUI nodes on the PC.', 409)
            if node == 'Direct3DV3ModelLoader':
                choices = entry.get('input', {}).get('required', {}).get('model', [])
                options = choices[0] if choices and isinstance(choices[0], list) else (
                    choices[1].get('options', []) if len(choices) > 1 and isinstance(choices[1], dict) else [])
                require(mc.DIRECT_FOLDER in options, 'Add the Gateway direct3d_v3 folder to external ComfyUI and restart it.', 409)
            schemas[node] = entry
        version = self.call('/system_stats').get('system', {})
        self.setup = fingerprint(['mesh-pack-v1', model, base, self.port, self.gpu_identity, schemas,
                                  {k: version.get(k) for k in ('comfyui_version', 'pytorch_version', 'python_version', 'argv')},
                                  [a.sha256 for a in mc.PACKS[model]['assets']],
                                  workflow('sample', encoder, model=model, **SMOKE_OPTIONS), SMOKE_PNG.hex()])
        return encoder, stats

    def setup_for_model(self, model):
        return self.base_setup if model == WEIGHTS else fingerprint([self.base_setup, model])

    def result(self, uid, record, verify):
        require(record.get('status', {}).get('status_str') == 'success',
                'ComfyUI could not generate the mesh. Check VRAM, weights and node versions.', 502)
        files = record.get('outputs', {}).get('save', {}).get('3d', [])
        require(len(files) == 1 and isinstance(files[0], dict), 'ComfyUI did not export a single GLB.', 502)
        item = files[0]
        name = item.get('filename')
        require(item.get('type') == 'output' and not item.get('subfolder') and isinstance(name, str)
                and re.fullmatch('nexus_' + re.escape(uid) + r'_\d{5,8}_\.glb', name),
                'ComfyUI returned an unexpected GLB reference.', 502)
        with self.client.stream('GET', '/view', params={'filename': name, 'type': 'output'}) as response:
            require(response.status_code == 200 and response.headers.get('content-encoding', 'identity') == 'identity',
                    'The exported GLB is unavailable.', 502)
            data = bytearray()
            for chunk in response.iter_bytes():
                verify()
                require(len(data) + len(chunk) <= MAX_OUTPUT, 'GLB exceeds the 96 MiB output limit.', 502)
                data.extend(chunk)
        return bytes(data)

    def missing_prompt(self, uid):
        # A restarted backend can lose its queue and history. Older servers
        # without a per-job API return a generic 404, which proves nothing.
        with self.client.stream('GET', '/api/jobs/' + uid) as response:
            if response.status_code != 404:
                return False
            data = bytearray()
            for chunk in response.iter_bytes():
                if len(data) + len(chunk) > 1024:
                    return False
                data.extend(chunk)
            with suppress(ValueError):
                return json.loads(data) == {'error': 'Job not found'}
            return False

    def generate(self, job, source, verify, publish):
        """Persist the assigned prompt ID before dispatch. A lost acknowledgement is read-only recovery."""
        uid = job['promptId']
        submitted = job['status'] == 'running'
        client_id = uid.replace('-', '')
        if submitted:
            self.verify_renderer()
        with self.observe(client_id) as read:
            if not submitted:
                model = job.get('model', WEIGHTS)
                encoder, stats = self.discover() if model == WEIGHTS else self.discover(model)
                if self.bundle and job['operation'] == 'smoke':
                    job['setup'] = self.setup
                require(job.get('setup') == self.setup, TEST_REQUIRED, 409, 'MESH_TEST_REQUIRED')
                self.verify_renderer()
                if job.get('unloadIdle'):
                    stats = self.upload_stats(job, working_mib(model), verify)
                else:
                    require(stats['freeVramMiB'] >= working_mib(model),
                            'GPU memory changed. Wait for other work to finish and try again.', 409)
                verify()
                if self.bundle:
                    stats['totalVramMiB'] = self.gpu_identity[3] // MIB
                self.upload(source, f'nexus_{uid}.png')
                try:
                    graph = workflow(uid, encoder, model=job.get('model', WEIGHTS), managed=bool(self.bundle),
                                     **job['options'])
                    self.verify_renderer()
                    verify()
                    publish(5, 'Building a 3D model on this PC', stats)
                except Exception:
                    self.remove_input(uid)
                    raise
                try:
                    receipt = self.call('/prompt', json=dict(prompt=graph, client_id=client_id, prompt_id=uid))
                    require(receipt.get('prompt_id') == uid, 'Update ComfyUI to support client-assigned job IDs.', 409)
                except httpx.HTTPError:
                    pass
            last_contact = time.monotonic()
            # Give a fresh dispatch time to enter the backend queue. During
            # restart recovery the prompt is already expected to be present.
            probe_at = last_contact + (0 if submitted else 15)
            missing = False
            while time.time() - job['created'] < 1800:
                verify()
                try:
                    record = self.call('/history/' + uid).get(uid)
                    if record:
                        # A terminal history entry has already left the queue. Sending a
                        # second cancellation can mask the real processing/export error.
                        finished = record.get('status', {}).get('status_str') in ('success', 'error')
                        if finished:
                            self.remove_input(uid)
                        publish(97, 'Checking the exported model', finished=finished)
                        data = self.result(uid, record, verify)
                        info = generated_model(data, smoke=job['operation'] == 'smoke', geometry=job.get('model') == mc.KANDI)
                        return data, 'model.glb', 'model/gltf-binary', dict(
                            info, model=job.get('model', WEIGHTS), renderer='ComfyUI', device=job.get('device', ''),
                            **{k: v for k, v in job['options'].items() if k != 'texture_size' or job.get('model') != mc.KANDI})
                    if time.monotonic() >= probe_at:
                        verify()
                        absent = self.missing_prompt(uid)
                        if absent and missing:
                            # Only fail on two independent, job-specific misses.
                            # Never resubmit a potentially executed generation.
                            publish(0, 'Local prompt unavailable', finished=True)
                            raise ImageError('ComfyUI no longer has this job. Check its output folder before starting again.', 409)
                        missing = absent
                        probe_at = time.monotonic() + (1 if absent else 15)
                    last_contact = time.monotonic()
                except httpx.HTTPError:
                    require(time.monotonic() - last_contact < 45, OFFLINE, 503)
                deadline = time.monotonic() + .75
                while time.monotonic() < deadline:
                    frame = read(max(0, deadline - time.monotonic()))
                    if frame is None:
                        time.sleep(max(0, deadline - time.monotonic()))
                        break
                    update = mesh_progress(frame, uid)
                    if update:
                        publish(*update)
            raise ImageError('3D generation timed out. Check the ComfyUI queue before trying again.', 504)


def mesh_progress(frame, uid):
    if not isinstance(frame, str):
        return None
    with suppress(ValueError, TypeError, AttributeError, RecursionError):
        message = json.loads(frame)
        data = message.get('data') or {}
        if data.get('prompt_id') == uid and message.get('type') in {'executing', 'progress'}:
            node = data.get('node')
            stage = {'model': (6, 0, 'Loading the selected 3D model'),
                     'hi_sample_512': (52, 6, 'Refining the silhouette'),
                     'hi_sample_1024': (58, 6, 'Refining the surface'),
                     'hi_sample_1536': (64, 6, 'Adding fine detail'),
                     'generate': (10, 80, 'Generating geometry'), 'refine': (52, 20, 'Refining the surface'),
                     'mask': (7, 0, 'Separating the subject'), 'conditioning': (8, 0, 'Reading the image'),
                     'structure': (10, 15, 'Finding the silhouette'), 'shape': (25, 25, 'Building geometry'),
                     'texture': (50, 20, 'Generating materials'), 'remesh': (50, 0, 'Remeshing'),
                     'unwrap': (65, 0, 'Unwrapping UVs'), 'bake': (75, 0, 'Baking textures'),
                     'normal': (80, 0, 'Baking normals'), 'ao': (85, 0, 'Baking occlusion'),
                     'save': (95, 0, 'Exporting GLB')}.get(node)
            if stage:
                start, length, label = stage
                value, total = data.get('value', 0), data.get('max', 1)
                if type(value) is int and type(total) is int and 0 <= value <= total and total > 0:
                    return start + length * value // total, label
    return None


def capabilities(adapter=MeshComfy, qualified_setup=None):
    from v14.mesh_blender import BLENDER_OPERATIONS, blender_available
    blender = blender_available()
    device, ready, models, names, message = {}, False, [], [], OFFLINE
    try:
        with closing(adapter(local_port())) as client:
            files = client.call('/models/diffusion_models')
            require(isinstance(files, list), 'ComfyUI returned an invalid model list.', 502)
            names = sorted({name for name in files if _trellis_file(name)},
                           key=lambda name: (name != WEIGHTS, name.casefold(), name))
            if names:
                _, device = client.discover() if names[0] == WEIGHTS else client.discover(names[0])
                ready = True
            proofs = qualified_setup() if callable(qualified_setup) else qualified_setup
            for name in names:
                proof = proofs.get(name) if isinstance(proofs, dict) else proofs if name == WEIGHTS else None
                qualified = bool(proof and client.setup_for_model(name) == proof)
                status = 'Local GPU test passed.' if qualified else TEST_REQUIRED
                models.append(dict(id=name, ready=qualified, message=status, available=True))
            if not names:
                message = 'Install a compatible TRELLIS.2 model in ComfyUI/models/diffusion_models.'
    except ImageError as exc:
        message = str(exc)
    except (httpx.HTTPError, KeyError, TypeError, AttributeError, OSError, ValueError):
        pass
    if not models:
        models = [dict(id=name, ready=False, available=False, message=message) for name in names or [WEIGHTS]]
    # Each extension is independently optional. A missing default must not hide a working pack.
    for key in mc.PACKS:
        if not mc.installed(key):
            continue
        try:
            with closing(adapter(local_port())) as client:
                _, device = client.discover(key)
                proofs = qualified_setup() if callable(qualified_setup) else qualified_setup
                passed = isinstance(proofs, dict) and proofs.get(key) == client.setup
                models.append(dict(id=key, ready=passed, available=True,
                                   message='Local GPU test passed.' if passed else TEST_REQUIRED))
                ready = True
        except (ImageError, httpx.HTTPError, KeyError, TypeError, AttributeError, OSError, ValueError) as exc:
            models.append(dict(id=key, ready=False, available=False, message=str(exc) if isinstance(exc, ImageError)
                               else 'Start external ComfyUI with the matching 3D extension on the PC.'))
    for key in mc.BUNDLES:
        stamp = mesh_setup.installed(mc.desktop_root(), key)
        if stamp:
            proofs = qualified_setup() if callable(qualified_setup) else qualified_setup
            passed = isinstance(proofs, dict) and proofs.get(key, '').startswith(stamp)
            models = [item for item in models if item['id'] != key]
            models.append(dict(id=key, ready=passed, available=True,
                               message='Local GPU test passed.' if passed else TEST_REQUIRED))
            ready = True
    qualified = any(model['ready'] for model in models)
    # Report an actionable error instead of silently hiding part of the catalog.
    if len(json.dumps(models, ensure_ascii=False).encode()) > 1_990_000:
        models = [dict(id=WEIGHTS, ready=False, available=False,
                       message='Too many 3D models for one response. Reduce the ComfyUI diffusion_models catalog.')]
        ready = qualified = False
    operations = (['generate'] if qualified else []) + (['smoke'] if ready else []) + (list(BLENDER_OPERATIONS) if blender else [])
    return dict(schemaVersion=1, blender=blender, comfyui=ready, qualified=qualified, operations=operations,
                supportsIdleModelSwitch=ready,
                models=models + [dict(id='blender', ready=blender, message='Blender is installed.' if blender else
                                     'Install Blender or set NEXUS_BLENDER to its executable.')],
                max_input_bytes=MAX_INPUT, max_output_bytes=MAX_OUTPUT, **device)
