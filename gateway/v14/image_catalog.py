"""Curated ComfyUI assets and workflows. Only these exact bytes may be installed remotely."""
from dataclasses import dataclass

from v14.image_model_profiles import FAMILY_LIMITS, basename, model_files, normalized


@dataclass(frozen=True)
class Asset:
    repo: str
    source: str
    destination: str
    sha256: str
    revision: str = 'main'

    @property
    def url(self):
        return f'https://huggingface.co/{self.repo}/resolve/{self.revision}/{self.source}'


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


# Black Forest Labs' official ComfyUI bundle. Keep the publisher revision, byte
# counts and SHA-256s together so both clients display the same total on disk.
FLUX3_REPO = 'black-forest-labs/flux-3-image-klein-comfy'
FLUX3_REVISION = '09192d1abae1e57e1a2fcbc5b701cd1d9e2abd51'
_FLUX3_FILES = {
    'diffusion_models/flux3-image-klein-base-bf16.safetensors':
        (11_076_957_072, '5c921759dc03663dbb67df11d8e3d317d2d5b893b31b969c95dc77ebf861b19c'),
    'diffusion_models/flux3-image-klein-base-int8-convrot.safetensors':
        (5_807_427_339, '8949ecfc1bf3871b08be02cf43ec7276a4914e1a86eade6b5eb8f4204426bc92'),
    'diffusion_models/flux3-image-klein-base-nvfp4.safetensors':
        (5_257_238_192, 'f99714a57ada7b7f39ebb7d916a1b842324c8ec483943816f5b3ea5c062b08a9'),
    'diffusion_models/flux3-image-klein-bf16.safetensors':
        (11_097_404_512, 'c3e9813cdd049c831c836b2e9db61150e49a93fc1a4c63b256494642fee0bd7c'),
    'diffusion_models/flux3-image-klein-int8-convrot.safetensors':
        (5_827_874_779, '847d8933548afd93df4af2cac2498e70891bf28d9dae06d695f536992e168fe2'),
    'diffusion_models/flux3-image-klein-nvfp4.safetensors':
        (5_277_685_632, '15d421e2558443fcf83ba46f3cd884d9d181c2c7a0a7bdcd2974af234a2d4f5c'),
    'text_encoders/qwen3.5_9b_flux3_prompt_upsampler_int8_convrot.safetensors':
        (9_748_113_996, 'cb8cb9b9dcd2569509de755dca54d96fd93a16a7aabfd2f4051f0a144230620f'),
    'text_encoders/qwen3vl_4b_bf16.safetensors':
        (8_875_719_408, 'f0b24fc5c8d7c0ea6ca909da14c20af5cac53f22506be942c6c956f838b9630f'),
    'text_encoders/qwen3vl_4b_int8_convrot.safetensors':
        (4_858_559_240, '32de113cbf8282b02cbff0794b637b9d6676da09314a1db5a30bcea9bf4ee01c'),
    'vae/flux2-vae.safetensors':
        (336_211_292, '868fe7b343cc8f3a19dbcfcafbc3d5f888802be3f89bd81b65b3621a066ce8f3'),
}


def _klein_bundle(base, precision):
    tier = 'base-' if base else ''
    suffix = 'int8-convrot' if precision == 'int8' else precision
    encoder = 'bf16' if precision == 'bf16' else 'int8_convrot'
    parts = (
        f'diffusion_models/flux3-image-klein-{tier}{suffix}.safetensors',
        f'text_encoders/qwen3vl_4b_{encoder}.safetensors',
        'vae/flux2-vae.safetensors',
        'text_encoders/qwen3.5_9b_flux3_prompt_upsampler_int8_convrot.safetensors',
    )
    memory = {'int8': 'Compact · start here for 16 GB VRAM', 'nvfp4': 'NVIDIA Blackwell required',
              'bf16': 'High · GPU offloading may be needed'}
    key = f'flux3-klein-{tier}{precision}'
    CATALOG[key] = dict(
        name='FLUX 3 Image Klein ' + ('Base ' if base else '') + precision.upper(),
        family='flux3', variant='base' if base else 'distilled', speed='Quality' if base else 'Fast',
        memory=memory[precision], license='FLUX Kommunity License',
        downloadGB=round(sum(_FLUX3_FILES[p][0] for p in parts) / 1e9, 1),
        assets=tuple(Asset(FLUX3_REPO, p, p, _FLUX3_FILES[p][1], FLUX3_REVISION) for p in parts))


