# Visual information inside AI conversations

This extends the existing native `AnswerDataset` renderer on PR #2651 rather than
introducing a browser or a separate conversation format. The initial source is
`4ed495a612b2511e0219d045fc58867d4c6d6c00` on
`feature/windows-native-benchmark-kit`. The same Markdown surface presents normal,
GitHub, restored and Combined answers.

## Presentation

The assistant may include a `gptmobile-visual` fenced JSON block when comparative
data is easier to understand visually. Existing `gpt-ui` blocks remain supported.
Keep the useful finding in surrounding prose, including its evidence and any
uncertainty. Visual formatting does not verify a claim or establish task success.

```json
{
  "version": 1,
  "type": "metrics",
  "title": "Diagnostic findings",
  "columns": ["Measure", "Value"],
  "rows": [["Failed calls", "19"], ["Measured latency", ""]],
  "units": ["calls", "ms"],
  "notes": ["From this captured sample", "No measurement recorded"],
  "caption": "Illustrative data; replace with observed values"
}
```

| Type | Native view | Value contract |
| --- | --- | --- |
| `metrics` | Up to six large metric cards, one or two columns | Label plus a bounded decimal or blank for unknown |
| `overview` | Up to twelve key/value rows | Label plus text; suitable for branch, revision, build and status |
| `bars` | Comparison bars sharing a zero baseline | Same-unit finite decimals, including negative and zero values; missing rows have text but no bar |
| `distribution` | A stacked share bar with exact textual counts | Up to twelve complete nonnegative parts of the stated population; shares are explicitly relative to listed values |
| `table` | Scrollable, sortable table with bounded row expansion | Up to eight columns and 64 rows |
| `places`, `sources`, `diagram` | Existing map, source list and relationship views | Existing validated location, HTTPS and directed-edge contracts |

Optional `units` and `notes` arrays match the row count. Optional `caption` gives
the sample, observation date, uncertainty or target/estimate status. Up to four
`sources` may supply `title` and an HTTPS `url`; links open only after a tap.
No remote content loads merely because a visual is rendered. The application does
not infer that a model-supplied source supports a number.

Values are stored as unformatted strings. Zero remains zero; blank is displayed
as “Not available.” Charts never coerce unknown values to zero, force signed values
into a positive-only scale or compare different units. All-zero distributions
retain their exact values without inventing a nonzero share. Cards respond to the
available width and font scale. Chart labels remain available to accessibility
services; colored geometry is decorative.

## Generation and continuity

`AnswerDataset.instruction` advertises a minimal contract for relevant data,
comparison, diagnostic and report requests with at least 4,096 context tokens,
and the fuller compact contract from 8,192 tokens. Larger routes can advertise
a shorter availability hint for broader investigations
whose tools may discover useful data. Simple short conversation and explicit
plain-text/no-chart requests do not receive the hint. Normal and Combined writer
preparation own final context admission; a format hint never expands route capacity.

An incomplete streamed fence displays a small preparing state. A complete valid
block becomes native Compose content. Invalid, unknown, oversize or unsupported
data retains the ordinary code fallback, preserving the original answer. Parsing
is bounded by source length, nesting depth, row count, text size and explicit types.
This protocol has no executable expressions, tool actions, HTML or JavaScript.

The saved response remains unchanged. `AnswerDatasetProjection` converts only
complete validated visual fences into readable Markdown for copying, selection
and text/Markdown export. Ordinary fenced examples and malformed blocks remain
literal. Exported CSV includes row-associated units and notes after sorting and
neutralizes spreadsheet formula cells. Speech uses the existing concise data-in-
chat notice and speaks the surrounding explanation, without reading JSON fields.
Both streaming and replay use the same speech projection.

## Verification boundaries

Behavior tests cover malformed and deeply nested input, signed/zero/unknown data,
unit compatibility, HTTPS source validation, stable metadata sorting, CSV escaping,
complete and partial fence projection, nested code examples, generation opt-outs
and streaming/replay speech. Compose tests cover two-column cards, narrow large-font
stacking and accessible numeric labels. Host JVM results cover the contract, projection and
speech helpers; full Android compilation, Compose execution and device rendering
remain separate qualification steps.
