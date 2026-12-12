# Structured source changes and affected-test selection

Repository: `tailscale-signin/GPT_Mobile_AI-improved`. Base: `main` at
`6435462ac6f306d63b720205a9f2aafc33de1e4d`. Target: PR #2651,
`feature/windows-native-benchmark-kit`. Starting head:
`a9992a9c6b5d51e7ab4143fc7764c2984318157d`.

## Runtime changes

The existing engineering workspace now discovers `syntax_symbols` through its
normal role-specific tool catalog. Python uses its AST; Kotlin, Java,
JavaScript and TypeScript use the packaged tree-sitter grammars. Each declaration
has an identity bound to its file, complete source digest, kind, qualified name
and exact byte interval. Navigation returns bounded pages and never counts as
having read the source.

An ordinary file proposal can carry `symbol_edits` with the observed symbol ID,
declaration digest and exact replacement. The original Git blob must still match
the selected tree, and the complete declaration must have appeared in an admitted
model request. Overlapping declarations, moved identities, damaged syntax,
unavailable grammars and oversized source are rejected. The entire resulting file
is parsed before it becomes a candidate. Python declaration intervals include
decorators, indentation and whole lines; the other grammars use exact node byte
intervals. This is syntax validation, not compiler or behavioral qualification.

The existing 20-file proposal boundary coordinates refactoring changes. A failed
declaration in any member rejects the proposal without modifying retained source.
Normalized changes continue through the existing secret scanner, approved check
catalog, review, exact-patch validation and publication policy.

`affected_tests` now connects those candidates to the existing repository graph
and exact-revision JVM call index. It accepts observed changed paths or a retained
candidate. Traversal first restricts the graph to the current task's source tree;
compiler evidence additionally verifies each visible source blob. Account,
authorization and cancellation checks remain active around retrieval.

The result distinguishes changed tests, indexed dependencies, compiler call
chains and weaker filename candidates. It returns an explicit next
`discover_tests` request; test discovery now accepts a bounded selected-path list
and still maps individual cases only to host-approved commands. Cursors bind the
source, policy, candidate and observation. Unavailable or incomplete indexes and
missing test candidates remain explicit. No candidate or exploratory result can
remove full final validation or required CI.

## Requirement mapping

| Requirement | Implemented runtime behavior | Remaining qualification boundary |
| --- | --- | --- |
| U03 | Structured declaration changes for the supported parsers | A syntactically valid edit can still be semantically wrong; ordinary compilation and behavior checks remain required. |
| U05 | One atomic normalized proposal for coordinated changes across files | Refactoring correctness depends on accepted requirements and the resulting tests. |
| W02 | Select affected test candidates from a pinned candidate or changed paths, then resolve approved checks | Incomplete indexing cannot prove exhaustive affected-test coverage. |
| W03 | Expand selected tests using exact-revision JVM call evidence | Debug bytecode does not cover every variant, reflection, inlining or dynamic dispatch. |

V06 receives a useful missing-candidate signal, but remains partial: absence of a
discovered test does not establish that a particular changed behavior is untested.

## Validation

The focused production-source suites passed 138 cases, including nine structured
edit cases and seven affected-test cases. The combined suite also covers existing
workspace tools, discovery, worker contracts, task context and intelligence.
Earlier overlapping runs are not additive. New regressions exercise the actual
proposal normalizer, source-exposure owner, parsers, dependency traversal and
static case discovery. The JVM expansion test uses a controlled compiler index
at the external artifact boundary. No live GitHub, Android, Windows or full
compiler qualification is inferred from these host runs.

The central task checkpoint records subsequent canonical validation and delivery.
