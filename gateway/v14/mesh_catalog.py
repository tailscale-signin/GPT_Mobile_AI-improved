"""Fixed 3D data assets for existing external renderers and isolated Windows bundles."""
import os
from pathlib import Path

from v14.image_catalog import Asset
from v14.image_market_state import read_state, verified_files

HI3D = 'hi3d-v1-fp16'
KANDI = 'kandinsky3d-geo'
DIRECT = 'direct3d-v3-1.1-int8'
DIRECT_FOLDER = 'Gateway-Direct3D-V3-1.1-INT8'
DINO = 'facebook/dinov3-vith16plus-pretrain-lvd1689m'


class MeshAsset(Asset):
    mesh_asset = True


def _assets(repo, revision, folder, hashes):
    return tuple(MeshAsset(repo, path, folder + '/' + path, digest, revision) for path, digest in hashes)


_KANDI = _assets('ai-forever/Kandinsky3D-geo', 'a01e741b3367179a23bef6a338518fc059aca212', KANDI, (
    ('coarse_scheduler/scheduler_config.json', '5420bd572b9a520774c50d79a8bb511f73bf58e691c2a38e4763435625cea197'),
    ('coarse_transformer/config.json', '05510e8f0387506b0ecd6cda8ca58f6708b526d2f747123157597ffe8c27d19f'),
    ('coarse_transformer/diffusion_pytorch_model.safetensors', 'ef97198bea4fe8c4ffd0b57470310c88a29c569ebdc348d9006e83b52119005c'),
    ('coarse_vae/config.json', '93bf1a5fb20c37e1bd8e2a886665e3a3135c473b04a0c453cb6d664f9dd70b6d'),
    ('coarse_vae/diffusion_pytorch_model.safetensors', 'b0f8506bccade72fafd9e7ac67f54a42f7d66b72ef25e227c4248303f93636a9'),
    ('image_processor/preprocessor_config.json', '7e42159a180f6c828729420085e15949e5481201c3d4f4f7846619a5d43d5e6f'),
    ('model_index.json', '6b1c6a742f1c8a7dd50a3c7e7fdcf8b6d652cd7dd04a0283c433bc89a85d5ea1'),
    ('postprocessing_config.json', '909c81294f3dd463d9fe1d138ea8668dba8b4a490973cc05ad94bdfcbf1bc5c4'),
    ('scheduler/scheduler_config.json', '5420bd572b9a520774c50d79a8bb511f73bf58e691c2a38e4763435625cea197'),
    ('transformer/config.json', '701e54da2d6bf2a78757a3bd527e8ede3014b0adad52a169bc0f6b860eff9a36'),
    ('transformer/diffusion_pytorch_model.safetensors', '7c47a90c1ed626ce979557eb56c55c2ea0dd83a671c24cc49a70a8c34e71d183'),
    ('vae/config.json', 'bc60753efac17fd82597fe6201d2b576955751c75e7f9873faa4180118347e17'),
    ('vae/diffusion_pytorch_model.safetensors', '32bc8fa1e87131d7fb3f941714ff7850f03b31cbdd34adb6ab512f67522d13a4'),
))

# Load only the 512 and 1024 refinement stages. TRELLIS.2 supplies the coarse mesh and PBR.
_DIRECT = _assets('visualbruno/Direct3D-V3-1.1-int8', 'c0a2b66f8e7427480542ecc03d4248e32fd5755a',
                  'direct3d_v3/' + DIRECT_FOLDER, (
    ('config.json', 'b1a5b5d1e10a321c414ce6fc080323e65f4b5cb57e8856cf7cd1c930f6e16809'),
    ('model_index.json', '975dd6093a854b269ba3e74edb4040a864a9aceb92b94a4e8d66c3d71967bfe1'),
    ('shape_transformers_1024/config.json', '613d7eb22086b8e9bfbb62b514deb823c4e586595265c87d5fd498583cb05f66'),
    ('shape_transformers_1024/model.safetensors', '19165c95d28c61fd9c8e994e7b272c65ed797773ff8498cc001a0cd373219bb7'),
    ('shape_transformers_512/config.json', '9f74e2d624c1e00c5ca7f34fdc2679aaabaedf8d13a7769f9ff728d8e34f00f0'),
    ('shape_transformers_512/model.safetensors', '0f707e945634f3ea8515e239924703f24ed7d41198c865e9c7db2d07956f902a'),
))

_HI3D = _assets('Aero-Ex/ComfyUI-Hi3D', '10e577aabc5c3c748f56b1fcc91178f581039312', 'hi3d', (
    ('checkpoints/hi3d_v1.safetensors', '4ab3accc886a8e1ffc799c07d111aa08e1b91b21579730a7e56e4ea626644bfb'),
    ('clip_vision/clip-vit-large-patch14.safetensors', 'a2bf730a0c7debf160f7a6b50b3aaf3703e7e88ac73de7a314903141db026dcb'),
    ('clip_vision/dinov2-large.safetensors', '399fba97a95f22c36834418bc69373364a99af3a1153da1c0fb31db567c92e23'),
))
HI_CHECKPOINT = 'hi3d_v1.safetensors'
HI_VISION = ('dinov2-large.safetensors', 'clip-vit-large-patch14.safetensors')

