# Adaptive Intelligence Engine 9.0 implementation checklist

Audited base for PR #2651 is `a7e7ff71d84915cfe42e35cdc0366cf63a0a2a67`. Roadmap order follows the original 150 items. **Existing** means a relevant implementation was located. **Partial** means the identified path covers part of the requirement. **Changed** identifies work in this continuation. **Open** means that the requested capability remains to be demonstrated or built. Source inspection and synthetic tests establish limited scope. The checklist leaves device, live-provider, cross-level performance and release qualification open.

## A. Instant

1. Existing · `AdaptiveAnswer` handles eligible direct calculations.
2. Existing · `IntelligenceIntent` and app-assisted search admission select live lookup.
3. Partial · `SearchTaskRecovery` permits qualified historical status recovery.
4. Partial · `MultiEngineSearchTool` coordinates bounded search providers. Instant-specific race latency needs a live test.
5. Partial · Source sufficiency can stop acquisition. Measure first sufficient provider across slow siblings.
6. Existing · `SearchEvidenceContract` permits zero reads for eligible Instant previews.
7. Existing · `IntelligenceExecutionPolicy` supplies level-specific writer guidance.
8. Existing · The eligible Instant search path skips an optional model review.
9. Partial · Provider streaming exists. Measure first supported output outside direct paths.
10. Partial · `SearchTaskRecovery` can return a qualified outcome. Exercise all no-source failure paths.

## B. FAST and Balanced

11. Existing · Adaptive search and evidence policies constrain FAST.
12. Existing · `SearchEvidenceContract` applies selective verification.
13. Existing · Balanced discovery opens a bounded research direction for eligible tasks.
14. Existing · `IntelligenceEffort` and `SearchEvidenceContract` separate FAST and Balanced behavior.
15. Partial · Level prompts guide answer length. Verify calibrated length across task types.
16. Partial · Balanced discovery can add secondary context. Verify relevance and breadth.
17. Existing · The evidence contract requires pages based on the task and initial previews.
18. Existing · App-assisted verification uses conditional admission before invoking more work.
19. Existing · Discovery uses marginal coverage and bounded stale rounds.
20. Partial · Conflicts, elevated topics and explicit verification increase requirements.

## C. Deep

21. Existing · `ClaimEvidenceGraph` provides bounded discovery directions.
22. Partial · Directions include prior history. Verify dates and provenance in delivered timelines.
23. Partial · Synthesis guidance distinguishes explanation from commentary. Causal claim checks remain open.
24. Existing · Evidence checks detect conflicting passages and can request corrections.
25. Existing · Publisher groups inform independent corroboration.
26. Partial · Dated synthesis is prompted. Chronology validation remains open.
27. Partial · Comparative queries and dataset projection exist. Alternative-explanation coverage needs testing.
28. Partial · Page readers supply excerpts. Long-document passage coverage needs testing.
29. Existing · `SearchEvidenceContract` reports unresolved acquisition reasons.
30. Partial · Authorized retained previews may be reused. Deep-to-PRO evidence and provenance retention needs qualification.

## D. PRO

31. Partial · `ProResearchPresentation` and deeper acquisition budgets target expanded context.
32. Partial · Retained evidence can seed follow-up research. Cumulative lower-level findings need testing.
33. Changed · Preview reuse prompts PRO discovery when the retained entry lacks completed discovery and expansion is eligible.
34. Existing · PRO discovery directions include secondary questions.
35. Existing · Discovery includes background and event history.
36. Partial · Specialist commentary is a query direction. Verify diversity of independent original reporting.
37. Partial · Specialist blog discovery and attribution guidance exist. Forum coverage needs tests.
38. Partial · Labeled speculation is supported by guidance. Verify evidence adherence and attribution.
39. Partial · Evidence review receives distinct-finding and omission guidance. Measure omissions independently.
40. Partial · Writer instructions support lengthy evidence-backed answers within the accepted output cap.

## E. Search

41. Existing · `MultiEngineSearchTool` coordinates selected providers.
42. Partial · Provider health and cooldowns inform admission. Rank quality with reviewed outcomes.
43. Existing · Provider preflight distinguishes rejected and dispatched attempts.
44. Existing · Multi-engine acquisition can continue with eligible providers.
45. Existing · Provider cooldown and per-engine health gates exist.
46. Partial · `AdaptiveWebSearch` and retrieval deadlines bound work. Provider-specific calibration is open.
47. Existing · App-assisted verification builds alternate query wording.
48. Partial · Engine work can run concurrently. Context verification rounds remain ordered.
49. Existing · URL and duplicate-content handling exist in search merge and evidence selection.
50. Partial · Coverage delta controls discovery stopping. Predictive queue prioritization needs verification.

