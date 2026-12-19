# Closed public metadata recovery

This evidence supports 360 exact inventory-path, field, and public-value
declarations. It does not authorize hexadecimal strings, checksum-shaped fields,
whole files, or source trees. The scanner integration remains responsible for
matching only the verified declaration and for detecting adjacent credentials.

## Verification contract

`scripts/recovery_public_declarations.py` pins the complete registry bytes. Each
call verifies the portable artifact bytes, immutable Git blob identities, exact
recorded object sizes, inventory JSON pointers, original property lines, and the
independent derivation of the declared value. Missing or changed evidence aborts
the entire call. It does not return a partial set of allowances.

The closed registry contains 133 proof records and 180 Git objects. An object is
limited to its recorded size and an absolute 4 MiB ceiling; the complete object
catalog has a 96 MiB ceiling. An ordinary Git reader can retain its default
2 MiB limit and use `object_limits(root)` only for the exact identities registered
here. The historical inventory witnesses exceed 2 MiB in some cases; no arbitrary
object receives a larger limit.

The APIs are:

```python
object_limits(root)                    # {exact_blob_identity: exact_byte_count}
verified_declarations(root, read_object)
history_fixture_objects(root, read_object)
```

`read_object(identity, "blob")` returns bytes. The module independently verifies
their Git object identity. `history_fixture_objects` returns the verified byte
closure for an isolated Git fixture. `FIXTURE_INPUTS` lists the module and the
three local runtime files required in that fixture.

Each verified declaration is a dictionary containing `id`, `inventory`, `field`,
`value`, `syntax`, `exact`, `exact_lines`, `witnesses`, and `provenance`. JSON values
are strings. The single `python-assignment` value is a canonical JSON string of
the 18 artifact names; its `exact_lines` contain the original complete Python
assignment. There are 378 distinct original line variants across 360 declaration
tuples. The module returns exact original lines and does not create scanner
patterns.

## Independent preimages

- **Source metadata:** SHA-256 is recomputed from an immutable source blob, or
  the Git blob identity itself is verified for a Git-object inventory. Exact
  source-byte equality does not establish the success of a historical test or
  device execution.
- **Dependency checksums:** the exact retained JAR bytes are decoded and hashed,
  then compared with the artifact's SHA-256 pin in an immutable Gradle
  verification manifest. The public artifact-name assignment separately binds
  all 18 names to that manifest and its published source witness.
- **External headers:** the three complete ONNX Runtime headers are retained
  byte-for-byte in deterministic gzip/hex form. Original header notices remain
  intact; the Microsoft MIT notice is also retained separately. Publisher URLs
  and the previous download provenance are recorded with the bytes. CI performs
  no network fetch.
- **Phoneme metadata:** the full eight production frontend owners and six
  resources were checked against the original receipt, together with its
  integration producer. A focused host execution captured all 24 public numeric
  preimages. CI rebuilds their little-endian signed 64-bit token/stress byte
  sequence, verifies the public text digest and chunk/token counts, and compares
  the resulting checksum with the original receipt. It requires no speech
  model, audio inference, or physical device.
- **Routing metadata:** two requirement values are recomputed from the public
  task recipe and the immutable producer/canonical-encoding owners. The opaque
  failure identity beside those requirements has no proven generating formula.

The gzip decoder admits only the exact recorded compressed and decoded sizes,
one complete member, and the recorded digest. Extra members, trailing bytes,
malformed hex, and excessive expansion fail verification.

## Explicit exclusions

Architecture pair `AP035` remains unresolved. Its field is
`gateway/v14/repository_provider_access.py` in
`docs/architecture/gateway-20-intelligence-10.json`; the required historical
source preimage is unavailable. Other verified versions of the same source
path do not authorize this pair.

The static failure identity at `/runs/0/failures/0/key` in
`scripts/tests/fixtures/github-engineering-failure-replay.json` remains
unresolved. The two neighboring requirement recipes do not authorize it.

Both exact excluded tuples are read from immutable inventory witnesses and are
explicitly checked against the returned declaration set. Neither value is
published as an allowed declaration.

## Evidence files

`registry.json` is the closed runtime catalog. `portable-preimages.json` retains
the three JAR archives and three complete headers. `phoneme-recipes.json` retains
all 24 public numeric recipes and their immutable source/resource bindings.
`coverage.json` preserves the original provenance groups from the 413 evidence,
1,613 verified architecture, and 50 other proven finding identities; repeated
history occurrences are not independent declarations.

`FrontendPreimageCapture.kt.txt` is an archival copy of the executed helper, named
`PublicPhonemeProof.kt` during compilation. Its bytes match `helper_sha256` in
`frontend-capture-receipt.json`. The text suffix prevents general Kotlin source
discovery from treating the archival helper as application source. The captured
run verified all 24 cases. It made no live-model, Android, audio, or device claim.

The independent published-ref qualification found all 180 selected witness
objects reachable in the frozen 1,045-ref CI inventory. The sole initial
local-only assignment witness was replaced with an identical original line in
the published source. No CI checkout needs access to a private object store.

## Licenses and provenance

The retained headers keep their original copyright/license comments unchanged.
See `ONNX-RUNTIME-NOTICE.txt`. The unchanged SLF4J archive's own license is also
extracted as `SLF4J-LICENSE.txt`. Separate text notices use LF line endings and
one final newline; the retained archives and header bytes are unchanged. MockK and Kotlin use the Apache License 2.0;
`APACHE-2.0.txt` retains that license text from the repository's existing third
party notices. Component and publisher references are in
`DEPENDENCY-NOTICES.md`. This material is verification evidence and is not added
to application runtime dependencies.