for _base in (False, True):
    for _precision in ('int8', 'bf16', 'nvfp4'):
        _klein_bundle(_base, _precision)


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
    """Match complete curated bundles in the same relative folder or the model root."""
    result = []
    encoder_index = component_index(model_files(files.get('text_encoders', [])))
    vae_index = component_index(model_files(files.get('vae', [])))
    for key, spec in CATALOG.items():
        family = spec['family']
        if family == 'checkpoint':
            continue  # Standard checkpoints are included by discover_models().
        paths = [a.destination.split('/', 1) for a in spec['assets']]
        folder, filename = paths[0]
        names = {filename.lower()}
        if family == 'flux2':
            names.add('flux-2-klein-4b-fp8.safetensors')
        for weights in model_files(files.get(folder, [])):
            if basename(weights).lower() not in names:
                continue
            pack, leaf = relative_parts(weights)
            label = spec['name'] + (' FP8' if family == 'flux2' and 'fp8' in leaf.lower() else '')
            label += ' · ' + pack if pack else ''
            prefix = family if family in {'flux1', 'flux2', 'flux3'} else key
            model = dict(id=prefix + '/' + weights, name=label, weights=weights,
                         family=family, architecture=family, catalogId=key,
                         maxReferences=3 if family == 'flux2' else 1 if family in {'qwen-edit', 'flux3'} else 0,
                         mask=False, negative=False, maxCount=FAMILY_LIMITS[family][0],
                         maxSize=FAMILY_LIMITS[family][1], speed=spec['speed'], memory=spec['memory'])
            if family == 'flux1':
                model['variant'] = 'schnell' if key.endswith('schnell') else 'dev'
            else:
                encoders = [paths[1][1]] + (['qwen_3_4b.safetensors'] if family == 'flux2' else [])
                encoder = component(encoder_index, pack, *encoders)
                vae = component(vae_index, pack, paths[2][1])
                if not encoder or not vae:
                    continue
                model.update(encoder=encoder, vae=vae)
                if family == 'flux3':
                    upsampler = component(encoder_index, pack, paths[3][1])
                    if not upsampler:
                        continue
                    model.update(variant=spec['variant'], upsampler=upsampler)
                if family == 'qwen-edit':
                    model['variant'] = '2509'
            result.append(model)
    return result


