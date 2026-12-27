"""Reviewed list, input guides, runnable examples and starter collections."""
from dataclasses import dataclass
from typing import Callable

from desktop import plugin_creative as creative
from desktop import plugin_data as data
from desktop import plugin_utilities as utils


@dataclass(frozen=True)
class Plugin:
    category: str
    title: str
    description: str
    example: str
    run: Callable[[str], str]


CATALOG = {}
PACKS = {}


def _category(name, title, entries):
    ids = []
    for key, display, description, example, run in entries:
        if key in CATALOG:
            raise ValueError('Duplicate bundled plugin')
        CATALOG[key] = Plugin(title, display, description, example, run)
        ids.append(key)
    PACKS[name] = dict(id=name, title=title, description=f'All {len(ids)} plugins in {title}.', plugins=ids)


PACKS['starter'] = dict(id='starter', title='Quick start',
                        description='Try a mix of writing, data, creative and AI tools.',
                        plugins=['word-count', 'unique-lines', 'csv-markdown', 'json-format', 'aspect-ratio',
                                 'contrast', 'context-budget', 'clean-url', 'weekdays', 'summary'])

_category('writing', 'Writing', [
    ('word-count', 'Word counter', 'Count words, characters, lines and UTF-8 bytes.', 'Hello world', utils.word_count),
    ('word-frequency', 'Common words', 'Rank the 30 most frequent words, ignoring case.', 'Sea sky sea sand sky sea', utils.word_stats),
    ('repeated-phrases', 'Repeated phrases', 'Find repeated three-word sequences in a draft.', 'The game starts here. The game starts again.', utils.repeated_phrases),
    ('speaking-time', 'Voice-over timer', 'Enter words per minute on the first line and your script below.', '130\nAn explorer leaves the city to find the lost temple.', utils.speaking_time),
    ('unwrap', 'Repair pasted paragraphs', 'Join wrapped lines and keep paragraph breaks.', 'Game design\nand animation\n\nA new term', utils.undo_wrap),
    ('line-wrap', 'Wrap for email', 'Reflow each line at 72 columns.', 'The first review will cover composition, lighting, material choices and the final camera angle.', utils.line_wrap),
    ('unique-lines', 'Clean a list', 'Trim spaces, remove blank and duplicate lines, and keep the original order.', 'Baking\nTexturing\nBaking', utils.unique_lines),
    ('list-diff', 'Compare lists', 'Show added, removed and shared lines. Separate two lists with a line of three dashes.', 'Clay\nGlass\n---\nGlass\nSteel', utils.list_diff),
    ('slug', 'URL slug maker', 'Build a lowercase ASCII slug from a title containing Latin letters or digits.', 'São Miguel — Design Notes', utils.slug),
    ('codepoints', 'Unicode inspector', 'Show Unicode names and codes for up to 512 characters.', 'Café 🌊', utils.codepoints),
    ('plain-punctuation', 'Plain punctuation', 'Replace smart quotes, ellipses, special dashes and spaces.', '“Launch…” — Studio’s choice', utils.smart_punctuation),
])

_category('game-art', 'Game art', [
    ('mip-chain', 'Texture memory', 'Estimate uncompressed mip levels. Enter width, height and bytes per pixel.', '4096 4096 4', creative.mip_chain),
    ('texel-density', 'Texel density', 'Enter texture width, share of UV width (0–1) and mesh width in metres.', '2048 0.5 2', creative.texel),
    ('uv-padding', 'UV gutter check', 'See how many pixels remain between shells. Enter base padding and mip count.', '16 6', creative.uv_padding),
    ('lod-budget', 'LOD triangle budgets', 'Enter source triangles, percent kept per step and level count.', '85000 50 5', creative.lod),
    ('sprite-sheet', 'Sprite sheet capacity', 'Count complete tiles. Enter sheet width and height, then tile width and height.', '2048 1024 192 192', creative.sprites),
    ('terrain-grid', 'Terrain grid', 'Estimate mesh size. Enter columns and rows of quads, then metres per edge.', '128 256 2', creative.terrain),
    ('unit-vector', 'Vector normalizer', 'Find the length and direction of a 3D vector. Enter X, Y and Z.', '3 -4 2', creative.unit_vector),
    ('vertical-fov', 'Camera field of view', 'Convert horizontal to vertical FOV. Enter degrees, screen width and height.', '90 1920 1080', creative.fov),
    ('render-time', 'Render farm planner', 'Estimate time for equal frames. Enter frame count, seconds per frame and worker count.', '2400 48 6', creative.render_time),
])

