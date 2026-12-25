# Visual Intelligence 4.0

Base: PR 2651, feature/windows-native-benchmark-kit, f295ffb4d8c69708124e371c913bbfd6e5000326.
Rebased onto 68536d9d90db075e993e459d7cd42b024ab45fcc to preserve concurrent Gateway and chat changes.
Work targets the existing declarative chat visuals and shared answer validation.
Qualification requires Android rendering, provider replay and physical-device measurements.

## Implementation

- Normalize series-based declarative specifications into the existing bounded dataset format. Validate axis bounds, series colors, source references, and declared derived values.
- Extend native chat charts with stepped, stacked, lollipop, sparkline, heatmap, radar, histogram, waterfall, box, bubble and forest views. Retain existing visual formats and table fallback.
- Add chart palettes, selection, zoom, window navigation, fullscreen, local view preferences, source inspection and chart-specific PNG, SVG and XLSX exports for supported series views.
- Add device-local Visual Intelligence settings and request-specific visual selection guidance. Validate explicit graph deliverables and narrowly recognized same-denominator rate changes.
- Add validated candlestick, bullet and survival views. Deduplicate identical receipt-free successful tool observations in review context while retaining distinct execution receipts and failures.
- Retain the existing shared provider, research and execution controls.

## Qualification limits

Android compilation, device gestures, rendering, export round trips, Gateway synchronization and live-provider quality require Android/hosted qualification. The requested 120 Hz, latency, benchmark and percentage targets remain unmeasured. Specialized formats require the corresponding underlying observations. Additional specialized statistical formats and automatic provider-level resource tuning remain follow-up work. Label edits are local presentation preferences, and selected-point questions are added to the composer for review before sending. Relative and logarithmic views are available when their data requirements are met.

## Follow-up verification

The portable dataset and projection suites passed 27 tests using Kotlin 1.9.24 with serialization 1.6.3 and JUnit 4.13.2. Changed Kotlin files passed ktlint 1.3.1. This host check does not compile the Android UI against the project toolchain.
