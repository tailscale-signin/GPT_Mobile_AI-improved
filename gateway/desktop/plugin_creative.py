"""Pure calculations for game art, media production, colour and local AI."""
import colorsys
from decimal import Decimal
import math
import re


def numbers(text, count, *, integer=False, positive=True):
    parts = text.split()
    if len(parts) != count or any(len(p) > 30 for p in parts):
        raise ValueError
    values = [(int(p) if integer else float(p)) for p in parts]
    if any(not math.isfinite(v) or (v != 0 and not 1e-100 <= abs(v) <= 10**12) or (positive and v <= 0) for v in values):
        raise ValueError
    return values


def mip_chain(text):
    width, height, channels = numbers(text, 3, integer=True)
    total, rows = 0, []
    while True:
        size = width * height * channels
        total += size
        rows.append(f'{width} × {height}   {size / 1048576:.3f} MiB')
        if width == height == 1:
            break
        width, height = max(width // 2, 1), max(height // 2, 1)
    return f'Total: {total / 1048576:.3f} MiB ({total:,} bytes)\n' + '\n'.join(rows)


def texel(text):
    resolution, fraction, metres = numbers(text, 3)
    if fraction > 1:
        raise ValueError
    return f'{resolution * fraction / metres:.2f} px/m'


def uv_padding(text):
    pixels, levels = numbers(text, 2, integer=True)
    if levels > 32:
        raise ValueError
    return '\n'.join(f'Level {i}: {pixels / (2 ** i):.3f} px' for i in range(levels))


def lod(text):
    count, percent, levels = numbers(text, 3, integer=True)
    if percent > 100 or levels > 16:
        raise ValueError
    return '\n'.join(f'LOD {i}: {max(1, round(count * (percent / 100) ** i)):,} triangles' for i in range(levels))


def sprites(text):
    x, y, width, height = numbers(text, 4, integer=True)
    return (f'{x // width * (y // height):,} frames ({x // width} columns, {y // height} rows)\n'
            f'Unused edges: {x % width} × {y % height} px')


def _measurement(text):
    # Preserve decimal units when scaling a per-frame time or grid spacing.
    if len(text) > 30:
        raise ValueError
    value = Decimal(text)
    if not value.is_finite() or not Decimal('1e-100') <= value <= 10**12:
        raise ValueError
    return value


def terrain(text):
    columns, rows, edge = text.split()
    x, y = numbers(f'{columns} {rows}', 2, integer=True)
    size = _measurement(edge)
    return (f'{(x * size).normalize():f} × {(y * size).normalize():f} m\n'
            f'{(x + 1) * (y + 1):,} vertices\n{2 * x * y:,} triangles')


def unit_vector(text):
    vector = numbers(text, 3, positive=False)
    length = math.hypot(*vector)
    if not length:
        raise ValueError
    return f'Length: {length:.6g}\nUnit vector: ' + ', '.join(f'{v / length:.6g}' for v in vector)


def fov(text):
    angle, width, height = numbers(text, 3)
    if angle >= 180:
        raise ValueError
    return f'Vertical FOV: {math.degrees(2 * math.atan(math.tan(math.radians(angle / 2)) * height / width)):.2f}°'


def render_time(text):
    count, seconds, workers = text.split()
    frames, machines = numbers(f'{count} {workers}', 2, integer=True)
    total = ((frames + machines - 1) // machines) * _measurement(seconds)
    hours, remainder = divmod(total, 3600)
    minutes, seconds_left = divmod(remainder, 60)
    return f'{hours} h {minutes} min {seconds_left.normalize():f} s'


def texture_blocks(text):
    width, height, size = numbers(text, 3, integer=True)
    if size not in (8, 16):
        raise ValueError
    # Each mip needs at least one whole 4×4 block, even below four pixels.
    total, levels = 0, 0
    while True:
        total += ((width + 3) // 4) * ((height + 3) // 4) * size
        levels += 1
        if width == height == 1:
            break
        width, height = max(1, width // 2), max(1, height // 2)
    return f'{levels} mip levels\nBlock data: {total:,} bytes ({total / 2**20:.3f} MiB)'


def frame_storage(text):
    width, height, channels, bits, frames = numbers(text, 5, integer=True)
    if bits not in (8, 16, 32):
        raise ValueError
    frame = width * height * channels * bits // 8
    total = frame * frames
    return f'Per frame: {frame:,} bytes\nRaw sequence: {total:,} bytes ({total / 2**30:.3f} GiB)'


def render_tiles(text):
    width, height, tile, border = numbers(text, 4, integer=True, positive=False)
    if min(width, height, tile) <= 0 or not 0 <= border < tile:
        raise ValueError
    columns, rows = (width + tile - 1) // tile, (height + tile - 1) // tile
    pixels = (width + 2 * border * columns) * (height + 2 * border * rows)
    return (f'{columns * rows:,} tiles ({columns:,} columns, {rows:,} rows)\n'
            f'Largest padded tile: {min(width, tile) + 2 * border} × {min(height, tile) + 2 * border} px\n'
            f'Extra pixels: {pixels - width * height:,} ({(pixels - width * height) / (width * height):.2%})')


def frame_gaps(text):
    header, *entries = text.splitlines()
    first, last = numbers(header, 2, integer=True, positive=False)
    if not 0 <= first <= last:
        raise ValueError
    values = ' '.join(entries)
    frames = numbers(values, len(values.split()), integer=True, positive=False)
    seen = sorted(set(frames))
    if seen and (seen[0] < first or seen[-1] > last):
        raise ValueError
    # Bound work by the supplied frames, even for a very large sequence.
    missing, cursor = [], first
    for current in [*seen, last + 1]:
        if cursor < current:
            missing.append(str(cursor) if current == cursor + 1 else f'{cursor}–{current - 1}')
        cursor = current + 1
    return (f'Complete: {len(seen):,} of {last - first + 1:,}\nDuplicates: {len(frames) - len(seen):,}\n'
            f'Missing: {", ".join(missing) or "none"}')


def frame_batches(text):
    first, last, workers = numbers(text, 3, integer=True, positive=False)
    if not 0 <= first <= last or not 1 <= workers <= 256:
        raise ValueError
    frames = last - first + 1
    workers = min(workers, frames)
    base, extra = divmod(frames, workers)
    rows = ['worker,first_frame,last_frame,frames']
    for index in range(workers):
        count = base + (index < extra)
        rows.append(f'{index + 1},{first},{first + count - 1},{count}')
        first += count
    return '\n'.join(rows)


def lens_fov(text):
    focal, width, height = numbers(text, 3)
    def angle(size):
        return math.degrees(2 * math.atan2(size, 2 * focal))
    return (f'Horizontal: {angle(width):.2f}°\nVertical: {angle(height):.2f}°\n'
            f'Diagonal: {angle(math.hypot(width, height)):.2f}°')


def shutter_angle(text):
    fps, angle = numbers(text, 2)
    if angle > 360:
        raise ValueError
    rate = fps * 360 / angle
    return f'Exposure: {1000 / rate:.5g} ms\nShutter speed: 1/{rate:.6g} s'


def stereo_budget(text):
    width, height, fps, scale = numbers(text, 4, integer=True)
    x, y = (width * scale + 99) // 100, (height * scale + 99) // 100
    return (f'Per eye: {x:,} × {y:,} px\nBoth eyes: {2 * x * y:,} pixels/frame\n'
            f'Target: {2 * x * y * fps:,} pixels/s')


def aspect(text):
    x, y = numbers(text, 2, integer=True)
    divisor = math.gcd(x, y)
    return f'{x // divisor}:{y // divisor}\n{x * y / 1e6:.3f} megapixels'


def fit(text):
    x, y, width, height = numbers(text, 4, integer=True)
    scale = min(width / x, height / y)
    w, h = max(1, round(x * scale)), max(1, round(y * scale))
    return f'Resize to {w} × {h} px\nTotal padding: {width - w} px horizontal, {height - h} px vertical'


def timecode(text):
    frames, fps = numbers(text, 2, integer=True, positive=False)
    if frames < 0 or fps <= 0:
        raise ValueError
    seconds, remainder = divmod(frames, fps)
    return f'{seconds // 3600:02}:{seconds // 60 % 60:02}:{seconds % 60:02}:{remainder:02}'


def shot_list(text):
    values = text.split()
    if len(values) < 2 or len(values) > 301:
        raise ValueError
    fps, *lengths = numbers(text, len(values))
    cursor, rows = 0, ['shot,first_frame,last_frame']
    for i, length in enumerate(lengths, 1):
        count = max(1, round(length * fps))
        rows.append(f'{i},{cursor},{cursor + count - 1}')
        cursor += count
    return '\n'.join(rows)


def bitrate(text):
    minutes, mbps = numbers(text, 2)
    return f'{minutes * 60 * mbps / 8000:.3f} GB'


def pcm(text):
    hz, bits, channels, seconds = numbers(text, 4, integer=True)
    return f'{hz * bits * channels * seconds / 8 / 1048576:.3f} MiB'


def retime(text):
    captured, playback, seconds = numbers(text, 3)
    return f'Speed: {100 * playback / captured:.2f}%\nClip length: {seconds * captured / playback:.3f} s'


def frame_budget(text):
    target, measured = numbers(text, 2)
    return (f'Target: {1000 / target:.3f} ms\nMeasured: {1000 / measured:.2f} FPS\n'
            f'Headroom: {1000 / target - measured:+.3f} ms')


def subtitle(text):
    def stamp(ms):
        return f'{ms // 3600000:02}:{ms // 60000 % 60:02}:{ms // 1000 % 60:02},{ms % 1000:03}'

    lines = text.splitlines()
    seconds, = numbers(lines[0], 1)
    step = round(seconds * 1000)
    captions = [line.strip() for line in lines[1:] if line.strip()]
    if not captions or step < 1 or step * len(captions) >= 360_000_000 or len(captions) > 800:
        raise ValueError
    return '\n\n'.join(f'{i + 1}\n{stamp(i * step)} --> {stamp((i + 1) * step)}\n{line}'
                       for i, line in enumerate(captions))


def _rgb(value):
    if not re.fullmatch('#?[a-fA-F0-9]{6}', value):
        raise ValueError
    return tuple(int(value[i:i + 2], 16) / 255 for i in range(len(value) - 6, len(value), 2))


def _hex(values):
    return '#' + ''.join(f'{round(v * 255):02X}' for v in values)


def _linear(rgb):
    return tuple(v / 12.92 if v <= .04045 else ((v + .055) / 1.055) ** 2.4 for v in rgb)


def colour(text):
    rgb = _rgb(text.strip())
    hue, lightness, saturation = colorsys.rgb_to_hls(*rgb)
    return f'RGB {tuple(round(v * 255) for v in rgb)}\nHSL {360 * hue:.1f}°, {saturation:.1%}, {lightness:.1%}'


def contrast(text):
    def luminance(value):
        r, g, b = _linear(_rgb(value))
        return .2126 * r + .7152 * g + .0722 * b
    a, b = text.split()
    dark, light = sorted((luminance(a), luminance(b)))
    return f'{(light + .05) / (dark + .05):.2f}:1'


def gradient(text):
    start, end, count = text.split()
    first, last = _rgb(start), _rgb(end)
    n = int(count)
    if not 2 <= n <= 256:
        raise ValueError
    return '\n'.join(_hex(a + (b - a) * i / (n - 1) for a, b in zip(first, last)) for i in range(n))


def shader(text):
    return 'float3(' + ', '.join(f'{v:.6f}' for v in _linear(_rgb(text.strip()))) + ')'


def css_palette(text):
    values = text.split()
    return ':root {\n' + ''.join(f'  --color-{i}: {_hex(_rgb(value))};\n' for i, value in enumerate(values, 1)) + '}'


def composite(text):
    foreground, background, percent = text.split()
    ratio = float(percent) / 100
    if not 0 <= ratio <= 1:
        raise ValueError
    return _hex(x * ratio + y * (1 - ratio) for x, y in zip(_rgb(foreground), _rgb(background)))


def harmony(text):
    h, s, v = colorsys.rgb_to_hsv(*_rgb(text.strip()))
    def turn(degrees):
        return _hex(colorsys.hsv_to_rgb((h + degrees / 360) % 1, s, v))
    return f'Complement: {turn(180)}\nTriad: {turn(120)}, {turn(240)}\nNeighbours: {turn(-30)}, {turn(30)}'


def kv_size(text):
    layers, heads, width, tokens, bytes_per_value = numbers(text, 5)
    return f'{layers * heads * width * 2 * tokens * bytes_per_value / 2 ** 30:.3f} GiB'


def weights(text):
    billions, bits = numbers(text, 2)
    return f'{billions * 1e9 * bits / 8 / 2 ** 30:.3f} GiB'


def context_budget(text):
    size, prompt, tools, answer = numbers(text, 4, integer=True, positive=False)
    if min(size, prompt, tools, answer) < 0 or size == 0:
        raise ValueError
    left = size - prompt - tools - answer
    return f'{abs(left):,} tokens ' + ('remaining' if left >= 0 else 'over capacity')


def latency(text):
    prompt, prefill, answer, decode = numbers(text, 4)
    return (f'Prefill: {prompt / prefill:.2f} s\nDecode: {answer / decode:.2f} s\n'
            f'Total: {prompt / prefill + answer / decode:.2f} s')


def inference_cost(text):
    prompt, answer, input_rate, output_rate, runs = numbers(text, 5, positive=False)
    if min(prompt, answer, input_rate, output_rate) < 0 or runs < 1 or not runs.is_integer():
        raise ValueError
    cost = (prompt * input_rate + answer * output_rate) / 1e6
    return f'Per request: {cost:.6f}\nAll requests: {cost * runs:.6f}'
