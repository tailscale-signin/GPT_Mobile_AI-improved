# Adaptive Intelligence Engine 9.0 — fourth implementation slice

Base: `cd6c8e42303fb97701a1214e556ea225f8e012cb`.

- Add one compact PRO research review retry after an explicitly completed output-limit failure. Preserve the original candidate and evidence digests and the existing owner, time, advisory-call and physical admission limits.
- Persist the failed stage without partial output, with a closed rejection code; bind the compact check to the original failed stage and its subsequent corrections. An uncertain checkpoint, content filter, tool call or nonterminal response cannot authorize a retry.
- Restore successful or failed compact stages without redispatch; never permit more than one compact review per accepted workflow.
- Add three JUnit regression cases covering successful retry and restoration, filtering/nonterminal failure, and repeated truncation. Update source inventory and feature-map blob identities.

The Android JUnit suite and live provider benchmarks are not executed in this implementation session. The complete 150-item roadmap remains outstanding.
