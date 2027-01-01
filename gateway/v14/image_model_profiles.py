"""Data-only local bindings for variants of the Gateway's existing image workflows."""
import json
import re


FAMILY_LIMITS = {
    'checkpoint': (4, 1536), 'flux1': (4, 1536), 'flux2': (4, 1536), 'flux3': (1, 1536),
    'zimage': (1, 1536), 'qwen': (1, 1536), 'qwen-edit': (1, 1536), 'ming': (1, 2048),
}
PROFILE_KEYS = {'name', 'family', 'architecture', 'weights', 'encoder', 'vae', 'variant',
                'maxCount', 'maxSize', 'defaultSteps', 'defaultGuidance', 'loras', 'controlNets'}
ARCHITECTURES = {'sd15', 'sdxl', 'flux1', 'flux2', 'zimage', 'qwen', 'qwen-edit', 'ming'}


def relative_model_path(value, extensions=('.safetensors',)):
    """Validate either backend path separator without rewriting the loader's exact ID."""
    if not isinstance(value, str) or not 1 <= len(value) <= 220:
        return False
    path = value.replace('\\', '/')
    return (path.lower().endswith(extensions) and
            re.fullmatch(r'[\w .()+/\[\]-]+', path) is not None and
            all(part and part == part.strip() and not part.endswith('.') for part in path.split('/')))


def normalized(value):
    return value.replace('\\', '/')


def basename(value):
    return normalized(value).rsplit('/', 1)[-1]


def model_files(values):
    if not isinstance(values, list):
        return []
    return list(dict.fromkeys(value for value in values if relative_model_path(value)))


def workflow_variant(model):
    if 'variant' in model:
        return model['variant']
    filename = basename(model.get('weights', '')).lower()
    if model['family'] == 'checkpoint' and filename == 'sd_xl_turbo_1.0_fp16.safetensors':
        return 'turbo'
    if model['family'] == 'qwen-edit' and filename == 'qwen_image_edit_2509_fp8_e4m3fn.safetensors':
        return '2509'
    return None


def maximum_steps(model):
    # ComfyUI's SDTurboScheduler defines exactly ten distilled timestep entries.
    supported = 10 if model['family'] == 'checkpoint' and workflow_variant(model) == 'turbo' else 50
    return min(supported, model.get('maxSteps', supported))


def generation_defaults(model):
    family = model['family']
    filename = basename(model.get('weights', '')).lower()
    variant = workflow_variant(model)
    if family == 'flux3':
        size = min(1024, model.get('maxSize', 1536))
        base = variant == 'base'
        return dict(width=size, height=size, steps=50 if base else 16, guidance=3.5 if base else 1.0)
    turbo = family == 'checkpoint' and variant == 'turbo'
    schnell = family == 'flux1' and (model['variant'] == 'schnell' if 'variant' in model else 'schnell' in filename)
    steps = 12 if family == 'ming' else 4 if turbo or schnell or family in {'flux2', 'zimage'} else 20
    guidance = (1.0 if turbo or family in {'flux2', 'zimage', 'ming'} else
                4.0 if family == 'qwen-edit' and variant == '2509' else
                2.5 if family in {'qwen', 'qwen-edit'} else 3.5 if family == 'flux1' else 7.0)
    size = min(512 if turbo else 1024, model.get('maxSize', 1536))
    return dict(width=size, height=size, steps=model.get('defaultSteps', steps),
                guidance=1.0 if family == 'ming' else model.get('defaultGuidance', guidance))


def component(files, names, weights):
    """Prefer an explicit pack's component, then shared root, then an unambiguous match."""
    pack = normalized(weights).rpartition('/')[0]
    candidates = [name for name in files if basename(name).lower() in {x.lower() for x in names}]
    for directory in dict.fromkeys((pack, '')):
        for wanted in names:
            matches = [name for name in candidates if normalized(name).rpartition('/')[0] == directory
                       and basename(name).lower() == wanted.lower()]
            if matches:
                return matches[0] if len(matches) == 1 else None
    return candidates[0] if len(candidates) == 1 else None


