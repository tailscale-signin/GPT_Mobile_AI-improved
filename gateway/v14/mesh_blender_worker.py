"""Trusted script invoked only inside an isolated background Blender process."""
import json
import math
from pathlib import Path
import struct
import sys
from zipfile import ZipFile, ZipInfo, ZIP_DEFLATED

import bpy
from mathutils import Vector


class InvalidMesh(Exception):
    pass


class MissingGPU(Exception):
    pass


def finished(status):
    if 'FINISHED' not in status:
        raise InvalidMesh()


def select(objects):
    bpy.ops.object.select_all(action='DESELECT')
    for obj in objects:
        obj.hide_set(False)
        obj.select_set(True)
    bpy.context.view_layer.objects.active = objects[0]


def load(root):
    bpy.ops.wm.read_factory_settings(use_empty=True)
    finished(bpy.ops.import_scene.gltf(filepath=str(root / 'input.glb')))
    objects = []
    for obj in list(bpy.context.scene.objects):
        if obj.type == 'MESH' and len(obj.data.polygons):
            objects.append(obj)
        elif obj.type in ('LIGHT', 'CAMERA'):
            bpy.data.objects.remove(obj, do_unlink=True)
    if not objects:
        raise InvalidMesh()
    # Do not pass source names through to exporters that build paths or text records.
    for i, obj in enumerate(objects):
        obj.name = f'Part_{i:04}'
        obj.data.name = f'Mesh_{i:04}'
    for i, material in enumerate(bpy.data.materials):
        material.name = f'Material_{i:04}'
    for i, image in enumerate(bpy.data.images):
        if image.source == 'FILE':
            image.name = f'Texture_{i:04}'
            image.filepath_raw = '//' + image.name + ('.jpg' if image.file_format == 'JPEG' else '.png')
    select(objects)
    return objects


def configure_cycles(scene, choice):
    scene.render.engine = 'CYCLES'
    scene.cycles.device = 'CPU'
    scene.cycles.use_denoising = False
    scene.cycles.max_bounces = 4
    if choice != 'cpu':
        prefs = bpy.context.preferences.addons['cycles'].preferences
        for backend in ('OPTIX', 'CUDA', 'HIP', 'METAL', 'ONEAPI'):
            try:
                prefs.compute_device_type = backend
                prefs.refresh_devices()
                gpu = next((d for d in prefs.devices if d.type == backend), None)
                if gpu:
                    for d in prefs.devices:
                        d.use = d.id == gpu.id
                    scene.cycles.device = 'GPU'
                    return backend, gpu.name[:128]
            except (TypeError, RuntimeError):
                continue
        if choice == 'gpu':
            raise MissingGPU()
    return 'CPU', 'CPU'


def render(objects, dest, options):
    scene = bpy.context.scene
    engine, device_name = configure_cycles(scene, options['device'])
    scene.cycles.samples = options['samples']
    scene.render.resolution_x = scene.render.resolution_y = options['size']
    scene.render.resolution_percentage = 100
    scene.render.image_settings.file_format = 'PNG'
    scene.render.image_settings.color_mode = 'RGBA'
    scene.render.image_settings.color_depth = '8'
    scene.render.film_transparent = True
    scene.render.use_stamp = False
    scene.world = bpy.data.worlds.new('Studio')
    scene.world.color = (0.25, 0.25, 0.25)
    corners = [ob.matrix_world @ Vector(v) for ob in objects for v in ob.bound_box]
    lower, upper = (Vector(fn(axis) for axis in zip(*corners)) for fn in (min, max))
    center, radius = (upper + lower) / 2, (upper - lower).length / 2
    if not math.isfinite(radius) or radius <= 1e-6:
        raise InvalidMesh()
    for direction, power, colour in [
        ((-2, -3, 4), 330, (1.0, .91, .80)), ((3, -1, 2), 135, (.70, .84, 1.0)),
        ((1, 3, 3), 400, (.78, .91, 1.0))
    ]:
        bpy.ops.object.light_add(type='AREA', location=center + Vector(direction) * radius)
        light = bpy.context.object
        light.data.energy = power * radius ** 2
        light.data.size = radius * 3
        light.data.color = colour
        light.rotation_euler = (center - light.location).to_track_quat('-Z', 'Y').to_euler()
    bpy.ops.object.camera_add()
    camera = scene.camera = bpy.context.object
    camera.data.type = 'ORTHO'
    camera.data.clip_start = max(radius * .001, .00001)
    camera.data.clip_end = max(10 * radius, 1)
    frames = options.get('frames', 1)
    # Fit to the widest projected bounds over the whole orbit. A fixed scale prevents
    # zoom pulsing between frames and leaves less unused space around long props.
    views = []
    extent = 0.0
    for i in range(frames):
        angle = math.tau * i / frames + .45
        offset = radius * Vector((4 * math.sin(angle), -4 * math.cos(angle), 1.65))
        rotation = (-offset).to_track_quat('-Z', 'Y')
        views.append((center + offset, rotation.to_euler()))
        inverse = rotation.inverted()
        for corner in corners:
            point = inverse @ (corner - center)
            extent = max(extent, abs(point.x), abs(point.y))
    if not math.isfinite(extent) or extent <= 1e-6:
        raise InvalidMesh()
    camera.data.ortho_scale = extent * 2.18

    def draw():
        for i, (position, rotation) in enumerate(views):
            camera.location = position
            camera.rotation_euler = rotation
            path = dest if frames == 1 else dest.with_name(f'frame-{i:03}.png')
            scene.render.filepath = str(path)
            try:
                finished(bpy.ops.render.render(write_still=True))
            except (RuntimeError, InvalidMesh):
                if scene.cycles.device == 'GPU':
                    raise MissingGPU() from None
                raise
            if frames > 1:
                with ZipFile(dest, 'w' if i == 0 else 'a') as archive:
                    archive.write(path, path.name)
                path.unlink()
                if dest.stat().st_size > 96 * 1024 * 1024:
                    raise InvalidMesh()
                # One byte in this job's private directory, only after closing the ZIP.
                # A missed update must never invalidate a successfully packed frame.
                try:
                    dest.with_name('frames.done').write_bytes(bytes([i + 1]))
                except OSError:
                    pass

    receipt = render_device(scene, options['device'], engine, device_name, draw)
    return dict(receipt, renderer='Cycles', size=options['size'], samples=options['samples'], frames=frames)