_category('rendering', 'Rendering', [
    ('texture-blocks', 'Compressed texture memory', 'Estimate a full mip chain. Enter width, height and bytes per 4×4 block (8 for BC1, 16 for BC7).', '4096 2048 16', creative.texture_blocks),
    ('frame-storage', 'Image sequence storage', 'Estimate raw pixels before compression. Enter width, height, channels, bits per channel (8, 16 or 32) and frame count.', '3840 2160 4 16 240', creative.frame_storage),
    ('render-tiles', 'Render tile planner', 'Enter width, height, square tile size and padding per side in pixels. Includes padding at the outer edges.', '7680 4320 1024 16', creative.render_tiles),
    ('frame-gaps', 'Missing frame finder', 'Enter the first and last frame on line one. Paste completed frame numbers below, separated by spaces or line breaks.', '1001 1009\n1001 1002 1004 1005 1005 1008 1009', creative.frame_gaps),
    ('frame-batches', 'Render batches to CSV', 'Split an inclusive frame range into balanced jobs. Enter first frame, last frame and up to 256 workers.', '1001 1240 6', creative.frame_batches),
    ('lens-fov', 'Lens field of view', 'Enter focal length, sensor width and sensor height in millimetres for a rectilinear lens.', '35 36 24', creative.lens_fov),
    ('shutter-angle', 'Shutter angle to exposure', 'Convert motion blur settings to exposure time. Enter FPS and shutter angle in degrees (up to 360).', '24 180', creative.shutter_angle),
    ('stereo-budget', 'VR pixel budget', 'Enter per-eye width and height, target FPS and resolution scale per axis in percent. Use whole numbers.', '2160 2160 90 120', creative.stereo_budget),
])

_category('media', 'Video & audio', [
    ('aspect-ratio', 'Aspect ratio', 'Simplify pixel dimensions. Enter width and height.', '3840 2160', creative.aspect),
    ('frame-fit', 'Fit to canvas', 'Find resize dimensions and padding. Enter source width and height, then target width and height.', '1920 1080 1080 1920', creative.fit),
    ('timecode', 'Frame to timecode', 'Convert a frame number to non-drop timecode. Enter frame and whole-number FPS.', '9123 24', creative.timecode),
    ('shot-list', 'Shot list to CSV', 'Create zero-based inclusive frame ranges. Enter FPS followed by each shot length in seconds.', '24 4 3.5 8 2', creative.shot_list),
    ('video-size', 'Video size estimate', 'Enter duration in minutes and combined bitrate in Mbps.', '85 12', creative.bitrate),
    ('pcm-size', 'PCM audio size', 'Estimate raw audio size. Enter sample rate, bits, channels and seconds.', '48000 24 2 180', creative.pcm),
    ('retime', 'Slow motion planner', 'Enter recorded FPS, playback FPS and original duration in seconds.', '120 24 8', creative.retime),
    ('frame-budget', 'Frame time budget', 'Compare a capture with the target. Enter target FPS and measured milliseconds per frame.', '60 18.2', creative.frame_budget),
    ('subtitles', 'SRT caption draft', 'Enter seconds per caption on the first line, then one caption per line.', '2.5\nOpen the editor.\nChoose a scene.\nPress Play.', creative.subtitle),
])

