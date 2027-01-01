"""Curated ComfyUI assets and workflows. Only these exact bytes may be installed remotely."""
from dataclasses import dataclass


@dataclass(frozen=True)
class Asset:
    repo: str
    source: str
    destination: str
    sha256: str

    @property
    def url(self):
        return f'https://huggingface.co/{self.repo}/resolve/main/{self.source}'


def asset(repo, source, destination, digest):
    return Asset(repo, source, destination, digest)


Z_REPO = 'Comfy-Org/Z-Image-Turbo'
Q_REPO = 'Comfy-Org/Qwen-Image'
CATALOG = {
    'sd15': dict(name='Stable Diffusion 1.5', family='checkpoint', speed='Fast', memory='Low',
                 license='CreativeML Open RAIL-M', assets=(
        asset('Comfy-Org/stable-diffusion-v1-5-archive', 'v1-5-pruned-emaonly-fp16.safetensors',
              'checkpoints/v1-5-pruned-emaonly-fp16.safetensors',
              'e9476a13728cd75d8279f6ec8bad753a66a1957ca375a1464dc63b37db6e3916'),)),
    'sdxl': dict(name='Stable Diffusion XL', family='checkpoint', speed='Quality', memory='Moderate',
                 license='Open RAIL++', assets=(
        asset('stabilityai/stable-diffusion-xl-base-1.0', 'sd_xl_base_1.0.safetensors',
              'checkpoints/sd_xl_base_1.0.safetensors',
              '31e35c80fc4829d14f90153f4c74cd59c90b779f6afe05a74cd6120b893f7e5b'),)),
    'z-turbo': dict(name='Z-Image Turbo', family='zimage', speed='Fast', memory='Moderate–high',
                    license='Apache-2.0', assets=(
        asset(Z_REPO, 'split_files/diffusion_models/z_image_turbo_bf16.safetensors',
              'diffusion_models/z_image_turbo_bf16.safetensors',
              '2407613050b809ffdff18a4ac99af83ea6b95443ecebdf80e064a79c825574a6'),
        asset(Z_REPO, 'split_files/text_encoders/qwen_3_4b.safetensors',
              'text_encoders/qwen_3_4b.safetensors',
              '6c671498573ac2f7a5501502ccce8d2b08ea6ca2f661c458e708f36b36edfc5a'),
        asset(Z_REPO, 'split_files/vae/ae.safetensors', 'vae/ae.safetensors',
              'afc8e28272cd15db3919bacdb6918ce9c1ed22e96cb12c4d5ed0fba823529e38'))),
    'qwen': dict(name='Qwen Image', family='qwen', speed='Quality', memory='High',
                 license='Apache-2.0', assets=(
        asset(Q_REPO, 'split_files/diffusion_models/qwen_image_fp8_hq.safetensors',
              'diffusion_models/qwen_image_fp8_hq.safetensors',
              'd6027c88c850c25f56752d9d0ab79910c5d04e9e8515d00301c5c9301210ce4c'),
        asset(Q_REPO, 'split_files/text_encoders/qwen_2.5_vl_7b_fp8_scaled.safetensors',
              'text_encoders/qwen_2.5_vl_7b_fp8_scaled.safetensors',
              'cb5636d852a0ea6a9075ab1bef496c0db7aef13c02350571e388aea959c5c0b4'),
        asset(Q_REPO, 'split_files/vae/qwen_image_vae.safetensors', 'vae/qwen_image_vae.safetensors',
              'a70580f0213e67967ee9c95f05bb400e8fb08307e017a924bf3441223e023d1f'))),
}


# The edit model uses the same Qwen encoder and VAE as the generation model.
CATALOG['qwen-edit'] = dict(
    name='Qwen Image Edit 2509', family='qwen-edit', speed='Quality', memory='High',
    license='Apache-2.0', assets=(
        asset('Comfy-Org/Qwen-Image-Edit', 'split_files/diffusion_models/qwen_image_edit_2509_fp8_e4m3fn.safetensors',
              'diffusion_models/qwen_image_edit_2509_fp8_e4m3fn.safetensors',
              '318568f61951ab9da21100c7b896e3c1da67f0d2efad6421545e022cfaa2b2b4'),
        *CATALOG['qwen']['assets'][1:]))

CATALOG['sdxl-turbo'] = dict(name='SDXL Turbo', family='checkpoint', speed='Fast', memory='Moderate',
    license='Stability AI license', assets=(
        asset('stabilityai/sdxl-turbo', 'sd_xl_turbo_1.0_fp16.safetensors',
              'checkpoints/sd_xl_turbo_1.0_fp16.safetensors',
              'e869ac7d6942cb327d68d5ed83a40447aadf20e0c3358d98b2cc9e270db0da26'),))
for key, name, repo, filename, digest, license_name in (
    ('flux1-schnell', 'FLUX.1 Schnell', 'Comfy-Org/Flux-1-Schnell', 'flux1-schnell-fp8.safetensors',
     'ead426278b49030e9da5df862994f25ce94ab2ee4df38b556ddddb3db093bf72', 'Apache-2.0'),
    ('flux1-dev', 'FLUX.1 Dev', 'Comfy-Org/Flux-1-Dev', 'flux1-dev-fp8.safetensors',
     '8e91b68084b53a7fc44ed2a3756d821e355ac1a7b6fe29be760c1db532f3d88a', 'FLUX.1 Dev license'),
):
    CATALOG[key] = dict(name=name, family='flux1', speed='Fast' if key.endswith('schnell') else 'Quality',
                        memory='High', license=license_name, assets=(
        asset(repo, filename, 'checkpoints/' + filename, digest),))

