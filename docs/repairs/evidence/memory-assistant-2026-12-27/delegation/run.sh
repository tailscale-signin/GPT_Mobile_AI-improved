#!/usr/bin/env bash
# Run from the repository root with DEPS pointing to the pinned JVM jars.
set -euo pipefail
: "${DEPS:?Set DEPS to the directory holding the jars in the receipt}"
proof=$(mktemp -d)
trap 'rm -rf "$proof"' EXIT
main=app/src/main/kotlin/dev/chungjungsoo/gptmobile/data
test=app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/delegation
{
    printf 'package dev.chungjungsoo.gptmobile.data.delegation\nimport kotlinx.serialization.Serializable\nclass DelegationTemplate {\n'
    grep '^    @Serializable enum class Role ' "$main/delegation/DelegationTemplate.kt"
    echo '}'
} > "$proof/TemplateRole.kt"
{
    printf 'package dev.chungjungsoo.gptmobile.data.research\nimport java.security.MessageDigest\n'
    grep '^fun researchHash(text: String): String =' "$main/research/ResearchEvidence.kt"
} > "$proof/ResearchHash.kt"
jars=("$DEPS"/{annotations,kotlin-compiler-embeddable,kotlin-reflect,kotlin-serialization-compiler-plugin-embeddable,kotlin-script-runtime,kotlin-stdlib,kotlinx-coroutines-core-jvm,kotlinx-serialization-core-jvm,kotlinx-serialization-json-jvm,hamcrest-core,junit}.jar)
cp=$(IFS=:; echo "${jars[*]}")
java -XX:TieredStopAtLevel=1 -XX:ActiveProcessorCount=2 -Xmx480m -cp "$cp" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
    -no-stdlib -no-reflect -jvm-target 21 -cp "$cp" -Xplugin="$DEPS/kotlin-serialization-compiler-plugin-embeddable.jar" \
    -d "$proof/tests.jar" "$main"/delegation/{DelegationStepContract,DelegationPlan}.kt \
    "$proof"/{TemplateRole,ResearchHash}.kt "$test/DelegationStepContractTest.kt"
java -cp "$proof/tests.jar:$cp" org.junit.runner.JUnitCore dev.chungjungsoo.gptmobile.data.delegation.DelegationStepContractTest