_category('colour', 'Colour', [
    ('colour-inspector', 'Colour inspector', 'Convert a six-digit hex colour to RGB and HSL.', '#7963EC', creative.colour),
    ('contrast', 'Contrast ratio', 'Compare relative luminance. Enter two six-digit hex colours.', '#FFFFFF #202234', creative.contrast),
    ('gradient', 'Gradient palette', 'Enter two hex colours and the number of sRGB steps, including both endpoints.', '#5A39D8 #69EAD8 7', creative.gradient),
    ('shader-colour', 'Linear shader colour', 'Convert a six-digit sRGB hex colour to linear float3.', '#8080FF', creative.shader),
    ('css-palette', 'CSS colour variables', 'Turn hex swatches into numbered CSS custom properties.', '#232432 #9477FF #F7FAFC', creative.css_palette),
    ('colour-composite', 'Alpha preview', 'Blend in sRGB. Enter foreground and background hex colours, then opacity percent.', '#95AAFF #161616 65', creative.composite),
    ('colour-harmony', 'Colour harmonies', 'Build complementary, triadic and neighbouring colours from one hex swatch.', '#3499C3', creative.harmony),
])

_category('local-ai', 'Local AI', [
    ('kv-cache', 'KV cache estimate', 'Enter layers, KV heads, head width, tokens and bytes per value. Excludes runtime overhead.', '32 8 128 49152 2', creative.kv_size),
    ('weights', 'Model weights', 'Estimate raw storage. Enter billions of parameters and average bits per weight.', '27 4.5', creative.weights),
    ('context-budget', 'Context planner', 'Enter window, prompt, tools and reserved reply tokens to check fit.', '49152 36500 4200 4096', creative.context_budget),
    ('latency', 'Generation time', 'Enter prompt tokens, prefill tokens/s, reply tokens and decode tokens/s. Excludes queue time.', '16000 2100 1200 92', creative.latency),
    ('inference-cost', 'Inference cost', 'Enter input and output tokens, their prices per million in the same currency, then request count.', '18000 2000 0.1 0.4 250', creative.inference_cost),
])

_RECORDS = '[{"id":1,"item":"Note"},{"id":2,"item":"Pen","size":null}]'
_TABLE = 'name,count\nNote,3\nPen,7\nNote,3'

_category('json', 'JSON', [
    ('json-format', 'JSON formatter', 'Check and indent JSON. Reject duplicate keys and excessive nesting.', '{"key":[1,true,null]}', data.json_format),
    ('json-lines', 'JSON Lines reader', 'Turn separate JSON records into one array.', '{"id":1}\n{"id":2}', data.json_lines),
    ('json-pointers', 'JSON paths', 'Map each leaf to a JSON Pointer, including array indexes.', '{"tools":[{"id":"test"}]}', data.json_pointers),
    ('json-audit', 'Field coverage', 'Count missing and null fields across an array of objects.', _RECORDS, data.json_audit),
    ('json-index', 'Index by ID', 'Key JSON records by their unique id field.', _RECORDS, data.index_json),
    ('json-csv', 'JSON to CSV', 'Export an array of objects with a combined header row.', _RECORDS, data.json_csv),
])

_category('tables', 'Tables', [
    ('csv-json', 'CSV to JSON', 'Use unique column names as keys and keep field values as strings.', _TABLE, data.csv_json),
    ('tsv-csv', 'Spreadsheet paste', 'Convert tab-separated spreadsheet cells to CSV.', 'name\tcount\nNote\t2', data.tsv_csv),
    ('csv-markdown', 'Markdown table', 'Convert CSV with headers into a formatted Markdown table.', _TABLE, data.csv_markdown),
    ('transpose', 'Transpose CSV', 'Swap rows and columns in a rectangular table.', _TABLE, data.transpose),
    ('distinct-rows', 'Remove duplicate rows', 'Keep the header and first copy of each matching CSV row.', _TABLE, data.distinct),
    ('duplicate-ids', 'Repeated IDs', 'Find repeated keys in the first CSV column after the header.', _TABLE, data.duplicate_ids),
    ('group-sums', 'Totals by group', 'Sum two-column CSV by group. Include a header and decimal amounts.', _TABLE, data.group_sums),
    ('column-audit', 'Column audit', 'Count filled, empty and distinct entries per CSV column.', 'name,value\nNote,\nPen,3', data.columns),
    ('sort-table', 'Sort records', 'Sort CSV rows alphabetically by the first column. Keep the header.', 'id,name\nB,Note\nA,Pen', data.sort_table),
])