## F. Crawler

51. Existing · Search and crawler admission track unavailable hosts.
52. Existing · DNS failures can defer individual page reads.
53. Existing · Bounded read recovery and reader deadlines exist.
54. Partial · Multiple crawler and extraction paths exist. Fixture-based strategy selection needs qualification.
55. Partial · App-assisted extraction retains useful previews on page failure.
56. Partial · Independent verification can exclude prior domains. Verify crawler-failure-specific alternatives.
57. Existing · `SearchCrawlStage` and app-assisted acquisition bound workers.
58. Existing · Evidence assembly selects bounded passages for the task.
59. Partial · Gaps and graph conflicts steer search. Validate crawler feedback for each failure class.
60. Existing · Evidence receipts distinguish pages, previews and title-only results.

## G. Evidence

61. Partial · Search memory is partitioned and may be shared within accepted authority.
62. Existing · `ScopedSearchEvidenceStore` retains eligible preview evidence in the vault.
63. Existing · Search evidence retention applies task-sensitive freshness and current grants.
64. Partial · Claim ranking exists within a retained lookup. Paraphrase retrieval in this search vault remains open.
65. Partial · `ClaimEvidenceGraph` tracks derived findings. Persisted search entries remain source previews.
66. Partial · Source links and publisher grouping survive. Complete dates and extraction provenance need qualification.
67. Open · Persistent claim-by-claim version history remains unverified.
68. Partial · Claim grouping links evidence topics. A persistent typed entity relationship graph remains open.
69. Partial · Cached previews can seed further discovery. Verify unchanged-authority reuse during level switches.
70. Existing · App-assisted cache admission checks profile, conversation, tools and privacy.

## H. Routing

71. Existing · `IntelligenceIntent` and level policy classify common task shapes.
72. Existing · Routing uses the accepted intent and user instructions.
73. Existing · Search policy distinguishes fresh lookups and stable historical recovery.
74. Partial · Contradictions and evidence gaps increase verification. General uncertainty calibration needs testing.
75. Existing · Direct, search, repository and retained-source routes have separate admission criteria.
76. Existing · Accepted settings flow through shared intelligence effort. Verify every migration and UI entry point.
77. Existing · Adaptive search, context and tool ceilings bound accepted work.
78. Partial · Provider/readiness routing exists. Qualify all fallback combinations.
79. Existing · PRO guidance respects explicit brevity and format; routing honors offline requests.
80. Partial · Evidence can reroute discovery and page acquisition. Broader strategy reassessment needs testing.

## I. Delivery

81. Partial · Eligible app-assisted research can publish a supported lead.
82. Partial · `ResearchDeliverySession` supports incremental research delivery on eligible paths.
83. Partial · Progressive paths overlap evidence display and acquisition. Verify actual writer overlap.
84. Partial · Checkpoint and durable journal components exist. Qualify restart for each segment type.
85. Existing · Chat and Combined flows use preview text.
86. Existing · Preview summaries have dedicated render paths. Verify live provenance.
87. Partial · Delivery and writer guidance limit duplication. Benchmark repeated statements across revisions.
88. Partial · Early cited leads exist. Incremental citation-to-claim delivery needs broader tests.
89. Partial · Evidence-driven corrections exist. Test contradiction after publication.
90. Existing · Ordinary long answers render directly in the conversation.

## J. Models and context

91. Existing · `IntelligenceExecutionPolicy` assembles task-specific instructions.
92. Existing · Intelligence effort selects writer instructions.
93. Partial · Context budgeting retains relevant conversation sections. Review semantic recall loss.
94. Existing · App-assisted compact evidence packets preserve source references.
95. Existing · `ContextBudgetService` and route limits govern request assembly.
96. Existing · `ResponseContinuationPlan` and budget assembly reserve output.
97. Partial · Review output budgeting and limit-specific receipts exist. Full truncation qualification remains open.
98. Partial · GitHub has typed continuation. General FAST/PRO reviewer continuation remains open.
99. Existing · Local readiness and per-turn failure memory skip unavailable delegates in eligible paths.
100. Partial · Instant bypasses conditional helper invocations. Audit all other roles for duplicate requests.

## K. Recovery