CATALOG['flux2-klein-4b'] = dict(name='FLUX.2 Klein 4B', family='flux2', speed='Fast', memory='Moderate',
    license='FLUX.2 Klein license', assets=(
        asset('Comfy-Org/Flux-2-Klein-4B', 'split_files/diffusion_models/flux-2-klein-4b.safetensors',
              'diffusion_models/flux-2-klein-4b.safetensors',
              'ec3d4e733a771f61c052fb4856c48b336c55eaf2c65487c2a1faeb9bbda7a343'),
        asset('Comfy-Org/Flux-2-Klein-4B', 'split_files/text_encoders/qwen_3_4b_fp4_flux2.safetensors',
              'text_encoders/qwen_3_4b_fp4_flux2.safetensors',
              '3eab03a77adb0ee5304a4e677d5c10ac22f9049c1d7c894adca4f8bb39206ca8'),
        asset('Comfy-Org/Flux-2-Klein-4B', 'split_files/vae/flux2-vae.safetensors',
              'vae/flux2-vae.safetensors',
              '868fe7b343cc8f3a19dbcfcafbc3d5f888802be3f89bd81b65b3621a066ce8f3')))


# Official compact ComfyUI components; no optional prompt enhancer.
CATALOG['ming-02-design'] = dict(name='Ming-Image-0.2-Design', family='ming', speed='Quality',
    memory='High · 16 GB with offloading (unverified)', license='MIT', assets=(
        asset('Comfy-Org/Ming-Image', 'diffusion_models/ming_image_0.2_design_int8_convrot.safetensors',
              'diffusion_models/ming_image_0.2_design_int8_convrot.safetensors',
              '40732a86d99e47df8decc99acdee45ee42fd5d7ea6d3c70d5b6d40ec999a55a1'),
        asset('Comfy-Org/Ming-Image', 'text_encoders/ming_image_0.2_ling_mini_2.0_w4a8.safetensors',
              'text_encoders/ming_image_0.2_ling_mini_2.0_w4a8.safetensors',
              '568f398909e5333877f8eae6167f97550541b6b568cf130da7b6900083c20cb0'),
        asset('Comfy-Org/Ming-Image', 'vae/ming_image_vae_bf16.safetensors',
              'vae/ming_image_vae_bf16.safetensors',
              '7f5bed402dc8c77dc2e0ab1929a85d4df433b7cf7b599dfa8c353da98db0b90a'),
    ))


def installed(root, spec):
    # Discovery is fast. Downloads are verified before atomic activation.
    return all((root / 'ComfyUI_windows_portable' / 'ComfyUI' / 'models' / a.destination).is_file()
               for a in spec['assets'])


def relative_parts(path):
    parent, _, name = path.replace('\\', '/').rpartition('/')
    return parent, name


def component_index(names):
    """Keep exact loader strings. Refuse ambiguous case/separator aliases."""
    index = {}
    for name in names:
        folder, leaf = relative_parts(name)
        key = (folder, leaf.casefold())
        index[key] = name if key not in index or index[key] == name else None
    return index


def component(index, folder, *options):
    for parent in (folder, ''):
        for option in options:
            key = (parent, option.casefold())
            if key in index:
                return index[key]
    return None


def comfy_models(files):
    """Match complete component sets in the same relative folder or the model root."""
    result = []
    encoders = component_index(files.get('text_encoders', []))
    vaes = component_index(files.get('vae', []))
    for key, spec in CATALOG.items():
        family = spec['family']
        if family == 'flux2' or family == 'checkpoint':
            continue  # Discovered directly by the renderer.
        paths = [a.destination.split('/', 1) for a in spec['assets']]
        kind, primary = paths[0]
        for weights in files.get(kind, []):
            folder, name = relative_parts(weights)
            if name.casefold() != primary.casefold():
                continue
            label = spec['name'] + (' · ' + folder if folder else '')
            if kind == 'checkpoints':
                if family == 'flux1':
                    result.append(dict(id='flux1/' + weights, name=label, weights=weights,
                                       family='flux1', maxReferences=0, mask=False, negative=False,
                                       speed=spec['speed'], memory=spec['memory']))
                continue
            encoder = component(encoders, folder, paths[1][1])
            vae = component(vaes, folder, paths[2][1])
            if encoder and vae:
                result.append(dict(id=key + '/' + weights, name=label, weights=weights,
                                   encoder=encoder, vae=vae, family=family,
                                   maxReferences=1 if family == 'qwen-edit' else 0, mask=False, negative=False,
                                   maxCount=1, speed=spec['speed'], memory=spec['memory']))
    return result


# Approximate total download sizes in decimal GB, including required components.
DOWNLOAD_GB = {'ming-02-design': 19.3, 'flux2-klein-4b': 14, 'sdxl-turbo': 7, 'flux1-schnell': 17, 'flux1-dev': 17, 'sd15': 2.2, 'sdxl': 6.9, 'z-turbo': 16.5, 'qwen': 32, 'qwen-edit': 32}
