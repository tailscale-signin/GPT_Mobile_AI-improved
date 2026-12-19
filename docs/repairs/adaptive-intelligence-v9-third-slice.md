# Adaptive Intelligence Engine 9.0 — third implementation slice

Base: `56bd09c8a026b14a3054bc6de9de689e7e95636a`.

- Preserve at least one usable observation when review capacity is one; reserve evidence capacity under failure floods and cap limitation receipts at two.
- Count short numerical tokens in novelty selection; URL text cannot contribute to excerpt relevance.
- Do not treat a sentence cut by the bounded scan as complete evidence; remove the preceding claim when its correction is cut, and avoid an unqualified prefix fallback in this case.
- Add focused JUnit regressions; regenerate the source association inventory using its canonical format and verify its original digest before modifying it.

These changes improve bounded PRO evidence selection and compression. They do not establish factual correctness, complete the 150-item roadmap, or qualify Android/live-provider execution. JUnit execution is pending CI.