def discover_models(files, profiles=(), adapters=()):
    """Expose installed variants of known workflows; a filename is not architecture proof."""
    specialized = comfy_models(files)
    flux = [entry for entry in specialized if entry['family'] == 'flux2']
    specialized = [entry for entry in specialized if entry['family'] != 'flux2']
    claimed = {entry['weights'] for entry in specialized if entry['family'] == 'flux1'}
    models = list(flux)
    checkpoints = {basename(spec['assets'][0].destination).lower(): (key, spec)
                   for key, spec in CATALOG.items() if spec['family'] == 'checkpoint'}
    for weights in model_files(files.get('checkpoints', [])):
        if weights in claimed:
            continue
        entry = dict(id='checkpoint/' + weights, name=weights[:-12], weights=weights,
                     family='checkpoint', architecture='unknown', maxReferences=1,
                     mask=True, negative=True, maxCount=4, maxSize=1536)
        known = checkpoints.get(basename(weights).lower())
        if known:
            key, spec = known
            entry.update(catalogId=key, architecture='sd15' if key == 'sd15' else 'sdxl',
                         speed=spec['speed'], memory=spec['memory'])
            if key == 'sdxl-turbo':
                entry['variant'] = 'turbo'
        models.append(entry)
    models.extend(specialized)
    warnings = []
    identities = {}
    curated_identities = {}
    for key, spec in CATALOG.items():
        folder, filename = spec['assets'][0].destination.split('/', 1)
        family = spec['family']
        identity = dict(family=family, architecture=('sd15' if key == 'sd15' else 'sdxl')
                        if family == 'checkpoint' else family)
        if family == 'flux1':
            identity['variant'] = 'schnell' if key.endswith('schnell') else 'dev'
        elif key == 'sdxl-turbo':
            identity['variant'] = 'turbo'
        elif family == 'qwen-edit':
            identity['variant'] = '2509'
        curated_identities[(folder, filename.lower())] = identity
        if family == 'flux2':
            curated_identities[(folder, 'flux-2-klein-4b-fp8.safetensors')] = identity
    for row in profiles:
        family, weights = row['family'], row['weights']
        folder = 'checkpoints' if family in {'checkpoint', 'flux1'} else 'diffusion_models'
        identity = (folder, normalized(weights))
        if identity in identities:
            warnings.append('Multiple local profiles select the same model file; only the first is used.')
            continue
        identities[identity] = True
        if weights not in files.get(folder, []):
            warnings.append(f"{row['name']}: the declared model file is not available in ComfyUI.")
            continue
        if family not in {'checkpoint', 'flux1'} and (row['encoder'] not in files.get('text_encoders', []) or
                                                    row['vae'] not in files.get('vae', [])):
            warnings.append(f"{row['name']}: add its declared encoder and VAE on the PC.")
            continue
        prior = next((entry for entry in models if normalized(entry['weights']) == identity[1] and
                      ('checkpoints' if entry['family'] in {'checkpoint', 'flux1'} else 'diffusion_models') == folder), None)
        known = curated_identities.get((folder, basename(weights).lower()))
        if known and (known['family'] != family or row['architecture'] != known['architecture'] or
                'variant' in row and row['variant'] != known.get('variant')):
            warnings.append(f"{row['name']}: its profile conflicts with the installed curated model family.")
            continue
        model = dict(row, id=family + '/' + weights, maxReferences=1 if family in {'checkpoint', 'qwen-edit'} else
                     3 if family == 'flux2' else 0, mask=family == 'checkpoint', negative=family == 'checkpoint')
        if prior:
            if prior['family'] == family:
                model['id'] = prior['id']
                if prior.get('catalogId'):
                    model['catalogId'] = prior['catalogId']
                if prior.get('variant') and 'variant' not in model:
                    model['variant'] = prior['variant']
            models[models.index(prior)] = model
        else:
            models.append(model)
    # Do not offer every installed adapter to every checkpoint. Explicit local metadata
    # binds each adapter to an architecture; unknown compatibility is not an offer.
    declared = {}
    for row in adapters:
        declared.setdefault((row['kind'], row['file']), set()).add(row['architecture'])
    for model in models:
        if model['family'] != 'checkpoint':
            continue
        architecture = model['architecture']
        for field, folder, kind in (('loras', 'loras', 'lora'), ('controlNets', 'controlnet', 'controlNet')):
            explicit = model.get(field, [])
            candidates = model_files(files.get(folder, []))
            model[field] = [name for name in candidates if architecture != 'unknown' and
                            (declared.get((kind, name)) == {architecture} or
                             name in explicit and (kind, name) not in declared)]
    bound_diffusion = {model['weights'] for model in models if model['family'] not in {'checkpoint', 'flux1'}}
    unsupported = len(set(model_files(files.get('diffusion_models', []))) - bound_diffusion)
    if unsupported:
        warnings.append(f'{unsupported} image weight file(s) need complete components or a supported local model profile.')
    return models, warnings


# Approximate total download sizes in decimal GB, including required components.
DOWNLOAD_GB = {'ming-02-design': 19.3, 'flux2-klein-4b': 14, 'sdxl-turbo': 7, 'flux1-schnell': 17, 'flux1-dev': 17, 'sd15': 2.2, 'sdxl': 6.9, 'z-turbo': 16.5, 'qwen': 32, 'qwen-edit': 32}
DOWNLOAD_GB.update({key: spec['downloadGB'] for key, spec in CATALOG.items() if 'downloadGB' in spec})