_category('developer', 'Developer', [
    ('diff-stats', 'Patch summary', 'Count hunks and line changes in a unified diff.', '@@ -1 +1,2 @@\n-red\n+green\n+blue', data.diff_stats),
    ('merge-markers', 'Merge conflict finder', 'Show line numbers for Git conflict markers.', '<<<<<<< ours\nred\n=======\nblue\n>>>>>>> theirs', data.merge_markers),
    ('task-markers', 'Code task finder', 'Collect TODO, FIXME, HACK and XXX lines with their line numbers.', '// TODO add icons\nopen()\n// FIXME check result', data.tasks),
    ('log-levels', 'Log summary', 'Tally the first severity tag per line without copying log contents.', 'INFO Ready\nWARN Queue full\nINFO Resumed', data.log_levels),
    ('changelog', 'Changelog builder', 'Group conventional commit subjects into Markdown release notes.', 'feat(ui): add search\nfix: handle timeout\nfeat!: switch formats', data.changelog),
    ('file-types', 'File inventory', 'Count extensions from a pasted list of paths. No files are opened.', 'src/App.kt\nsrc/Theme.kt\nREADME.md', data.path_report),
    ('whitespace', 'Whitespace inspector', 'Locate mixed indentation and trailing whitespace by line number.', ' \texample\nline   ', data.editor_whitespace),
])

_category('markdown', 'Markdown', [
    ('outline', 'Document outline', 'Extract Markdown heading levels and skip fenced code.', '# Day one\n## Materials\n## Lighting', utils.outline),
    ('checklist', 'Checklist maker', 'Create a Markdown task list from separate lines.', 'Sketch\nModel\nTexture', utils.checklist),
    ('progress', 'Checklist progress', 'Count completed tasks and show remaining Markdown items.', '- [x] Sketch\n- [ ] Model\n- [ ] Texture', utils.progress),
    ('footnotes', 'Footnote builder', 'Number unique lines as Markdown footnote definitions.', 'Field notes\nDesign review, page 3', utils.footnotes),
    ('code-fence', 'Code block wrapper', 'Choose a Markdown fence long enough for an embedded snippet.', 'print("Ready")', utils.code_fence),
    ('blockquote', 'Quote formatter', 'Prefix each paragraph and blank line for Markdown block quotes.', 'First line\n\nAnother thought.', utils.blockquote),
])

_URL = 'https://example.org/work?tag=3D&tag=UX&utm_source=notes#art'
_category('web', 'Web & links', [
    ('url-parts', 'URL inspector', 'Split an HTTP link into its address, path, query and fragment without opening it.', _URL, utils.url_parts),
    ('clean-url', 'Clean tracking links', 'Remove UTM and common click IDs. Query encoding may change, so avoid signed links.', _URL, utils.clean_url),
    ('query-values', 'Query parameters', 'Extract query values from a URL and group repeating keys.', _URL, utils.query_values),
    ('extract-links', 'Link collector', 'Find distinct HTTP links in plain text.', 'Read https://example.org and https://example.com today.', utils.extract_urls),
    ('url-encode', 'URL component encoder', 'Encode one path or query value using UTF-8.', '3D Art / VFX', utils.url_encode),
    ('url-decode', 'URL component decoder', 'Decode a percent-encoded UTF-8 value.', '3D%20Art%20%2F%20VFX', utils.url_decode),
    ('html-escape', 'HTML text encoder', 'Escape markup and quotes for HTML text.', '<em>Art & design</em>', utils.html_encode),
    ('html-unescape', 'HTML entity reader', 'Turn HTML entities into plain characters.', 'Caf&eacute; &amp; tea', utils.html_decode),
])