def render_device(scene, choice, engine, device_name, draw):
    fallback = None
    if choice == 'auto' and engine == 'CPU':
        fallback = 'No supported Cycles GPU found'
    try:
        draw()
    except MissingGPU:
        if choice != 'auto':
            raise
        # Enumeration can succeed before kernel loading or VRAM allocation fails.
        # Restart the entire orbit so no archive mixes two backends or stale frames.
        fallback = engine + ' render failed. Retried locally on CPU'
        scene.cycles.device = 'CPU'
        engine, device_name = 'CPU', 'CPU'
        draw()
    return dict(device=engine, requestedDevice=choice, deviceName=device_name, fallbackReason=fallback)


def joined(objects):
    # Freeze the current evaluated pose. Every derivative comes from a fresh GLB import.
    select(objects)
    finished(bpy.ops.object.convert(target='MESH', keep_original=False))
    if len(objects) > 1:
        finished(bpy.ops.object.join())
    obj = bpy.context.object
    world = obj.matrix_world.copy()
    obj.parent = None
    obj.matrix_world = world
    obj.animation_data_clear()
    finished(bpy.ops.object.transform_apply(location=True, rotation=True, scale=True))
    return obj


def triangles(obj):
    return sum(len(p.vertices) - 2 for p in obj.data.polygons)


