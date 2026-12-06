# Writer eligibility, economy and quorum qualification

`run.py` compiles the complete current election, economy, writer policy,
preflight, presentation and quorum helpers, provider capacity/output policies,
`ReasoningCapabilityRepository`, `ModelPrice` and token-cost arithmetic. Its
receipt records whole files, exact source slices and declared ports separately.

The run has **22 passing JUnit cases**: economy 5, election 5, presentation 3,
preflight 4, quorum 4, and one additional host preflight-boundary case. That last
case overlaps the repository preflight assertions; it is not an independent
Android integration result.

Android annotations, Free-provider catalog/network operations, gateway epochs
and local-model network metadata have explicit ports. Injected probes exercise
the real reasoning-capability check and cache. Policy acceptance, request
constraints, profile-revision hashing and writer observation declarations/getters
use exact source slices. Observation mutation methods, Room transactions, complete
Planner integration, actual provider availability and Android execution are not
qualified by this harness.

The economy helper prices only otherwise tied delivery candidates with fresh
final-delivery observations and current model-exact configured prices. The
explicit primary and missing/stale evidence remain ordering barriers. Prices are
reservation estimates; these tests do not establish billed cost, semantic answer
quality or a universal model optimizer. `deliveryUpdatedAt` is separate from
route-health freshness, so later usage/failure metadata cannot make old delivery
evidence current.

```sh
python docs/repairs/evidence/intelligence-engine-8-2026-12-06/writers/run.py --repo . --deps /path/to/kotlin-host-dependencies --coroutines-test /path/to/kotlinx-coroutines-test-jvm-1.11.0.jar --out /tmp/combined-writers
```

The dependency directory needs Kotlin 2.4.20, its serialization compiler plugin,
kotlinx-serialization 1.11.0, kotlinx-coroutines 1.11.0, JUnit 4.13.2 and their
runtime/compiler dependencies. Compiler output, JARs and copied source slices
are written outside this evidence directory. The checked-in receipt/logs contain
no dependency binaries.
