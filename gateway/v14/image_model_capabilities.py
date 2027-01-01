"""Check Gateway-owned workflows against ComfyUI's local /object_info observation."""
import math

from v14.image_model_profiles import generation_defaults, maximum_steps


def input_choices(definition):
    if not isinstance(definition, (list, tuple)) or not definition:
        return None
    kind = definition[0]
    if isinstance(kind, list):
        return kind
    if kind == 'COMBO' and len(definition) > 1 and isinstance(definition[1], dict):
        options = definition[1].get('options')
        return options if isinstance(options, list) else None
    return None


def workflow_issues(graph, schema):
    """Known incompatibilities are blocking; unavailable or unfamiliar metadata stays unknown."""
    if not isinstance(schema, dict) or not schema:
        return [], [], True
    missing, invalid, unknown = set(), set(), False
    for node in graph.values():
        name, inputs = node['class_type'], node['inputs']
        if name not in schema:
            missing.add(name)
            continue
        definition = schema[name]
        if not isinstance(definition, dict) or not isinstance(definition.get('input'), dict):
            unknown = True
            continue
        if definition.get('api_node') is True:
            invalid.add(name + '.local_execution')
            continue
        required = definition['input'].get('required', {})
        optional = definition['input'].get('optional', {})
        if not isinstance(required, dict) or not isinstance(optional, dict):
            unknown = True
            continue
        invalid.update(name + '.' + field for field in required if field not in inputs)
        for field, value in inputs.items():
            declaration = required.get(field, optional.get(field))
            if declaration is None:
                # Unknown optional inputs may be ignored by older ComfyUI versions.
                # Do not claim compatibility without knowing the node's input contract.
                unknown = True
                continue
            if isinstance(value, list):
                continue  # Gateway-created node link, not a scalar widget choice.
            choices = input_choices(declaration)
            if choices is not None and not (name == 'LoadImage' and field == 'image') and value not in choices:
                invalid.add(name + '.' + field)
            if isinstance(declaration, (list, tuple)) and declaration:
                kind = declaration[0]
                valid = {'INT': type(value) is int,
                         'FLOAT': type(value) in (int, float) and math.isfinite(value),
                         'BOOLEAN': type(value) is bool, 'STRING': isinstance(value, str)}
                if isinstance(kind, str) and kind in valid and not valid[kind]:
                    invalid.add(name + '.' + field)
            if (isinstance(declaration, (list, tuple)) and len(declaration) > 1 and
                    isinstance(declaration[1], dict) and type(value) in (int, float)):
                settings = declaration[1]
                for key, outside in (('min', lambda limit: value < limit), ('max', lambda limit: value > limit)):
                    if type(settings.get(key)) in (int, float) and outside(settings[key]):
                        invalid.add(name + '.' + field)
    return sorted(missing), sorted(invalid), unknown


def _tile_setting(declaration, value):
    if len(declaration) != 2 or not isinstance(declaration[1], dict):
        return False
    low, high, step = (declaration[1].get(k) for k in ('min', 'max', 'step'))
    return (all(type(n) is int for n in (low, high, step)) and low <= value <= high
            and step > 0 and (value - low) % step == 0)


def tiled_vae(graph, schema, only=None):
    """Keep all IDs and links. Substitute only verified local core VAE nodes."""
    if not isinstance(schema, dict):
        return graph
    result = dict(graph)
    for key, node in graph.items():
        name = node['class_type']
        if name not in ('VAEEncode', 'VAEDecode') or (only is not None and key != only):
            continue
        tiled = name + 'Tiled'
        info = schema.get(tiled)
        encode = name == 'VAEEncode'
        if (not isinstance(info, dict) or info.get('python_module') != 'nodes'
                or info.get('api_node', False) is not False or info.get('output_node', False) is not False
                or info.get('is_input_list', False) is not False or info.get('output_is_list') != [False]
                or info.get('output') != ['LATENT' if encode else 'IMAGE']):
            continue
        inputs = info.get('input')
        required = inputs.get('required') if isinstance(inputs, dict) else None
        if not isinstance(required, dict):
            continue
        widgets = dict(tile_size=256, overlap=64, temporal_size=64, temporal_overlap=8)
        kinds = dict(vae='VAE', pixels='IMAGE') if encode else dict(vae='VAE', samples='LATENT')
        kinds.update({field: 'INT' for field in widgets})
        if any(not isinstance(required.get(field), list) or not required[field]
               or required[field][0] != kind for field, kind in kinds.items()):
            continue
        if not all(_tile_setting(required[field], value) for field, value in widgets.items()):
            continue
        candidate = dict(class_type=tiled, inputs=dict(node['inputs'], **widgets))
        if not any(workflow_issues({key: candidate}, schema)):
            result[key] = candidate
    return result


def probe_job(model):
    family = model['family']
    return dict(prompt='Compatibility check', negative='', seed=1, count=1, **generation_defaults(model),
                strength=.65, references=['reference'] if family in {'qwen-edit', 'realesrgan'} else [])


def annotate_model(model, schema, make_workflow):
    """Capability observations do not certify model bytes, VRAM suitability or rendered output."""
    result = dict(model, maxSteps=maximum_steps(model), generationVerified=False)
    job = probe_job(result)
    graph, _ = make_workflow(result, job, ['reference.png'] if job['references'] else [])
    missing, invalid, unknown = workflow_issues(graph, schema)
    result['missingNodes'] = missing
    if missing or invalid:
        result.update(compatibility='unsupported', compatibilityMessage=
                      'Update the local image renderer: this model needs workflow features it does not provide.')
        result['unsupportedInputs'] = invalid
        return result
    # Optional editing and adapter controls must not disable an otherwise usable generator.
    if result.get('maxReferences', 0) and result['family'] not in {'qwen-edit', 'realesrgan'}:
        edit = dict(job, references=['reference'])
        edit_graph, _ = make_workflow(result, edit, ['reference.png'])
        if any(workflow_issues(edit_graph, schema)[:2]):
            result.update(maxReferences=0, mask=False, controlNets=[])
    if result.get('mask'):
        edit = dict(job, references=['reference'], mask='mask')
        edit_graph, _ = make_workflow(result, edit, ['reference.png', 'mask.png'])
        if any(workflow_issues(edit_graph, schema)[:2]):
            result['mask'] = False
    for field in ('loras', 'controlNets'):
        compatible = []
        for adapter in result.get(field, []):
            edit = dict(job)
            if field == 'loras':
                edit['lora'] = adapter
                uploads = []
            else:
                edit.update(controlNet=adapter, references=['reference'])
                uploads = ['reference.png']
            adapter_graph, _ = make_workflow(result, edit, uploads)
            if not any(workflow_issues(adapter_graph, schema)[:2]):
                compatible.append(adapter)
        if field in result:
            result[field] = compatible
    unknown = unknown or result.get('architecture') == 'unknown'
    result.update(compatibility='unverified' if unknown else 'compatible', compatibilityMessage=
                  'Workflow compatibility is unverified. Check the model and renderer on the PC.' if unknown else
                  'Renderer workflow supported; generation and GPU memory use are not yet verified.')
    return result