def geometry(objects, dest, operation, options):
    obj = joined(objects)
    original = triangles(obj)
    target = options['targetTriangles']
    method = 'Decimate' if target < original else 'Already within target'
    if operation == 'remesh':
        finished(bpy.ops.object.quadriflow_remesh(use_mesh_symmetry=False, use_preserve_sharp=True,
                                                  target_faces=max(50, target // 2), seed=0))
        # QuadriFlow returns FINISHED even when it rejects a non-manifold input.
        # A GLB contains triangle primitives, so a quad-free result is a no-op.
        method = 'QuadriFlow'
        if not any(len(face.vertices) == 4 for face in obj.data.polygons):
            extent = max(obj.dimensions)
            if not math.isfinite(extent) or extent < 1e-6:
                raise InvalidMesh()
            # Limit resolution on the longest axis regardless of physical scale.
            obj.data.remesh_voxel_size = extent / min(192, max(48, math.sqrt(target * 2)))
            finished(bpy.ops.object.voxel_remesh())
            if not any(len(face.vertices) == 4 for face in obj.data.polygons):
                raise InvalidMesh()
            method = 'Voxel'
        obj.data.materials.clear()
    before = triangles(obj)
    if method in ('Voxel', 'Decimate') and before > target:
        decimate = obj.modifiers.new('Level of detail', 'DECIMATE')
        decimate.ratio = target / before
        decimate.use_collapse_triangulate = True
        finished(bpy.ops.object.modifier_apply(modifier=decimate.name))
        if triangles(obj) >= before:
            raise InvalidMesh()
        if method == 'Voxel':
            method = 'Voxel + Decimate'
    if not triangles(obj):
        raise InvalidMesh()
    save_glb(dest)
    return dict(method=method,
                targetTriangles=target, staticMesh=True, geometryOnly=operation == 'remesh')


def save_glb(dest):
    finished(bpy.ops.export_scene.gltf(filepath=str(dest), export_format='GLB', use_selection=True,
                                       export_animations=False, export_cameras=False, export_lights=False))


def bake(objects, dest, options):
    """Bake an unlit base-colour atlas, including source texture nodes, to new non-overlapping UVs."""
    scene = bpy.context.scene
    configure_cycles(scene, 'cpu')
    scene.cycles.samples = 1
    obj = joined(objects)
    if not obj.data.materials:
        obj.data.materials.append(bpy.data.materials.new('Neutral'))
    mesh = obj.data
    # Blender may reallocate its UV collection on insert, mode changes and removal.
    # Keep names across those transitions rather than stale RNA layer handles.
    source_uv = mesh.uv_layers.active.name if mesh.uv_layers.active else None
    uv = mesh.uv_layers.new(name='AtlasUV')
    if not uv:
        raise InvalidMesh()
    atlas_uv = uv.name
    mesh.uv_layers.active = uv
    finished(bpy.ops.object.mode_set(mode='EDIT'))
    bpy.ops.mesh.select_all(action='SELECT')
    finished(bpy.ops.uv.smart_project(island_margin=0.005))
    finished(bpy.ops.object.mode_set(mode='OBJECT'))
    size = options['size']
    atlas = bpy.data.images.new('BaseColor', width=size, height=size, alpha=False)
    for material in set(mesh.materials):
        if not material:
            raise InvalidMesh()
        material.use_nodes = True
        tree = material.node_tree
        surface = next((node for node in tree.nodes if node.type == 'OUTPUT_MATERIAL' and node.is_active_output), None)
        shader = next((node for node in tree.nodes if node.type == 'BSDF_PRINCIPLED'), None)
        if not surface or not shader:
            raise InvalidMesh()
        if source_uv:
            uv_node = tree.nodes.new('ShaderNodeUVMap')
            uv_node.uv_map = source_uv
            for node in list(tree.nodes):
                if node.type == 'TEX_IMAGE' and not node.inputs['Vector'].is_linked:
                    tree.links.new(uv_node.outputs[0], node.inputs['Vector'])
        emit = tree.nodes.new('ShaderNodeEmission')
        color = shader.inputs['Base Color']
        if color.is_linked:
            tree.links.new(color.links[0].from_socket, emit.inputs['Color'])
        else:
            emit.inputs['Color'].default_value = color.default_value
        tree.links.new(emit.outputs[0], surface.inputs['Surface'])
        target = tree.nodes.new('ShaderNodeTexImage')
        target.image = atlas
        tree.nodes.active = target
    mesh.uv_layers[atlas_uv].active_render = True
    finished(bpy.ops.object.bake(type='EMIT', uv_layer=atlas_uv, margin=max(1, size // 512)))
    atlas.pack()
    for old in list(mesh.uv_layers.keys()):
        if old != atlas_uv:
            mesh.uv_layers.remove(mesh.uv_layers[old])
    mesh.materials.clear()
    material = bpy.data.materials.new('Baked albedo')
    material.use_nodes = True
    tree = material.node_tree
    texture = tree.nodes.new('ShaderNodeTexImage')
    texture.image = atlas
    tree.links.new(texture.outputs['Color'], tree.nodes.get('Principled BSDF').inputs['Base Color'])
    mesh.materials.append(material)
    save_glb(dest)
    return dict(method='Cycles', device='CPU', size=size, texture='baseColor', staticMesh=True)


def wavefront(objects, dest):
    out = dest.parent / 'obj'
    out.mkdir()
    for i, image in enumerate(bpy.data.images):
        if image.source == 'FILE':
            path = out / f'texture_{i:04}.png'
            image.filepath_raw = str(path)
            image.file_format = 'PNG'
            image.save()
    select(objects)
    finished(bpy.ops.wm.obj_export(filepath=str(out / 'model.obj'), path_mode='STRIP',
                                   export_selected_objects=True, export_pbr_extensions=True))
    with ZipFile(dest, 'w', compression=ZIP_DEFLATED) as archive:
        for path in sorted(out.iterdir()):
            if path.is_file() and path.suffix in ('.mtl', '.obj', '.png'):
                archive.write(path, path.name)


def print_package(objects, dest):
    """3MF Core, one combined build item in millimetres. Does not certify printability."""
    mesh = joined(objects).data
    mesh.calc_loop_triangles()
    content_types = ('<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">'
                     '<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>'
                     '<Default Extension="model" ContentType="application/vnd.ms-package.3dmanufacturing-3dmodel+xml"/>'
                     '</Types>')
    rels = ('<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">'
            '<Relationship Id="rel0" Type="http://schemas.microsoft.com/3dmanufacturing/2013/01/3dmodel" '
            'Target="/3D/3dmodel.model"/></Relationships>')
    with ZipFile(dest, 'w', compression=ZIP_DEFLATED) as archive:
        archive.writestr('[Content_Types].xml', content_types)
        archive.writestr('_rels/.rels', rels)
        with archive.open('3D/3dmodel.model', 'w') as stream:
            stream.write(b'<model unit="millimeter" xml:lang="en-US" xmlns="http://schemas.microsoft.com/3dmanufacturing/core/2015/02">'
                         b'<resources><object id="1" type="model"><mesh><vertices>')
            for vertex in mesh.vertices:
                stream.write(b'<vertex x="%.9g" y="%.9g" z="%.9g"/>' % tuple(vertex.co * 1000))
            stream.write(b'</vertices><triangles>')
            for tri in mesh.loop_triangles:
                stream.write(b'<triangle v1="%d" v2="%d" v3="%d"/>' % tuple(tri.vertices))
            stream.write(b'</triangles></mesh></object></resources><build><item objectid="1"/></build></model>')


def usd(objects, dest):
    if bpy.app.build_options.usd:
        finished(bpy.ops.wm.usd_export(filepath=str(dest), selected_objects_only=True, export_textures=True))
        return dict(method='Blender USD')
    # Portable static fallback when Blender is built without the optional USD module.
    mesh = joined(objects).data
    mesh.calc_loop_triangles()
    entry = ZipInfo('model.usda')
    padding = 64 - (30 + len(entry.filename)) % 64
    entry.extra = struct.pack('<HH', 0x1986, padding - 4) + bytes(padding - 4)
    with ZipFile(dest, 'w') as archive, archive.open(entry, 'w') as out:
        out.write(b'#usda 1.0\n(\n defaultPrim = "Model"\n metersPerUnit = 1\n upAxis = "Z"\n)\n'
                  b'def Mesh "Model" {\n uniform token subdivisionScheme = "none"\n point3f[] points = [')
        for v in mesh.vertices:
            out.write(b'(%.9g, %.9g, %.9g),' % tuple(v.co))
        out.write(b']\n int[] faceVertexCounts = [' + b'3,' * len(mesh.loop_triangles) + b']\n int[] faceVertexIndices = [')
        for tri in mesh.loop_triangles:
            out.write(b'%d,%d,%d,' % tuple(tri.vertices))
        out.write(b']\n}\n')
    return dict(method='USD ASCII', geometryOnly=True, staticMesh=True)


def execute(root, job):
    if bpy.app.version < (4, 2, 0):
        return dict(error='version')
    operation, options = job['operation'], job['options']
    dest = root / job['output']
    objects = load(root)
    meta = {}
    if operation in ('render', 'turntable'):
        meta = render(objects, dest, options)
    elif operation in ('lod', 'remesh'):
        meta = geometry(objects, dest, operation, options)
    elif operation == 'bake':
        meta = bake(objects, dest, options)
    elif operation == 'obj':
        wavefront(objects, dest)
    elif operation == 'blend':
        bpy.ops.file.pack_all()
        finished(bpy.ops.wm.save_as_mainfile(filepath=str(dest), compress=False, check_existing=False))
    elif operation == 'fbx':
        finished(bpy.ops.export_scene.fbx(filepath=str(dest), path_mode='COPY', embed_textures=True,
                                          add_leaf_bones=False))
    elif operation in ('stl', '3mf'):
        if operation == 'stl':
            finished(bpy.ops.wm.stl_export(filepath=str(dest), global_scale=1000))
        else:
            print_package(objects, dest)
        meta = dict(units='mm', geometryOnly=True, printabilityChecked=False)
    elif operation == 'usdz':
        meta = usd(objects, dest)
    else:
        raise InvalidMesh()
    return dict(meta, operation=operation, blender=bpy.app.version_string)


if __name__ == '__main__':
    directory = Path(sys.argv[sys.argv.index('--') + 1])
    try:
        receipt = execute(directory, json.loads((directory / 'job.json').read_text(encoding='utf-8')))
    except MissingGPU:
        receipt = dict(error='gpu')
    except InvalidMesh:
        receipt = dict(error='geometry')
    (directory / 'receipt.json').write_text(json.dumps(receipt), encoding='utf-8')