101. Existing · Transport and issue-report classifiers retain typed failures.
102. Existing · Search recovery distinguishes qualified output and reconciliation.
103. Partial · Retrying has a distinct recovery path. Verify reset semantics for every run budget.
104. Existing · Settled evidence can survive interrupted, read-only acquisition.
105. Partial · Execution records distinguish some unassessed answer outcomes. Semantic resolution is still incomplete.
106. Partial · Provider, search and crawler deadlines bound stalls. Unified watchdog qualification remains open.
107. Partial · Runtime terminal statuses exist. Cross-mode fault matrix remains open.
108. Changed · Optional MCP discovery deadlines become connection-local failures while parent cancellation propagates.
109. Partial · Intelligence and tool checkpoints exist. Crash recovery across all stages needs testing.
110. Partial · Coroutine cancellation and durable answers exist. Device interruption and reconnect tests remain open.

## L. Verification

111. Partial · `ClaimEvidenceGraph` and evidence review examine claim coverage.
112. Existing · Authoritative search and publisher prioritization favor primary sources at acquisition.
113. Existing · Grouping rejects duplicated and syndicated evidence as independent support.
114. Open · Event, publication and update date verification needs end-to-end evidence.
115. Partial · Evidence conflict detection guides corroboration. General adjudication remains open.
116. Partial · Qualified packets expose uncertainty and remaining evidence gaps.
117. Partial · PRO writer guidance labels reported theories. Semantic verification still requires reviewed examples.
118. Partial · Evidence packets cite known sources. Claim-to-citation integrity needs qualification.
119. Partial · Exact calculations exist. Cross-source numerical consistency is unqualified.
120. Partial · Evidence and quality gates reduce unsupported output. A comprehensive factual regression corpus remains open.

## M. Presentation

121. Existing · `AnswerDataset` selects relevant visual affordances and excludes chart-programming prompts.
122. Existing · `AnswerDatasetCard` and `AnswerDatasetVisuals` implement interactive visual rendering. Verify each requested chart type.
123. Partial · Structured dataset projection exists. Automated claim provenance for every point remains open.
124. Partial · Existing interactive datasets support inspection. Scenario comparison controls need verification.
125. Partial · Timeline formatting can be requested and prompted. Automatic chronology extraction needs tests.
126. Existing · Instant and PRO apply different formatting guidance.
127. Existing · Visual settings support configurable palettes. Check contrast across themes.
128. Partial · Source citations exist. Claim-level interactive evidence inspection remains open.
129. Partial · Inline rendering and adaptive typography exist. Readability qualification remains open.
130. Partial · Dataset parsing and qualification exist. Verify measured versus illustrative provenance.

## N. Modes

131. Existing · `CombinedPolicyResolver` resolves the accepted Combined policy.
132. Existing · Combined specialist roles are assigned to contributors.
133. Partial · Combined modes can share eligible evidence. Verify authorization and duplicate-dispatch behavior end to end.
134. Existing · Combined synthesis can use remaining contributors after individual failures.
135. Partial · Combined synthesis uses scoped sources and structured contributor inputs. Qualify contradiction resolution.
136. Partial · Gateway has an intelligence binding. Cross-runtime equivalence needs testing.
137. Existing · Gateway ownership follows the saved or explicit exclusive choice.
138. Partial · Local assist and readiness gates exist. Measure planning and evidence selection gains on supported devices.
139. Open · Portable checkpoint compatibility across engines remains unqualified.
140. Partial · Combined uses standard previews. Compare all preview events across Standard, Combined and Gateway.

## O. Qualification

141. Existing · `benchmark_intelligence_range.py` creates matched trials at all five levels.
142. Partial · Reviewed outcomes are separate from provider availability. Real run grading still needs curated observations.
143. Partial · Qualification accepts recorded first-answer timing. Real first useful answer instrumentation needs verification.
144. Existing · The matched benchmark counts distinct, reviewed and cited findings.
145. Changed · Qualification reports reviewed evidence utilization with sample counts and explicit missing measurements.
146. Partial · Finding density and token/latency metrics exist. Reviewed efficiency per search and per page remains open.
147. Partial · Existing failure regressions cover several classes. Candidate outage and disconnection campaign remains open.
148. Existing · Accepted run policy and diagnostic receipts are retained for eligible paths.
149. Existing · Matched qualification rejects reviewed regressions. Hosted, exact-head release coverage remains open.
150. Open · Automated evidence-based recommendations and live calibration remain open.

The benchmark also accepts all eight reviewed quality dimensions using the roadmap weights. Legacy scalar reviews remain supported. A score requires supplied reviewer observations. The host benchmark tests use synthetic data and establish calculator and regression-gate behavior only.