_category('encoding', 'Text encoding', [
    ('base64-encode', 'Base64 encoder', 'Encode UTF-8 text as standard Base64.', 'Hello, world!', utils.b64_encode),
    ('base64-decode', 'Base64 text reader', 'Decode Base64 that contains UTF-8 text.', 'SGVsbG8sIHdvcmxkIQ==', utils.b64_decode),
    ('hex-text', 'UTF-8 byte viewer', 'See the hexadecimal bytes for each string.', 'Café', utils.hex_text),
    ('unhex', 'Hex to text', 'Read pairs of hexadecimal digits as UTF-8.', '43 61 66 c3 a9', utils.unhex),
    ('json-literal', 'JSON string escaper', 'Quote and escape pasted text as a JSON string.', 'Press "Play"\nContinue', utils.json_literal),
])

_category('calendar', 'Dates & time', [
    ('date-diff', 'Days between dates', 'Enter start and end dates in YYYY-MM-DD format.', '2026-12-01 2027-01-01', utils.date_diff),
    ('date-shift', 'Deadline offset', 'Enter a date and a signed day count to add or subtract.', '2026-12-25 21', utils.date_shift),
    ('weekdays', 'Working days', 'Count Monday to Friday inclusively between two dates. Holidays are included.', '2026-12-01 2026-12-31', utils.weekdays),
    ('date-info', 'Week number', 'Find the weekday, ISO week and ordinal day for a date.', '2026-12-25', utils.date_info),
    ('month', 'Monthly calendar', 'Generate a Monday-first calendar. Enter year and month.', '2027 1', utils.month),
    ('unix-time', 'Unix timestamp', 'Convert an ISO timestamp with a UTC offset to epoch seconds.', '2026-12-25T09:30:00-05:00', utils.unix_time),
    ('utc-iso', 'UTC date reader', 'Convert Unix seconds to an ISO timestamp in UTC.', '1735689600', utils.utc_iso),
    ('offset-time', 'Fixed time offset', 'Enter a zoned ISO timestamp and target offset from UTC in minutes.', '2026-12-25T15:00:00Z -300', utils.offset_time),
])

_SERIES = '23 26 27 32 47 83 92 99 104'
_category('numbers', 'Numbers', [
    ('summary', 'Summary statistics', 'Calculate centre, range and spread from space-separated values.', _SERIES, utils.summary),
    ('moving-average', 'Rolling average', 'Enter the window size followed by a sequence of measurements.', '3 5 6 8 9 10 9', utils.moving_average),
    ('percent-change', 'Percentage change', 'Compare a positive starting value and a positive ending value.', '68 98', utils.percent_change),
    ('weighted-mean', 'Weighted average', 'Enter a score and its weight on each line.', '82 20\n79 30\n93 50', utils.weighted_mean),
    ('regression', 'Linear trend', 'Fit a straight line to paired measurements. Enter X and Y on each line.', '1 4\n2 6\n3 8', utils.regression),
    ('percentiles', 'Latency percentiles', 'Calculate nearest-rank p50, p90, p95 and p99 from measurements.', _SERIES, utils.percentiles),
    ('sizes', 'Storage converter', 'Compare decimal and binary units from a byte count, up to one trillion.', '17179869184', utils.sizes),
    ('temperature', 'Temperature converter', 'Convert Celsius to Fahrenheit and Kelvin.', '25', utils.temperature),
    ('transfer', 'Transfer time', 'Estimate ideal transfer seconds. Enter size in decimal GB and speed in Mbps.', '14 250', utils.transfer),
    ('number-bases', 'Number bases', 'Show a decimal integer in binary, octal and hexadecimal.', '1023', utils.number_bases),
    ('normalize', 'Scale from zero to one', 'Normalize a list with at least two distinct measurements.', _SERIES, utils.normalize),
])
