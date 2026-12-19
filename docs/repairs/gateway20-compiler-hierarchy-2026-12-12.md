# Compiler hierarchy and JVM dispatch evidence

## Source and intent

Repository: `tailscale-signin/GPT_Mobile_AI-improved`; PR #2651. This batch was
implemented in isolated worktree `next`, branch `gateway20-next-20261212`, from
local seed `107e819b558c3e5c37f3c4bb20c8ff1584d69fcd`. The first implementation
batch was subsequently published at
`592d5709e831f78729d79f91ebb4850f3ed9b23d`. Integration and source-bound release
evidence are recorded by the parent task after replay onto its selected parent.

The prior compiler index retained direct invocation owners and descriptors, but
discarded type inheritance, method access and invocation kind. Consequently,
an interface call could not identify a changed implementation as a possible
target, and a call naming a subclass could lose an inherited declaration whose
bytecode belonged to its superclass.

## Production behavior

`CompilerCalls.java` now extracts class access, superclass and interfaces,
method access, and the opcode for each ordinary invocation. The trusted reader
interprets compiled files through ASM; it does not load or execute repository
classes. `build_jvm_call_index.py` binds this metadata to tracked source blobs
and emits schema 2. Ambiguous source mappings and duplicate class owners stay
excluded with coverage counts. Existing method fingerprints and direct-call
rows remain available.

The new `jvm_hierarchy.py` owner validates the metadata and supplies bounded
declaration resolution and possible dispatch analysis. It handles inherited
symbolic owners, Java/Kotlin overrides, interface implementations inherited
from another class, generic bridge methods, interface defaults, and transitive
package-access overrides. Private, static, final, constructor and `super`
boundaries prevent ordinary same-name methods from becoming invented overrides.
Cross-package package-private declarations are not presented as callable
inherited members.

The implementation follows the distinction between symbolic method resolution,
overriding and runtime selection in the
[JVM specification, sections 5.4.3–5.4.6](https://docs.oracle.com/javase/specs/jvms/se21/html/jvms-5.html#jvms-5.4.3.3).
A compiler-proved hierarchy can identify possible implementations. It does not
identify the actual receiver of an executed call. Dynamic edges therefore carry
`JVM_POSSIBLE_DISPATCH`, and the result retains `runtime_receiver=UNOBSERVED` and
`closed_world=false`.

### Existing product routes

- `GraphService` impact and diff requests use the additional relationships.
  Exact JVM descriptors remain available when source-symbol mapping is
  ambiguous. A hierarchy change invalidates dependent semantic fingerprints
  even when the caller's bytecode has not changed. Removed relationships retain
  separately identified base-revision callers and tests.
- The existing hierarchy action adds a scoped `compiler_hierarchy` projection
  with source-bound type, override and inherited-member relationships. Compiler
  output is budgeted before source rows are paged, so the cursor never advances
  past rows removed merely to fit that projection.
- The existing affected-test route preserves possible-dispatch confidence,
  bounded per-hop relationships, receiver uncertainty and the compiler artifact
  receipt. A selected test remains a candidate: full validation and required CI
  remain required, and no test is marked executed by graph traversal.
- Schema-1 artifacts retain their previous direct-impact behavior. A hierarchy
  request against one explicitly reports `HIERARCHY_METADATA_UNAVAILABLE`.
  Comparisons without two hierarchy-capable artifacts report the missing
  hierarchy comparison rather than inventing equivalence.

### Provenance, visibility and bounds

The existing qualified workflow, repository, commit/tree, run/attempt, artifact
digest and source-blob checks remain in the load path. Responses now retain the
artifact SHA-256, analyzed commit and tree alongside their run identity. Cache
reuse remains bound to the current authorized manifest. Account or principal
revocation during compiler retrieval prevents publication of the result.

A missing or hidden class interrupts a hierarchy path. Visible descendants
cannot use a hidden intermediate class to acquire a relationship. The output
retains coverage and omission reasons, including when an empty result follows
an unavailable path or a search bound. Truncation retains source identity and
compiler confidence, including the minimum-budget fallback.

Class metadata is bounded at 100,000 classes and 200,000 parent links; invocation
metadata is bounded at 1,200,000 rows. One query has 100,000 metadata steps,
2,500 receiver/type exploration entries and 128 possible targets per invocation
resolution. Existing method, source, archive, decoded-index and impact traversal
bounds remain in force. Cycles, duplicate identities, malformed descriptors,
incompatible parent kinds and invalid access/invocation fields fail closed.

## Observed validation

The real compiler fixture used JDK `21.0.13.1`, Kotlin compiler/standard library
`2.4.20`, and unshaded ASM `9.7.1`. ASM was retrieved from its
[Maven Central artifact](https://repo.maven.apache.org/maven2/org/ow2/asm/asm/9.7.1/asm-9.7.1.jar)
and verified against the publisher's
[SHA-256](https://repo.maven.apache.org/maven2/org/ow2/asm/asm/9.7.1/asm-9.7.1.jar.sha256):
`8cadd43ac5eb6d09de05faecca38b917a040bb9139c7edeb4cc81c740b713281`.
The fixture now chooses its explicit compiler and compatible dependencies, so
an unrelated fat jar cannot silently supply an older compiler.

- `scripts/tests/test_jvm_call_index.py`: **6 passed, no skips**. Real `javac`
  and Kotlin compiler outputs exercise overloads, Java/Kotlin overrides,
  inherited interface implementations, defaults, generic bridges, private,
  static and `super` boundaries, package-access rules, hidden intermediates and
  a superclass change with unchanged Kotlin caller bytecode.
- `gateway/tests/test_gateway_jvm_impact.py`: **22 passed**. The suite covers
  schema compatibility, exact artifact provenance, source visibility, malformed
  hierarchy rejection, old/new relationship impact, query limits, complete
  source paging, bounded output and revocation during retrieval.
- `gateway/tests/test_gateway_graph_hierarchy.py`: **12 passed**.
- `gateway/tests/test_gateway_v14_code_graph.py`: **56 passed**.
- `gateway/tests/test_gateway_affected_tests.py`: **8 passed**.
- `git diff --check`: clean.

The four Gateway suites were also executed together: **98 passed**. That total
is the same population as the four rows above, not additional evidence cases.

## Requirement mapping and remaining limits

This batch adds executable compiler-backed implementation for O03 and O07
through the existing hierarchy, impact, diff and affected-test product paths.
It does not establish runtime dispatch, test execution, full application
compilation or physical Android/Windows qualification.

Coverage remains the compiled debug main and unit-test variants represented by
the qualified artifact. External classes, ambiguous default-method resolution,
reflection, invokedynamic, inlining, omitted source mappings and uncompiled
variants can leave relationships unresolved. Query limits remain explicit.
No mandatory end-to-end scenario or release gate is promoted by these host
fixture results.