PACKS = {
    HI3D: dict(name='Hi3D 1.0 FP16', family='hi3d', speed='Three-stage refinement', license='Hi3D Open License 1.0',
               memory='Textured · Includes both vision encoders · Requires TRELLIS.2 INT8',
               downloadGB=10.66, assets=_HI3D),
    KANDI: dict(name='Kandinsky3D Geo', family='kandinsky3d', speed='CPU offload', license='Apache-2.0',
                memory='Geometry only · 16 GB GPU, 32 GB RAM · Complex shapes may need more',
                downloadGB=14.67, assets=_KANDI),
    DIRECT: dict(name='Direct3D-V3 1.1 INT8', family='direct3d', speed='Staged refinement', license='MIT',
                 memory='Textured · 16 GB GPU target · Requires TRELLIS.2 INT8',
                 downloadGB=3.43, assets=_DIRECT),
}


def desktop_root():
    root = os.getenv('GATEWAY_DESKTOP_ROOT')
    return Path(root).resolve() if root else None


def installed(key):
    root = desktop_root()
    return bool(root and verified_files(root, PACKS[key], read_state(root).get(key, {})))


TRELLIS = 'trellis_2_int8_convrot.safetensors'
_BASE = (
    MeshAsset('Comfy-Org/TRELLIS.2', 'clip_vision/dino_v3_vit_l.safetensors',
              'clip_vision/dino_v3_vit_l.safetensors',
              '5cb785e458de7c460579082418af81f5c62380c181599344bdc60898c63468ee', '430a9d09b2416687018c8fe8edced2ad4858a439'),
    MeshAsset('Comfy-Org/TRELLIS.2', 'diffusion_models/trellis_2_int8_convrot.safetensors',
              'diffusion_models/trellis_2_int8_convrot.safetensors',
              'd01952ad137213f6a868f86b6b877026276f84af5eec23069217475a0bad3a31', '430a9d09b2416687018c8fe8edced2ad4858a439'),
    MeshAsset('Comfy-Org/TRELLIS.2', 'vae/trellis_2_shape_vae_bf16.safetensors',
              'vae/trellis_2_shape_vae_bf16.safetensors',
              'de0cb4949a76c59ee5c091a995a69bcc8c51d5aeda939f0c641a50d2a72341f4', '430a9d09b2416687018c8fe8edced2ad4858a439'),
    MeshAsset('Comfy-Org/TRELLIS.2', 'vae/trellis_2_texture_vae_bf16.safetensors',
              'vae/trellis_2_texture_vae_bf16.safetensors',
              '714e5ebf094a610e12a8e3b5175c18a62f37f6ea4218acb6073644456b73ab0e', '430a9d09b2416687018c8fe8edced2ad4858a439'),
)
_MASK = (
    MeshAsset('Comfy-Org/BiRefNet', 'background_removal/birefnet.safetensors',
              'background_removal/birefnet.safetensors',
              '9ab37426bf4de0567af6b5d21b16151357149139362e6e8992021b8ce356a154', '884af709e9b795d89dafbf97f29c8d6a2386f5c6'),
)
_NATIVE = (
    MeshAsset('Comfy-Org/Direct3D-v3', 'clip_vision/dino_v3_vit_h_bf16.safetensors',
              'clip_vision/dino_v3_vit_h_bf16.safetensors',
              'a29ef35101a16966972a0d50732a6f3a608ff7cfffb2afa9bbe9007cb842cc53', 'b50da7ca022f19be7bd6897941ec52e333deebc9'),
    MeshAsset('Comfy-Org/Direct3D-v3', 'diffusion_models/direct3d_v3_1.1_1024_int8_convrot.safetensors',
              'diffusion_models/direct3d_v3_1.1_1024_int8_convrot.safetensors',
              '036d920e714c7c55ccaa5a7562db935e2c312ee7f48babaf8f9061a1834a8c67', 'b50da7ca022f19be7bd6897941ec52e333deebc9'),
    MeshAsset('Comfy-Org/Direct3D-v3', 'diffusion_models/direct3d_v3_1.1_512_int8_convrot.safetensors',
              'diffusion_models/direct3d_v3_1.1_512_int8_convrot.safetensors',
              '97cd9133a051fe0b0d1035afac370ffaf572f5ec421a7f4a25c1c2fa2fa86f1f', 'b50da7ca022f19be7bd6897941ec52e333deebc9'),
)

_DINO = MeshAsset(DINO, 'model.safetensors', 'dino/model.safetensors',
                  '3e1d4d18b9bfa9f28fad8e9de6a783f1313532d3460efa4cd0b12521d81d1a4d',
                  'c807c9eeea853df70aec4069e6f56b28ddc82acc')
COMMON = _BASE + _MASK
BUNDLES = {
    TRELLIS: dict(name='TRELLIS.2 INT8', family='trellis2', license='MIT', speed='Base model',
                  memory='Textured · Includes vision, masking and both VAEs', downloadGB=8.95, assets=COMMON),
    DIRECT: dict(PACKS[DIRECT], assets=COMMON + _NATIVE, downloadGB=13.80,
                 memory='Textured · Includes TRELLIS.2 and native 512 + 1024 refinement'),
    HI3D: dict(PACKS[HI3D], assets=COMMON + _HI3D, downloadGB=19.61,
               memory='Textured · Includes TRELLIS.2, Hi3D nodes and both encoders'),
    KANDI: dict(PACKS[KANDI], assets=(_DINO,) + _MASK + _KANDI, downloadGB=18.48,
                memory='Geometry · Needs DINOv3 access, CUDA 12.8 toolkit, VS 2022 C++ and 32 GB RAM'),
}
MANAGED = {'auto-' + name: spec for name, spec in BUNDLES.items()}