def _profile(row):
    if not isinstance(row, dict) or row.keys() - PROFILE_KEYS:
        raise ValueError('Unknown model profile fields.')
    family = row.get('family')
    # FLUX 3 needs the curated fourth component and an exact sampling variant.
    if family == 'flux3' or family not in FAMILY_LIMITS or not relative_model_path(row.get('weights')):
        raise ValueError('Choose a supported family and relative model file.')
    result = dict(row)
    name = row.get('name', basename(row['weights'])[:-12])
    if not isinstance(name, str) or not 1 <= len(name.strip()) <= 120 or any(ord(c) < 32 for c in name):
        raise ValueError('Invalid model profile name.')
    result['name'] = name.strip()
    architecture = row.get('architecture', family)
    if (architecture not in ARCHITECTURES or
            (family == 'checkpoint' and architecture not in {'sd15', 'sdxl'}) or
            (family != 'checkpoint' and architecture != family)):
        raise ValueError('Declare the checkpoint architecture or use the matching model family.')
    result['architecture'] = architecture
    split = family not in {'checkpoint', 'flux1'}
    for key in ('encoder', 'vae'):
        if split != (key in row) or split and not relative_model_path(row[key]):
            raise ValueError('Declare the exact encoder and VAE for a split model.')
    variants = {'flux1': {'schnell', 'dev'}, 'checkpoint': {'turbo'}, 'qwen-edit': {'original', '2509'}}
    if 'variant' in row and row['variant'] not in variants.get(family, set()):
        raise ValueError('Unsupported workflow variant.')
    if row.get('variant') == 'turbo' and architecture != 'sdxl':
        raise ValueError('Turbo requires an SDXL checkpoint.')
    maximum_count, maximum_size = FAMILY_LIMITS[family]
    for key, default, high in (('maxCount', 1, maximum_count), ('maxSize', maximum_size, maximum_size)):
        value = row.get(key, default)
        if type(value) is not int or not (1 if key == 'maxCount' else 256) <= value <= high:
            raise ValueError('Invalid model profile limit.')
        if key == 'maxSize' and value % (8 if family in {'checkpoint', 'ming'} else 16):
            raise ValueError('Model dimensions must match its latent grid.')
        result[key] = value
    if 'defaultSteps' in row and (type(row['defaultSteps']) is not int or not 1 <= row['defaultSteps'] <= maximum_steps(row)):
        raise ValueError('Invalid default sampling steps.')
    if 'defaultGuidance' in row and (type(row['defaultGuidance']) not in (int, float) or
                                   not 1 <= row['defaultGuidance'] <= 15):
        raise ValueError('Invalid default guidance.')
    for key in ('loras', 'controlNets'):
        if key in row:
            entries = row[key]
            if (family != 'checkpoint' or not isinstance(entries, list) or len(entries) > 128 or
                    any(not relative_model_path(item) for item in entries)):
                raise ValueError('Declare compatible checkpoint adapter files only.')
            result[key] = list(dict.fromkeys(entries))
    return result


def read_profiles(path):
    """Never execute manifests, download files, or let malformed entries hide valid models."""
    if path is None or not path.exists():
        return [], [], []
    try:
        if path.is_symlink() or not path.is_file() or path.stat().st_size > 131072:
            raise ValueError('Invalid model profile file.')
        document = json.loads(path.read_text(encoding='utf-8'))
        if (not isinstance(document, dict) or document.keys() - {'schemaVersion', 'models', 'adapters'} or
                type(document.get('schemaVersion')) is not int or document['schemaVersion'] != 1):
            raise ValueError('Unsupported model profile format.')
        models, adapters = document.get('models', []), document.get('adapters', [])
        if not isinstance(models, list) or len(models) > 200 or not isinstance(adapters, list) or len(adapters) > 256:
            raise ValueError('Too many local model profiles.')
    except (OSError, ValueError, TypeError, RecursionError):
        return [], [], ['Check model-profiles.json on the PC; its format could not be read.']
    accepted, declared, warnings = [], [], []
    for index, row in enumerate(models):
        try:
            accepted.append(_profile(row))
        except (ValueError, TypeError):
            warnings.append(f'Model profile {index + 1} is invalid and was skipped.')
    for index, row in enumerate(adapters):
        if (not isinstance(row, dict) or set(row) != {'kind', 'file', 'architecture'} or
                row['kind'] not in ('lora', 'controlNet') or not relative_model_path(row['file']) or
                not isinstance(row['architecture'], str) or row['architecture'] not in ARCHITECTURES):
            warnings.append(f'Adapter profile {index + 1} is invalid and was skipped.')
        else:
            declared.append(row.copy())
    return accepted, declared, warnings
