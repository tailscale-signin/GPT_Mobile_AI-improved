#!/usr/bin/env python3
"""Exercise exact public declarations with the actual pinned history scanner.

Invoked after scanner selection by scan_secret_history.sh. Temporary Git fixtures
contain generated test values; only classifications and counts leave this check.
"""
import argparse
import ast
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import re
import struct
import subprocess
import tempfile
from xml.etree import ElementTree
import zipfile

_architecture_spec = importlib.util.spec_from_file_location(
    "architecture_public_pins", Path(__file__).resolve().with_name("architecture_public_pins.py"))
_architecture_pins = importlib.util.module_from_spec(_architecture_spec)
_architecture_spec.loader.exec_module(_architecture_pins)
retained_architecture_declaration_cases = _architecture_pins.declaration_cases

_recovery_spec = importlib.util.spec_from_file_location(
    "recovery_public_declarations", Path(__file__).resolve().with_name("recovery_public_declarations.py"))
_recovery_pins = importlib.util.module_from_spec(_recovery_spec)
_recovery_spec.loader.exec_module(_recovery_pins)
RECOVERY_FIXTURE_INPUTS = _recovery_pins.FIXTURE_INPUTS

# These immutable published inputs establish the role of five declarations in
# release 153. They are not a credential allowlist or current execution evidence.
RELEASE_153_PUBLIC_INPUTS = (
    ("crawler", "gateway/v14/crawler_contracts.py", "e3d01b5da3f211f083156850eda4c2df37bb8225", 14126),
    ("feature_map", "docs/architecture/feature-map.json", "4dd38e3cb3d3c7ed85e66396458dbc72c6d99715", 524185),
    ("failure_fixture", "scripts/tests/fixtures/github-engineering-failure-replay.json",
     "5d90c25913c12e38dae332075571885d48010e7d", 1247),
    ("failure_reader", "scripts/github_routing_replay.py", "a8c85d11fc4f7a723c0489e9c645a28cf15bb23f", 17235),
    ("archive", "docs/architecture/gateway-20-intelligence-10.json",
     "e227a61dd6614c2a80c2a404bef85c96f34a2e62", 2926941),
    ("receipt", "docs/repairs/evidence/gateway20-bottom-up-2026-12-12/host-01.json",
     "da5d57568c5ec1c248eda1bfc2f53d33a282e09a", 183536),
    ("receipt_runner", "scripts/validation/qualify_gateway_host_evidence.py",
     "7425910eca5dce0c41d48c6f52f07154c6536343", 11023),
)
RELEASE_153_OBJECT_SIZES = {identity: size for _name, _path, identity, size in RELEASE_153_PUBLIC_INPUTS}

DECEMBER_14_MOCKK_ARTIFACT = "mockk-agent-api-jvm-1.14.11.jar"
DECEMBER_14_SLF4J_1_ARTIFACT = "slf4j-api-1.7.30.jar"
DECEMBER_14_SLF4J_2_ARTIFACT = "slf4j-api-2.0.19.jar"
DECEMBER_14_SOURCE_BLOB = "ec002a3fad84190034e0f9031659c8874e81929a"
# Frozen public declarations from the 84 fully redacted December 14 history findings.
# These Git objects prove their metadata roles; they do not requalify historical runs.
DECEMBER_14_DEPENDENCY_INPUTS = (('docs/repairs/evidence/diagnostic-intelligence-2026-12-14-1435/capability-intelligence/receipt.json',
  'd12686b591c985984cfc84f46f9185a9d7b5ae3e',
  (DECEMBER_14_SLF4J_2_ARTIFACT,)),
 ('docs/repairs/evidence/diagnostic-intelligence-2026-12-14-1435/diagnostic-processing/receipt.json',
  '64539619a6b89a6ccc14cd8c2866fbdf8616d2dc',
  (DECEMBER_14_SLF4J_2_ARTIFACT,)),
 ('docs/repairs/evidence/diagnostic-intelligence-2026-12-14-1435/mcp-sdk/receipt.json',
  '0c1a70df95bc9acba591d3c4e38f26a74efb7708',
  (DECEMBER_14_SLF4J_2_ARTIFACT,)),
 ('docs/repairs/evidence/diagnostic-intelligence-2026-12-14-1435/research-evidence-prerequisite/dependency-verification.json',
  'b275fc16d34a69b3015f90cd9630d0149483011b',
  (DECEMBER_14_MOCKK_ARTIFACT,)),
 ('docs/repairs/evidence/diagnostic-routing-2026-12-14/gateway-delivery-receipt.json',
  'adf630ad45a489c72bf0572a0a824a5e893fc241',
  (DECEMBER_14_MOCKK_ARTIFACT,)),
 ('docs/repairs/evidence/diagnostic-routing-combined-2026-12-14/gateway-delivery-receipt.json',
  '44399492f28a524c9e00f9704915a4f2e0f42b2d',
  (DECEMBER_14_MOCKK_ARTIFACT,)),
 ('docs/repairs/evidence/diagnostic-routing-combined-2026-12-14/pre-research-gateway-delivery-receipt.json',
  '3fa6f30a57349c942531face3ac4a4d3dc6dfefb',
  (DECEMBER_14_MOCKK_ARTIFACT,)),
 ('docs/repairs/evidence/diagnostic-routing-combined-2026-12-14/pre-research-search-receipt.json',
  '9e7ba5ce0bd3dc34bca4ae4e6080625083d4aea7',
  (DECEMBER_14_MOCKK_ARTIFACT,)),
 ('docs/repairs/evidence/diagnostic-routing-combined-2026-12-14/search-receipt.json',
  'b4af07f551246d7653d0ae1346616f3bbd93dd81',
  (DECEMBER_14_MOCKK_ARTIFACT,)),
 ('docs/repairs/evidence/execution-intelligence-2026-12-14/capability-intelligence-integrated/receipt.json',
  'ef3dbefc879dd3f68c73b324728f0043e99e00b0',
  (DECEMBER_14_SLF4J_2_ARTIFACT,)),
 ('docs/repairs/evidence/execution-intelligence-2026-12-14/ci-log-final/receipt.json',
  '49bccba8ffec474920cf43237b8c21df6fd618d8',
  (DECEMBER_14_SLF4J_2_ARTIFACT,)),
 ('docs/repairs/evidence/execution-intelligence-2026-12-14/ci-log-integrated/receipt.json',
  '4af7683ea3ac3bf64b0b886fceb1a861691dbd1e',
  (DECEMBER_14_SLF4J_2_ARTIFACT,)),
 ('docs/repairs/evidence/execution-intelligence-2026-12-14/diagnostic-processing-final/receipt.json',
  '0031a31d78058610bd88d9b33c58bf84d926a1d3',
  (DECEMBER_14_SLF4J_2_ARTIFACT,)),
 ('docs/repairs/evidence/execution-intelligence-2026-12-14/incident-revision-final/receipt.json',
  '48e7fd8858d4e4a92748ce3c29382cfde35a4ab9',
  (DECEMBER_14_MOCKK_ARTIFACT, DECEMBER_14_SLF4J_1_ARTIFACT, DECEMBER_14_SLF4J_2_ARTIFACT)),
 ('docs/repairs/evidence/execution-intelligence-2026-12-14/retrieval-attachment/receipt.json',
  '18a299014f1653179241cf3cc3bd90e9b7e1a1fa',
  (DECEMBER_14_MOCKK_ARTIFACT,)),
 ('docs/repairs/evidence/execution-intelligence-2026-12-14/search-transport-final/receipt.json',
  '747797b413f98fc81713a91187811f2383a237bd',
  (DECEMBER_14_SLF4J_2_ARTIFACT,)),
 ('docs/repairs/evidence/open-issues-3755-3814-2026-12-14/budget-validation/gateway-baseline/receipt.json',
  '59f65f7210371ad997f9256889626f17c66f47ef',
  (DECEMBER_14_MOCKK_ARTIFACT,)),
 ('docs/repairs/evidence/open-issues-3755-3814-2026-12-14/final-dispatch/receipt.json',
  '85a88b6125630555c387fa6f6c5443a2890d701d',
  (DECEMBER_14_MOCKK_ARTIFACT,)),
 ('docs/repairs/evidence/open-issues-3755-3814-2026-12-14/source-dispatch-tests/receipt.json',
  '406e555c22cc813a13db9e80ce266da012f054f0',
  (DECEMBER_14_MOCKK_ARTIFACT,)),
 ('docs/repairs/evidence/open-issues-3755-3814-2026-12-14/source-retrieval-tests/receipt.json',
  'cdcae731bdaad3a23949cfa0dfd5da48f4dd5bdf',
  (DECEMBER_14_MOCKK_ARTIFACT,)),
 ('docs/repairs/evidence/search-crawler-2026-12-14/answer-delivery-merged-7b.json',
  '2fbf9f24158ae28bafc75c6b34cad831bc336b1b',
  (DECEMBER_14_MOCKK_ARTIFACT,)),
 ('docs/repairs/evidence/search-crawler-2026-12-14/answer-delivery.json',
  '0638eff0a2db45f1fba3f3f8cdcd6bb038c1e4ec',
  (DECEMBER_14_MOCKK_ARTIFACT,)),
 ('docs/repairs/evidence/search-crawler-2026-12-14/app-search-dispatch.json',
  'ff4b62c7a65e3cdc2946540316b2153b8b061fbf',
  (DECEMBER_14_MOCKK_ARTIFACT,)),
 ('docs/repairs/evidence/search-crawler-2026-12-14/native-reader-http-merged-7b.json',
  'bd3ed2f3795ad1f194fc8cbec262dcac3375cd46',
  (DECEMBER_14_SLF4J_2_ARTIFACT,)),
 ('docs/repairs/evidence/search-crawler-2026-12-14/native-reader-http.json',
  '5a240da6c3acb2e7b5c616c306a3ea42824da9cc',
  (DECEMBER_14_SLF4J_2_ARTIFACT,)),
 ('docs/repairs/evidence/search-crawler-2026-12-14/search-provider-policy-merged-7b.json',
  '627639614ed0b111d2f5aba79a6b110a468bab99',
  (DECEMBER_14_SLF4J_2_ARTIFACT,)),
 ('docs/repairs/evidence/search-crawler-2026-12-14/search-provider-policy.json',
  'baa6f4f8e46a7c50a324cd446066fc8c822afaa0',
  (DECEMBER_14_SLF4J_2_ARTIFACT,)),
 ('docs/repairs/evidence/ux-enhancements-2026-12-14/ci-followup/composer-host-current/receipt.json',
  '02b9aa1ef675c1b693b109a9d33cf4110da1da9e',
  (DECEMBER_14_MOCKK_ARTIFACT,)),
 ('docs/repairs/evidence/ux-enhancements-2026-12-14/composer-host/receipt.json',
  '59a223ac41ac973886faa0868d6165d3ce3c9c06',
  (DECEMBER_14_MOCKK_ARTIFACT,)),
 ('docs/repairs/ux-composer-2026-12-14-host.json',
  '59a223ac41ac973886faa0868d6165d3ce3c9c06',
  (DECEMBER_14_MOCKK_ARTIFACT,)))
DECEMBER_14_CLASS_INPUTS = (('docs/repairs/evidence/diagnostic-intelligence-2026-12-14-1435/research-backup/receipt.json',
  'c5f34dc669a1dad4b570ab6f2b5a598262dea483',
  '175d61446ceecb015021ab338d132cc1e06930bf'),
 ('docs/repairs/evidence/research-intelligence-2026-12-14/backup-host/receipt.json',
  '4c0575632615bbf8a3569c48f7bd3c24be9ca097',
  'ff00327bc9395d9d4849ba61873216b188cbcfdb'))
DECEMBER_14_CLASS_FIELDS = ('dev/chungjungsoo/gptmobile/data/agent/SavedEvidenceAccessDenied.class',
 'dev/chungjungsoo/gptmobile/data/agent/SavedEvidenceAccessDeniedKt.class',
 'dev/chungjungsoo/gptmobile/data/context/TextTokenEstimate.class',
 'dev/chungjungsoo/gptmobile/data/research/ResearchStageTrace$Key.class')
DECEMBER_14_SOURCE_INPUT = ('docs/architecture/feature-map.json',
 '8853374755cfc76694138b5600eb719ca3509b7e',
 'app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/gateway/GatewayAPIImpl.kt',
 DECEMBER_14_SOURCE_BLOB)
DECEMBER_14_DRIVER_INPUT = ('scripts/validation/gateway_answer_delivery_host.py', '8c4821fcf49a2583b019222b2c391db34afbff08')

ROOT = Path(__file__).resolve().parents[1]
VERSION = "8.30.1"
NATIVE_PATH = "local-kokoro-runtime/src/testHost/kokoro_native_profile_lifecycle.py"
EVIDENCE_PATH = "docs/repairs/evidence/speech-playback-reliability-2026-11-23/native-qnn.json"
CALIBRATION_PATH = "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceCpuCalibrationProtocol.kt"
MOCKK_EVIDENCE_PATH = "docs/repairs/evidence/speech-benchmark-1795470489503/combined-host-source-tests.json"
MOCKK_ARTIFACT = "mockk-agent-api-jvm-1.14.11.jar"
KOTLIN_API_ARTIFACT = "kotlin-build-tools-api-2.4.20.jar"
KOTLIN_API_EVIDENCE = (
    ("docs/repairs/evidence/diagnostic-intelligence-2026-12-05/host-root.json", "dependencies"),
    ("docs/repairs/evidence/diagnostic-intelligence-2026-12-05/memory-host/receipt.json", "tools_sha256"),
    ("docs/repairs/evidence/intelligence-completion-3414-2026-12-05/toolchain.json", "dependencies"),
    ("docs/repairs/evidence/intelligence-completion-3414-2026-12-05/source-recovery/fixed/receipt.json", "tool_sha256"),
    ("docs/repairs/evidence/intelligence-completion-3414-2026-12-05/source-recovery/negative-extraction/receipt.json", "tool_sha256"),
    ("docs/repairs/evidence/intelligence-completion-3414-2026-12-05/source-recovery/negative-focused/receipt.json", "tool_sha256"),
    ("docs/repairs/evidence/intelligence-completion-3414-2026-12-05/source-recovery/negative-reserve-binding/receipt.json", "tool_sha256"),
    ("docs/repairs/evidence/intelligence-completion-3414-2026-12-05/source-recovery/negative-reserve-head/receipt.json", "tool_sha256"),
    ("docs/repairs/evidence/pocket-full-repair-2026-12-06/github-projection-baseline-receipt.json", "jars"),
    ("docs/repairs/evidence/pocket-full-repair-2026-12-06/github-projection-current-receipt.json", "jars"),
    ("docs/repairs/evidence/pocket-full-repair-2026-12-06/recognition-baseline-receipt.json", "dependency_sha256"),
    ("docs/repairs/evidence/pocket-full-repair-2026-12-06/recognition-current-receipt.json", "dependency_sha256"),
    ("docs/repairs/evidence/pocket-full-repair-2026-12-06/tool-budget-current-receipt.json", "dependency_sha256"),
    ("docs/repairs/evidence/pocket-enhancement-2026-12-06/github-json-baseline-receipt.json", "dependencies"),
    ("docs/repairs/evidence/pocket-enhancement-2026-12-06/github-json-current-receipt.json", "dependencies"),
    ("docs/repairs/evidence/pocket-enhancement-2026-12-06/session-caption-baseline-receipt.json", "dependency_sha256"),
    ("docs/repairs/evidence/pocket-enhancement-2026-12-06/session-caption-current-receipt.json", "dependency_sha256"),
    ("docs/repairs/evidence/pocket-enhancement-2026-12-06/session-caption-plugin-baseline-receipt.json", "dependency_sha256"),
)
COMPOSE_EVIDENCE_PATH = "docs/repairs/privacy-lifecycle-disposal-idle-2026-11-24-task.json"
PRONUNCIATION_EVIDENCE_PATH = "docs/repairs/evidence/voice-pronunciation-vocabulary/independent-review-reconstructed.json"
HISTORY_OUTER_EVIDENCE_PATH = "docs/repairs/evidence/secret-history-finding-evidence/outer.stdout.log"
HISTORY_OUTER_FIRST_LINE_SHA256 = "db9b4401caf992c261ab1e9fc649b3cdf6533602fa81151fdfa83f6021c7dd45"
HISTORY_OUTER_FILE_SHA256 = "239d494e49bd476ad148e2be462a2a0a0e3a857372dcafe7904c02b6f68e42e6"
# These immutable public source digests are verified in the repair ledger.
# Keep path and digest separate so the control source is not a secret-like map.
PUBLIC_WRAPPER_DECLARATIONS = (
    ("wrapper_e855", "docs/repairs/diagnostic-93d824fd-secret-history-integrity-2026-11-24-task.json",
     "f19efdac6e205f9ecfb69e9c957c65d79b46e38d741eace05cc3c1200a3836ce"),
    ("wrapper_e406_before", "docs/repairs/secret-history-integrity-ci-2026-11-24-task.json",
     "f19efdac6e205f9ecfb69e9c957c65d79b46e38d741eace05cc3c1200a3836ce"),
    ("wrapper_e406_after", "docs/repairs/secret-history-integrity-ci-2026-11-24-task.json",
     "b3f807b708d932b6f0d2015afe69ee1ff5ec192a6086afbb9bc4f5e4f88b7f63"),
    ("wrapper_report_ledger", "docs/repairs/secret-history-finding-evidence-2026-11-24-task.json",
     "d3c62151d7cf40467999121e949ab5bdaf9195635b075b8d6b4d97b4f5744074"),
    ("wrapper_report_result", "docs/repairs/evidence/secret-history-finding-evidence/focused-result.json",
     "d3c62151d7cf40467999121e949ab5bdaf9195635b075b8d6b4d97b4f5744074"),
)
WAVEFORM_EVIDENCE_PATH = "docs/repairs/evidence/voice-cpu-gpu-npu-enhancements/single-cpu-waveform-validation.json"
ROUTING_FIXTURE_PATH = "scripts/tests/fixtures/github-routing-pr-2568.json"
PR_REPAIR_EVIDENCE_PATH = "docs/repairs/evidence/pr-2651-ci-followup-2026-12-05.json"
ADAPTIVE_CONTEXT_FIXTURE_PATH = "docs/repairs/adaptive-evidence-execution-fixture.json"
ADAPTIVE_CONTEXT_SOURCE_PATH = "gateway/v14/task_context.py"
ESTIMATE_SOURCE_PATH = ADAPTIVE_CONTEXT_SOURCE_PATH
ESTIMATE_GENERATOR_PATH = "gateway/benchmarks/large_pr_retrieval.py"
ESTIMATE_FIXTURE_PATH = ADAPTIVE_CONTEXT_FIXTURE_PATH
CONTEXT_ESTIMATE_SOURCE_PATH = "gateway/v14/task_context.py"
CONTEXT_ESTIMATE_BENCHMARK_PATH = "gateway/benchmarks/large_pr_retrieval.py"
CONTEXT_ESTIMATE_EVIDENCE_PATH = "docs/repairs/adaptive-evidence-execution-fixture.json"
MODEL_PACK_PATH = "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/KokoroModelPack.kt"
HISTORY_OPTIONS = "--all --full-history --diff-merges=first-parent --root"
POCKET_CATALOG_PATH = "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/PocketCompiledSpeechCatalog.kt"
POCKET_ALIGNMENT_EVIDENCE_PATH = "docs/audits/pocket-caption-alignment.json"
# Values remain in their original declarations and the fixed scanner policy.
# The repair receipt independently verifies their public source/artifact bytes.
POCKET_PUBLIC_DECLARATIONS = (
    ("pocket_public_revision", POCKET_CATALOG_PATH, "TOKENIZER_REVISION", "kotlin"),
    ("pocket_source_digest", POCKET_ALIGNMENT_EVIDENCE_PATH,
     "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/PocketCompiledTokenizer.kt", "json"),
    ("pocket_test_digest", POCKET_ALIGNMENT_EVIDENCE_PATH,
     "app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/voice/PocketCompiledTokenizerTest.kt", "json"),
    ("pocket_runtime_digest", POCKET_ALIGNMENT_EVIDENCE_PATH,
     "/workspace/scratch/d6788699ebc6/pocket-research/litert-api-2.4.1.jar", "json"),
    ("pocket_residency_digest", "docs/repairs/pocket-diagnostics-ci-review-2026-11-28.json",
     "modelKey", "json"),
    ("pocket_smoke_digest", "docs/repairs/pocket-caption-validation-2026-11-28.json",
     "scripts/run_mediapipe_android_smoke.sh", "json"),
)
POCKET_PROVENANCE_PATH = "docs/repairs/pocket-history-declaration-provenance-2026-11-28.json"
POCKET_TOKENIZER_PATH = "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/PocketCompiledTokenizer.kt"
POCKET_TOKENIZER_TEST_PATH = "app/src/test/kotlin/dev/chungjungsoo/gptmobile/data/voice/PocketCompiledTokenizerTest.kt"
POCKET_DIAGNOSTICS_PATH = "docs/repairs/pocket-diagnostics-ci-review-2026-11-28.json"
POCKET_OUTPUT_PATH = "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/KokoroVoiceOutput.kt"
POCKET_VALIDATION_PATH = "docs/repairs/pocket-caption-validation-2026-11-28.json"
POCKET_SMOKE_PATH = "scripts/run_mediapipe_android_smoke.sh"
POCKET_RUNTIME_PATH = "docs/audits/pocket-compiled-runtime.json"
POCKET_LICENSE_PATH = "docs/licenses/pocket-compiled.md"
POCKET_FIXTURE_PATH = "app/src/test/resources/pocket-compiled/tokenizer.model"
VERIFICATION_PATH = "gradle/verification-metadata.xml"
POCKET_HISTORICAL_PATHS = (
    POCKET_CATALOG_PATH, POCKET_ALIGNMENT_EVIDENCE_PATH, POCKET_TOKENIZER_PATH,
    POCKET_TOKENIZER_TEST_PATH, POCKET_DIAGNOSTICS_PATH, POCKET_OUTPUT_PATH,
    POCKET_VALIDATION_PATH, POCKET_SMOKE_PATH, POCKET_RUNTIME_PATH,
    POCKET_LICENSE_PATH, POCKET_FIXTURE_PATH, VERIFICATION_PATH,
)
POCKET_CLASSPATH_LABEL = "/workspace/scratch/d6788699ebc6/pocket-research/litert-api-2.4.1.jar"
RECOGNITION_CATALOG_PATH = "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoiceRecognitionModelCatalog.kt"
RECOGNITION_EVIDENCE_PATH = "docs/audits/voice-recognition-models.json"
RECOGNITION_PROVENANCE_PATH = "docs/audits/recognition-history-declaration-provenance.json"
RECOGNITION_HISTORICAL_BLOBS = (
    (RECOGNITION_CATALOG_PATH, "ebd65ad963db5ad202fd66b66e94e67dafd70e8e"),
    (RECOGNITION_EVIDENCE_PATH, "0cda07dbf4b934d112a91010193b1cce62a9beac"),
)
RECOGNITION_PUBLIC_DECLARATIONS = (
    ("zipformer_en_public_digest", "zipformerEn", "ZIPFORMER_EN", "zipformer-en",
     "csukuangfj/sherpa-onnx-streaming-zipformer-en-20M-2023-02-17"),
    ("zipformer_fr_public_digest", "zipformerFr", "ZIPFORMER_FR", "zipformer-fr",
     "shaojieli/sherpa-onnx-streaming-zipformer-fr-2023-04-14"),
)
REVIEWED_PROVENANCE_PATH = "docs/repairs/gateway-alignment-history-declaration-provenance-2026-11-28.json"
REVIEWED_HISTORICAL_BLOBS = (
    ("app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/PocketForcedAlignmentModelStore.kt", "95e41ef9af3c8bd5c808e594ccd1293630c89dd5"),
    ("docs/audits/pocket-multilingual-caption-integration.json", "3417c4d0ca25c3eee51c2dd878d81c15ebbb614e"),
    ("docs/repairs/evidence/gateway-job-observer-2026-11-28/capture-epoch-receipt.json", "623c8fe854e86caf3d1308dbcb28d417c4e7d95d"),
    ("app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/diagnostics/AppLogRecorder.kt", "253bcc0ebc9534b69b7e73896fb033a58aef5d6b"),
)


# Public phoneme evidence from implementation commit 35d7dc5d24267f711437a7f69d6d4256b9d5c221.
# The six preimages were independently reproduced with the pinned production frontend;
# these are phoneme IDs and stress flags, not authentication material. Each tuple is
# (name, receipt cases, public text, chunks of (IDs, stressed positions)). The Python
# proof reconstructs bytes without Kotlin, an ONNX model, or a network dependency.
PORTUGUESE_EVIDENCE_PATH = "docs/audits/portuguese-app-adapter-validation-2026-11-28.json"
PORTUGUESE_EVIDENCE_BLOB = "70adca47cd009219cb190b76441ad1ef7b6f0249"
PORTUGUESE_FRONTEND_BLOBS = (('scripts/validation/PortugueseAppAdapterHostIntegration.kt', 'ffccc96ec2fddbf08c07846ef0c78f5665c5a338'),
 ('app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/PortugueseSpeechFrontend.kt',
  'df158f891bd9b8ec535d8a7f1fa62033d9b65aaf'),
 ('app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/PortugueseSpeechText.kt',
  'e552ef91ab0de8b72920b22d7128fb7b295dc5ab'),
 ('app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/PortugueseSpeechPhonology.kt',
  '4e07c113e3fe3df60230f361427ab77bb667cde9'),
 ('app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/PortugueseSpeechLexicon.kt',
  '81b7297b5a04d84c51d51c8bbcc64c85792ba1b7'),
 ('app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/voice/VoicePortugueseProfile.kt',
  '546236ddd63de2dec26f8647cee6f0f8ecfbdbf5'))
PORTUGUESE_PHONEME_PREIMAGES = (
    (
        'mainland',
        ('mainland-male', 'mainland-female', 'mainland-male-speed150', 'mainland-male-speed075', 'sao-miguel-zero', 'terceira-control'),
        'Quero comer e passear, cantar e ver o mar.',
        (
            (
                (
                    1, 21, 40, 34, 45, 3, 21, 45, 29, 39, 34, 3, 38, 3, 17, 42, 25, 36, 41, 34,
                    5, 21, 49, 19, 41, 34, 3, 38, 3, 24, 39, 34, 3, 45, 3, 29, 41, 34, 6, 2,
                ),
                (2, 9, 18, 24, 30, 36),
            ),
        ),
    ),
    (
        'reset',
        ('reset-after-cancel',),
        'Olá.',
        (
            (
                (
                    1, 45, 32, 41, 6, 2,
                ),
                (3,),
            ),
        ),
    ),
    (
        'light',
        ('light-male', 'light-female'),
        'Quero comer e passear, cantar e ver o mar.',
        (
            (
                (
                    1, 21, 40, 34, 45, 3, 21, 45, 29, 39, 3, 38, 3, 17, 42, 25, 36, 41, 5, 21,
                    49, 19, 41, 34, 3, 38, 3, 24, 39, 34, 3, 45, 3, 29, 41, 34, 6, 2,
                ),
                (2, 9, 17, 22, 28, 34),
            ),
        ),
    ),
    (
        'expanded',
        ('expanded-male', 'expanded-female'),
        'Quero comer e passear, cantar e ver o mar.',
        (
            (
                (
                    1, 21, 40, 34, 45, 3, 21, 45, 29, 39, 3, 38, 3, 17, 42, 25, 36, 41, 5, 21,
                    49, 19, 41, 3, 38, 3, 24, 39, 3, 45, 3, 29, 41, 6, 2,
                ),
                (2, 9, 17, 22, 27, 32),
            ),
        ),
    ),
    (
        'unicode',
        ('unicode-numbers-male', 'unicode-numbers-female'),
        '🙂 Café às 10h30: 12,50 €.',
        (
            (
                (
                    1, 21, 42, 23, 40, 3, 41, 28, 3, 20, 40, 26, 3, 38, 3, 19, 34, 47, 19, 42,
                    10, 20, 44, 26, 46, 3, 39, 37, 34, 45, 26, 3, 38, 3, 25, 47, 21, 48, 19, 42,
                    3, 25, 48, 19, 38, 29, 45, 27, 6, 2,
                ),
                (4, 10, 17, 22, 26, 37, 42),
            ),
        ),
    ),
    (
        'long',
        ('multiple-model-chunks',),
        'Hoje vamos passear pelas Furnas e comer pão com queijo. Depois vamos visitar o jardim, ver as flores e conversar com os amigos. Amanhã podemos voltar ao mar e caminhar pela cidade.',
        (
            (
                (
                    1, 44, 28, 46, 3, 24, 42, 29, 45, 27, 3, 17, 42, 25, 36, 41, 3, 17, 46, 32,
                    42, 27, 3, 23, 45, 34, 30, 42, 26, 3, 38, 3, 21, 45, 29, 39, 3, 17, 52, 3,
                    21, 50, 3, 21, 42, 36, 28, 45, 6, 20, 46, 17, 44, 36, 28, 3, 24, 42, 29, 45,
                    28, 3, 24, 38, 26, 38, 19, 41, 3, 45, 3, 28, 42, 34, 20, 47, 5, 24, 39, 3,
                    42, 27, 3, 23, 32, 44, 34, 46, 26, 3, 38, 3, 21, 50, 24, 46, 34, 25, 41, 3,
                    21, 50, 3, 45, 26, 3, 42, 29, 38, 22, 45, 27, 6, 42, 29, 42, 31, 49, 3, 17,
                    45, 20, 39, 29, 45, 28, 2,
                ),
                (1, 6, 15, 24, 35, 38, 44, 52, 57, 67, 75, 78, 85, 98, 108, 117, 122),
            ),
            (
                (
                    1, 24, 45, 32, 19, 41, 3, 41, 37, 3, 29, 41, 3, 38, 3, 21, 42, 29, 38, 31,
                    41, 3, 17, 46, 32, 42, 3, 25, 38, 20, 41, 20, 46, 6, 2,
                ),
                (5, 11, 20, 30),
            ),
        ),
    ),
)

# Independently retrieved from Kyutai's pinned public Portuguese tokenizer URL:
# https://huggingface.co/kyutai/pocket-tts-without-voice-cloning/resolve/<revision>/languages/portuguese/tokenizer.json
# The optional byte-proof argument rechecks the 247,014 publisher bytes locally.
POCKET_PORTUGUESE_SCRIPT = "scripts/pocket_portuguese_voice.py"
POCKET_PORTUGUESE_SCRIPT_BLOB = "bd8b263b543e0cf176baa3a2eb558670e07d71b4"
PUBLIC_PORTUGUESE_REVISION = "4e1e0a3e611c51c0b4ed8174fc10f32a54644303"
PUBLIC_PORTUGUESE_DIGEST = "b33e269f7f042a763080d71ba087d74d2f6759674b238a723c028e436b1a25ab"
PUBLIC_PORTUGUESE_BYTES = 247_014
POCKET_FLOW_EVIDENCE_PATH = "docs/repairs/evidence/pocket-flow-and-voice-settings-2026-11-28/controls/english-factory-intake/manifest.json"
POCKET_FLOW_EVIDENCE_BLOB = "7c8d3a8e91130bb662b78caff13707c25aad852e"
POCKET_FLOW_BASELINE_COMMIT = "e6fabfb087b47e7bf0e0d426e3959d535e33d205"


def model_digest():
    tree = ast.parse((ROOT / NATIVE_PATH).read_text(encoding="utf-8"))
    pins = [ast.literal_eval(node.value) for node in ast.walk(tree)
            if isinstance(node, ast.Assign)
            and any(isinstance(target, ast.Name) and target.id == "model_pins" for target in node.targets)]
    if len(pins) != 1:
        raise ValueError("model_pin_contract")
    value = pins[0]["tokens.txt"]
    if not isinstance(value, str) or not re.fullmatch(r"[0-9a-f]{64}", value):
        raise ValueError("model_pin_contract")
    return value


def calibration_order_line():
    lines = (ROOT / CALIBRATION_PATH).read_text(encoding="utf-8").splitlines()
    declarations = [line for line in lines if re.match(r"\s*const val ORDER_KEY\s*=", line)]
    if len(declarations) != 1 or not re.fullmatch(r'[ \t]*const val ORDER_KEY = "[a-z0-9-]+"[ \t]*', declarations[0]):
        raise ValueError("calibration_preference_contract")
    return declarations[0]


def mockk_dependency_line():
    document = json.loads((ROOT / MOCKK_EVIDENCE_PATH).read_text(encoding="utf-8"))
    if not isinstance(document, dict) or not isinstance(document.get("dependencySha256"), dict):
        raise ValueError("mockk_dependency_pin_contract")
    digest = document["dependencySha256"].get(MOCKK_ARTIFACT)
    if not isinstance(digest, str) or not re.fullmatch(r"[0-9a-f]{64}", digest):
        raise ValueError("mockk_dependency_pin_contract")
    try:
        verification = ElementTree.parse(ROOT / "gradle/verification-metadata.xml")
    except ElementTree.ParseError:
        raise ValueError("mockk_dependency_pin_contract") from None
    pins = [pin.get("value")
            for component in verification.findall(".//{*}component")
            if (component.get("group"), component.get("name"), component.get("version")) ==
            ("io.mockk", "mockk-agent-api-jvm", "1.14.11")
            for artifact in component.findall("{*}artifact") if artifact.get("name") == MOCKK_ARTIFACT
            for pin in artifact.findall("{*}sha256")]
    if pins != [digest]:
        raise ValueError("mockk_dependency_pin_contract")
    return '    "' + MOCKK_ARTIFACT + '": "' + digest + '",'


def waveform_model_line(known_digest):
    document = json.loads((ROOT / WAVEFORM_EVIDENCE_PATH).read_text(encoding="utf-8"))
    if not isinstance(document, dict) or not isinstance(document.get("inputs"), dict):
        raise ValueError("waveform_model_pin_contract")
    pins = document["inputs"].get("sha256")
    if not isinstance(pins, dict) or pins.get("tokens.txt") != known_digest:
        raise ValueError("waveform_model_pin_contract")
    pack = (ROOT / MODEL_PACK_PATH).read_text(encoding="utf-8")
    pack_pins = re.findall(r'\bfile\(TOKENS,\s*\d[\d_]*,\s*"([0-9a-f]{64})"\s*\)', pack)
    if pack_pins != [known_digest]:
        raise ValueError("waveform_model_pin_contract")
    return '      "tokens.txt": "' + known_digest + '",'


def compose_dependency_line():
    document = json.loads((ROOT / COMPOSE_EVIDENCE_PATH).read_text(encoding="utf-8"))
    if not isinstance(document, dict) or not isinstance(document.get("sourceBasis"), dict):
        raise ValueError("compose_dependency_pin_contract")
    digest = document["sourceBasis"].get("apiArtifactSha256")
    if not isinstance(digest, str) or not re.fullmatch(r"[0-9a-f]{64}", digest):
        raise ValueError("compose_dependency_pin_contract")
    try:
        verification = ElementTree.parse(ROOT / "gradle/verification-metadata.xml")
    except ElementTree.ParseError:
        raise ValueError("compose_dependency_pin_contract") from None
    pins = [pin.get("value")
            for component in verification.findall(".//{*}component")
            if (component.get("group"), component.get("name"), component.get("version")) ==
            ("androidx.compose.ui", "ui-test-android", "1.12.1")
            for artifact in component.findall("{*}artifact") if artifact.get("name") == "ui-test.aar"
            for pin in artifact.findall("{*}sha256")]
    if pins != [digest]:
        raise ValueError("compose_dependency_pin_contract")
    return '    "apiArtifactSha256": "' + digest + '"'


def exact_declaration_cases(name, path, field, digest, alternate_digest):
    """Exercise every boundary of one exact path/field/value/whole-line pin."""
    exact = '  "' + field + '": "' + digest + '",'
    alternate = exact.replace(digest, alternate_digest)
    other_field = exact.replace('"' + field + '"', '"other_api_key"', 1)
    neighboring_key = '  "apiKey": "' + alternate_digest + '",'
    return [
        (name + "_exact", path, exact, 0),
        (name + "_different_value", path, alternate, 1),
        (name + "_different_path", path + ".other", exact, 1),
        (name + "_different_field", path, other_field, 1),
        (name + "_prefix_content", path, '"extra": true, ' + exact.lstrip(), 1),
        (name + "_trailing_content", path, exact + ' "extra": true,', 1),
        (name + "_secret_before", path, neighboring_key + "\n" + exact, 1),
        (name + "_secret_after", path, exact + "\n" + neighboring_key, 1, 3),
    ]


def kotlin_api_dependency_cases(alternate_digest):
    verification = ElementTree.parse(ROOT / VERIFICATION_PATH)
    pins = [pin.get("value") for component in verification.findall(".//{*}component")
            if (component.get("group"), component.get("name"), component.get("version")) ==
            ("org.jetbrains.kotlin", "kotlin-build-tools-api", "2.4.20")
            for artifact in component.findall("{*}artifact") if artifact.get("name") == KOTLIN_API_ARTIFACT
            for pin in artifact.findall("{*}sha256")]
    if len(pins) != 1 or not re.fullmatch(r"[0-9a-f]{64}", pins[0]):
        raise ValueError("kotlin_api_dependency_pin_contract")
    cases = []
    for index, (path, key) in enumerate(KOTLIN_API_EVIDENCE):
        if json.loads((ROOT / path).read_text())[key].get(KOTLIN_API_ARTIFACT) != pins[0]:
            raise ValueError("kotlin_api_dependency_receipt_mismatch")
        cases.extend(exact_declaration_cases("kotlin_api_" + str(index), path, KOTLIN_API_ARTIFACT, pins[0], alternate_digest))
    return cases


def adaptive_context_label_cases(alternate_digest):
    """Bind the non-secret fixture label to its literal production declaration."""
    label = "UTF8_BYTES_DIVIDED_BY_FOUR"
    tree = ast.parse((ROOT / ADAPTIVE_CONTEXT_SOURCE_PATH).read_text(encoding="utf-8"))
    functions = [node for node in tree.body if isinstance(node, ast.FunctionDef)
                 and node.name == "token_receipt"]
    if len(functions) != 1:
        raise ValueError("adaptive_context_source_function")
    declarations = []
    for node in ast.walk(functions[0]):
        if isinstance(node, ast.Dict):
            for key, value in zip(node.keys, node.values):
                if isinstance(key, ast.Constant) and key.value == "token_estimate_method":
                    declarations.append(ast.literal_eval(value))
    fixture = json.loads((ROOT / ADAPTIVE_CONTEXT_FIXTURE_PATH).read_text(encoding="utf-8"))
    if (declarations != [label]
            or fixture.get("schema") != "gateway.large-pr-retrieval-fixture.v1"
            or fixture.get("evidence_lane") != "SYNTHETIC_OFFLINE_FIXTURE"
            or fixture.get("network_calls") != 0 or fixture.get("model_calls") != 0
            or fixture["policies"]["pinned_symbol_context"]["token_estimate_method"] != label):
        raise ValueError("adaptive_context_label_provenance")
    return exact_declaration_cases(
        "adaptive_context_label", ADAPTIVE_CONTEXT_FIXTURE_PATH,
        "token_estimate_method", label, alternate_digest)


def reviewed_historical_inputs():
    """Keep the three reviewed declarations bound to published, immutable bytes."""
    proof = json.loads((ROOT / REVIEWED_PROVENANCE_PATH).read_text(encoding="utf-8"))
    if (proof["schemaVersion"] != 1 or proof["sourceBasis"] != "immutable_git_blobs"
            or proof["sourceCommit"] != "53a9bc65691f5ac69fd0e3f1bc8fb5dc4b93770a"):
        raise ValueError("reviewed_provenance_contract")
    rows = proof["historicalInputs"]
    if (len(rows) != len(REVIEWED_HISTORICAL_BLOBS)
            or {row["path"]: row["gitBlob"] for row in rows} != dict(REVIEWED_HISTORICAL_BLOBS)):
        raise ValueError("reviewed_provenance_paths")
    environment = isolated_environment()
    inputs = {}
    for row in rows:
        blob = row["gitBlob"]
        if quiet(["git", "cat-file", "-t", blob], ROOT, environment) != "blob":
            raise ValueError("reviewed_provenance_object_type")
        result = subprocess.run(["git", "cat-file", "blob", blob], cwd=ROOT,
                                env=environment, capture_output=True, timeout=10)
        raw = result.stdout
        if (result.returncode or len(raw) != row["bytes"]
                or hashlib.sha1(b"blob " + str(len(raw)).encode() + b"\0" + raw).hexdigest() != blob
                or hashlib.sha256(raw).hexdigest() != row["sha256"]):
            raise ValueError("reviewed_provenance_object_identity")
        inputs[row["path"]] = raw
    return inputs


def reviewed_declaration_cases(alternate_digest, alignment_tokens=None):
    proof = json.loads((ROOT / REVIEWED_PROVENANCE_PATH).read_text(encoding="utf-8"))
    inputs = reviewed_historical_inputs()
    model_path, audit_path, receipt_path, recorder_path = (row[0] for row in REVIEWED_HISTORICAL_BLOBS)
    artifact = proof["artifact"]
    publisher = "https://huggingface.co/clairemcw/omnilingual-asr-300M-ctc-v2-int8"
    revision, digest = artifact["revision"], artifact["sha256"]
    model = inputs[model_path].decode("utf-8")
    field = "validation/multilingual-alignment-research/omnilingual-v2-int8/tokens.txt"
    recorded = json.loads(inputs[audit_path])["real_kotlin_jni_queue"]["bound_inputs_sha256"][field]
    if (artifact["publisher"] != publisher or artifact["filename"] != "tokens.txt"
            or artifact["bytes"] != 90_630 or not re.fullmatch(r"[0-9a-f]{40}", revision)
            or not re.fullmatch(r"[0-9a-f]{64}", digest) or recorded != digest
            or artifact["publicUrl"] != publisher + "/resolve/" + revision + "/tokens.txt"
            or f'const val MODEL_REVISION = "{revision}"' not in model
            or publisher + "/resolve/$MODEL_REVISION/" not in model):
        raise ValueError("reviewed_public_artifact_contract")
    if alignment_tokens is not None:
        raw = alignment_tokens.read_bytes()
        if len(raw) != artifact["bytes"] or hashlib.sha256(raw).hexdigest() != digest:
            raise ValueError("reviewed_public_artifact_bytes")
    dependency = proof["recorderDependency"]
    commit = json.loads(inputs[receipt_path])["recorder_api_dependency"]
    methods = re.findall(r"(?ms)^    @Synchronized internal fun recordCapturedEvent\(.*?^    }\n",
                         inputs[recorder_path].decode("utf-8"))
    if (not re.fullmatch(r"[0-9a-f]{40}", commit) or dependency["revision"] != commit
            or dependency["verifiedObjectType"] != "commit" or dependency["methodMatchesPublishedSource"] is not True
            or len(methods) != 1 or hashlib.sha256(methods[0].encode()).hexdigest() != dependency["methodSha256"]):
        raise ValueError("reviewed_recorder_provenance_contract")
    cases = []
    declarations = (
        ("alignment_public_vocabulary", model_path, "TOKENS_SHA256", digest, "kotlin"),
        ("alignment_vocabulary_receipt", audit_path, field, digest, "json"),
        ("recorder_implementation_revision", receipt_path, "recorder_api_dependency", commit, "json"),
    )
    for name, path, field, value, syntax in declarations:
        prefix = (r'\s*const val ' + re.escape(field) + r' = "' if syntax == "kotlin"
                  else r'\s*"' + re.escape(field) + r'": "')
        pattern = prefix + re.escape(value) + r'",?\s*'
        lines = [line for line in inputs[path].decode("utf-8").splitlines() if re.fullmatch(pattern, line)]
        if len(lines) != 1:
            raise ValueError("reviewed_declaration_contract")
        exact = lines[0]
        neighboring_key = '  "apiKey": "' + alternate_digest + '",'
        cases.extend([
            (name + "_exact", path, exact, 0),
            (name + "_different_value", path, exact.replace(value, alternate_digest[:len(value)], 1), 1),
            (name + "_different_path", path + ".other", exact, 1),
            (name + "_different_field", path, exact.replace(field, "other_api_key", 1), 1),
            (name + "_prefix_content", path, '"extra": true, ' + exact.lstrip(), 1),
            (name + "_trailing_content", path, exact + ' "extra": true,', 1),
            (name + "_secret_before", path, neighboring_key + "\n" + exact, 1),
            (name + "_secret_after", path, exact + "\n" + neighboring_key, 1, 3),
        ])
    return cases


def pocket_historical_inputs():
    """Read exact public source blobs, independent of subsequent worktree edits."""
    proof = json.loads((ROOT / POCKET_PROVENANCE_PATH).read_text(encoding="utf-8"))
    if proof["schemaVersion"] != 1 or proof["sourceCommit"] != "fc0f9c62dfb9e86b36c2647d39cb5040c12b1748":
        raise ValueError("pocket_provenance_contract")
    rows = proof["historicalInputs"]
    if len(rows) != len(POCKET_HISTORICAL_PATHS) or {row["path"] for row in rows} != set(POCKET_HISTORICAL_PATHS):
        raise ValueError("pocket_provenance_paths")
    environment = isolated_environment()
    inputs = {}
    for row in rows:
        blob = row["gitBlob"]
        if not isinstance(blob, str) or not re.fullmatch(r"[0-9a-f]{40}", blob):
            raise ValueError("pocket_provenance_object")
        if quiet(["git", "cat-file", "-t", blob], ROOT, environment) != "blob":
            raise ValueError("pocket_provenance_object_type")
        result = subprocess.run(["git", "cat-file", "blob", blob], cwd=ROOT,
                                env=environment, capture_output=True, timeout=10)
        if result.returncode:
            raise ValueError("pocket_provenance_object_unavailable")
        raw = result.stdout
        identity = hashlib.sha1(b"blob " + str(len(raw)).encode() + b"\0" + raw).hexdigest()
        if identity != blob:
            raise ValueError("pocket_provenance_object_identity")
        inputs[row["path"]] = raw
    return inputs


def pocket_history_fixture_inputs():
    # The synthetic integrity repository recreates the same immutable blob IDs
    # by committing these bytes. Keep its current Gradle metadata for the older
    # controls and retain the historical copy at one fixed fixture-only path.
    inputs = pocket_historical_inputs()
    inputs["history-proof/pocket-verification-metadata.xml"] = inputs.pop(VERIFICATION_PATH)
    return inputs


def verified_pocket_historical_inputs(litert_api_aar=None):
    proof = json.loads((ROOT / POCKET_PROVENANCE_PATH).read_text(encoding="utf-8"))
    inputs = pocket_historical_inputs()
    caption = json.loads(inputs[POCKET_ALIGNMENT_EVIDENCE_PATH])
    validation = json.loads(inputs[POCKET_VALIDATION_PATH])
    diagnostics = json.loads(inputs[POCKET_DIAGNOSTICS_PATH])
    catalog = inputs[POCKET_CATALOG_PATH].decode("utf-8")
    license_text = inputs[POCKET_LICENSE_PATH].decode("utf-8")
    tokenizer = proof["tokenizer"]
    revision = tokenizer["revision"]
    exact = '    const val TOKENIZER_REVISION = "' + revision + '"'
    if (not re.fullmatch(r"[0-9a-f]{40}", revision) or catalog.splitlines().count(exact) != 1
            or tokenizer["publisherCommit"] !=
            "https://huggingface.co/kyutai/pocket-tts-without-voice-cloning/commit/" + revision
            or "/tree/" + revision not in license_text
            or len(inputs[POCKET_FIXTURE_PATH]) != tokenizer["bytes"]
            or hashlib.sha256(inputs[POCKET_FIXTURE_PATH]).hexdigest() != tokenizer["sha256"]
            or tokenizer["sha256"] not in catalog or tokenizer["sha256"] not in license_text):
        raise ValueError("pocket_public_revision_contract")
    source_rows = (
        (POCKET_TOKENIZER_PATH,
         caption["hostValidation"]["sourceSha256"][POCKET_TOKENIZER_PATH]),
        (POCKET_TOKENIZER_TEST_PATH,
         caption["hostValidation"]["sourceSha256"][POCKET_TOKENIZER_TEST_PATH]),
        (POCKET_SMOKE_PATH,
         validation["direct_tested_source_sha256"][POCKET_SMOKE_PATH]),
    )
    for source_path, digest in source_rows:
        if hashlib.sha256(inputs[source_path]).hexdigest() != digest:
            raise ValueError("pocket_historical_source_contract")
    blocks = re.findall(r"(?ms)^    internal data class ModelKey\(.*?^    }\n",
                        inputs[POCKET_OUTPUT_PATH].decode("utf-8"))
    if len(blocks) != 1:
        raise ValueError("pocket_model_extract_shape")
    extract = ("package dev.chungjungsoo.gptmobile.data.voice\n"
               "internal class KokoroVoiceOutput {\n" + blocks[0] + "}\n").encode("utf-8")
    digest = diagnostics["testedExtractSha256"]["modelKey"]
    if (hashlib.sha256(extract).hexdigest() != digest or proof["modelKeyExtract"]["sha256"] != digest
            or len(extract) != proof["modelKeyExtract"]["bytes"]):
        raise ValueError("pocket_model_extract_contract")
    artifact = proof["litertApi"]
    runtime = json.loads(inputs[POCKET_RUNTIME_PATH])
    publishers = [row for row in runtime["publisherArtifacts"]
                  if (row["artifact"], row["version"]) == ("litert-api", "2.4.1")]
    verification = ElementTree.fromstring(inputs[VERIFICATION_PATH])
    approved = [pin.get("value") for component in verification.findall(".//{*}component")
                if (component.get("group"), component.get("name"), component.get("version")) ==
                ("com.google.ai.edge.litert", "litert-api", "2.4.1")
                for item in component.findall("{*}artifact") if item.get("name") == "litert-api-2.4.1.aar"
                for pin in item.findall("{*}sha256")]
    digest = caption["hostValidation"]["classpathArtifactsSha256"][POCKET_CLASSPATH_LABEL]
    if (len(publishers) != 1 or artifact["coordinate"] != "com.google.ai.edge.litert:litert-api:2.4.1"
            or approved != [artifact["container"]["sha256"]]
            or publishers[0]["aar"]["sha256"] != artifact["container"]["sha256"]
            or publishers[0]["aar"]["bytes"] != artifact["container"]["bytes"]
            or publishers[0]["publisher"] + ".aar" != artifact["publisher"]
            or artifact["member"]["name"] != "classes.jar" or artifact["member"]["sha256"] != digest):
        raise ValueError("pocket_dependency_provenance_contract")
    if litert_api_aar is not None:
        raw = litert_api_aar.read_bytes()
        if (len(raw) != artifact["container"]["bytes"]
                or hashlib.sha256(raw).hexdigest() != artifact["container"]["sha256"]):
            raise ValueError("pocket_dependency_archive_contract")
        with zipfile.ZipFile(litert_api_aar) as archive:
            member = archive.read("classes.jar")
        if len(member) != artifact["member"]["bytes"] or hashlib.sha256(member).hexdigest() != digest:
            raise ValueError("pocket_dependency_member_contract")
    return inputs


def pocket_declaration_cases(alternate_digest, litert_api_aar=None):
    inputs = verified_pocket_historical_inputs(litert_api_aar)
    cases = []
    for name, path, field, syntax in POCKET_PUBLIC_DECLARATIONS:
        if syntax == "kotlin":
            pattern = r'[ \t]*const val ' + re.escape(field) + r' = "([0-9a-f]{40})"[ \t]*'
        else:
            pattern = r'[ \t]*"' + re.escape(field) + r'": "([0-9a-f]{64})",[ \t]*'
        declarations = [(line, match) for line in inputs[path].decode("utf-8").splitlines()
                        if (match := re.fullmatch(pattern, line))]
        if len(declarations) != 1:
            raise ValueError("pocket_public_declaration_contract")
        exact, match = declarations[0]
        digest = match.group(1)
        alternate = exact.replace(digest, alternate_digest[:len(digest)], 1)
        neighboring_key = '  "apiKey": "' + alternate_digest + '",'
        cases.extend([
            (name + "_exact", path, exact, 0),
            (name + "_different_value", path, alternate, 1),
            (name + "_different_path", path + ".other", exact, 1),
            (name + "_different_field", path, exact.replace(field, "other_api_key", 1), 1),
            (name + "_prefix_content", path, '"extra": true, ' + exact.lstrip(), 1),
            (name + "_trailing_content", path, exact + ' "extra": true,', 1),
            (name + "_secret_before", path, neighboring_key + "\n" + exact, 1),
            (name + "_secret_after", path, exact + "\n" + neighboring_key, 1, 3),
        ])
    return cases


def recognition_historical_inputs():
    """Keep these published artifact declarations bound to immutable source bytes."""
    proof = json.loads((ROOT / RECOGNITION_PROVENANCE_PATH).read_text(encoding="utf-8"))
    if proof["schemaVersion"] != 1 or proof["sourceBasis"] != "immutable_git_blobs":
        raise ValueError("recognition_provenance_contract")
    rows = proof["historicalInputs"]
    if (len(rows) != len(RECOGNITION_HISTORICAL_BLOBS)
            or {row["path"]: row["gitBlob"] for row in rows} != dict(RECOGNITION_HISTORICAL_BLOBS)):
        raise ValueError("recognition_provenance_paths")
    environment = isolated_environment()
    inputs = {}
    for row in rows:
        blob = row["gitBlob"]
        if not isinstance(blob, str) or not re.fullmatch(r"[0-9a-f]{40}", blob):
            raise ValueError("recognition_provenance_object")
        if quiet(["git", "cat-file", "-t", blob], ROOT, environment) != "blob":
            raise ValueError("recognition_provenance_object_type")
        result = subprocess.run(["git", "cat-file", "blob", blob], cwd=ROOT,
                                env=environment, capture_output=True, timeout=10)
        if result.returncode:
            raise ValueError("recognition_provenance_object_unavailable")
        raw = result.stdout
        identity = hashlib.sha1(b"blob " + str(len(raw)).encode() + b"\0" + raw).hexdigest()
        if (identity != blob or len(raw) != row["bytes"]
                or hashlib.sha256(raw).hexdigest() != row["sha256"]):
            raise ValueError("recognition_provenance_object_identity")
        inputs[row["path"]] = raw
    return inputs


def recognition_declaration_cases(alternate_digest, model_root=None):
    proof = json.loads((ROOT / RECOGNITION_PROVENANCE_PATH).read_text(encoding="utf-8"))
    inputs = recognition_historical_inputs()
    catalog = inputs[RECOGNITION_CATALOG_PATH].decode("utf-8")
    evidence_text = inputs[RECOGNITION_EVIDENCE_PATH].decode("utf-8")
    evidence = json.loads(evidence_text)
    artifacts = proof["artifacts"]
    if len(artifacts) != len(RECOGNITION_PUBLIC_DECLARATIONS):
        raise ValueError("recognition_public_artifact_count")
    cases = []
    for name, declaration, model, fixture, publisher in RECOGNITION_PUBLIC_DECLARATIONS:
        recorded = [row for row in artifacts if row["model"] == fixture]
        published = [row for row in evidence["zipformer"] if row["repository"] == publisher]
        if len(recorded) != 1 or len(published) != 1:
            raise ValueError("recognition_public_artifact_contract")
        artifact, published = recorded[0], published[0]
        token_files = [row for row in published["files"] if row["rfilename"] == "tokens.txt"]
        digest, revision = artifact["sha256"], artifact["revision"]
        if (not re.fullmatch(r"[0-9a-f]{64}", digest)
                or not re.fullmatch(r"[0-9a-f]{40}", revision)
                or len(token_files) != 1
                or published["revision"] != revision
                or published["tokens_sha256"] != digest
                or token_files[0]["size"] != artifact["bytes"]
                or token_files[0]["blobId"] != artifact["gitBlob"]):
            raise ValueError("recognition_publisher_identity_contract")
        publisher_root = "https://huggingface.co/" + publisher + "/resolve/" + revision + "/"
        if artifact["publisherFile"] != publisher_root + "tokens.txt":
            raise ValueError("recognition_publisher_url_contract")
        blocks = re.findall(r"(?ms)^    private val " + re.escape(declaration)
                            + r" = VoiceRecognitionModelPack\(\n(.*?)^    \)\n", catalog)
        if len(blocks) != 1:
            raise ValueError("recognition_catalog_declaration_contract")
        block = blocks[0]
        pins = [match.groups() for line in block.splitlines()
                if (match := re.fullmatch(
                    r'\s*asset\("tokens\.txt", ([0-9_]+)L, "([0-9a-f]{64})", "([^"]+)"\),?\s*', line))]
        if (len(pins) != 1 or int(pins[0][0].replace("_", "")) != artifact["bytes"]
                or pins[0][1:] != (digest, publisher_root)
                or '        model = VoiceRecognitionModel.' + model + ',' not in block.splitlines()
                or '        revision = "' + revision + '",' not in block.splitlines()):
            raise ValueError("recognition_catalog_pin_contract")
        pattern = r'\s*"tokens_sha256": "' + digest + r'",\s*'
        if sum(re.fullmatch(pattern, line) is not None for line in evidence_text.splitlines()) != 1:
            raise ValueError("recognition_public_declaration_contract")
        if model_root is not None:
            raw = (model_root / fixture / "tokens.txt").read_bytes()
            identity = hashlib.sha1(b"blob " + str(len(raw)).encode() + b"\0" + raw).hexdigest()
            if (len(raw) != artifact["bytes"] or identity != artifact["gitBlob"]
                    or hashlib.sha256(raw).hexdigest() != digest):
                raise ValueError("recognition_public_artifact_bytes")
        cases.extend(exact_declaration_cases(
            name, RECOGNITION_EVIDENCE_PATH, "tokens_sha256", digest, alternate_digest))
    return cases


def immutable_outer_evidence_line():
    raw = (ROOT / HISTORY_OUTER_EVIDENCE_PATH).read_bytes()
    if hashlib.sha256(raw).hexdigest() != HISTORY_OUTER_FILE_SHA256:
        raise ValueError("historical_outer_evidence_contract")
    lines = raw.decode("utf-8").splitlines()
    if len(lines) != 3 or hashlib.sha256(lines[0].encode()).hexdigest() != HISTORY_OUTER_FIRST_LINE_SHA256:
        raise ValueError("historical_outer_evidence_contract")
    return lines[0]


def outer_evidence_cases(alternate_digest):
    # This is one frozen 2,287-byte historical receipt line, not a JSON-shaped
    # exemption. Any change to any value, field, prefix, suffix or path scans.
    exact = immutable_outer_evidence_line()
    original = PUBLIC_WRAPPER_DECLARATIONS[-1][2]
    if exact.count(original) != 1:
        raise ValueError("historical_outer_wrapper_contract")
    neighboring_key = '  "apiKey": "' + alternate_digest + '",'
    path = HISTORY_OUTER_EVIDENCE_PATH
    return [
        ("outer_exact", path, exact, 0),
        ("outer_different_value", path, exact.replace(original, alternate_digest), 3),
        ("outer_different_path", path + ".other", exact, 3),
        ("outer_different_field", path, exact.replace('"scripts/scan_secret_history.sh"', '"other_api_key"'), 3),
        ("outer_prefix_content", path, '"extra": true, ' + exact, 3),
        ("outer_trailing_content", path, exact + ' "extra": true,', 3),
        ("outer_secret_before", path, neighboring_key + "\n" + exact, 1),
        ("outer_secret_after", path, exact + "\n" + neighboring_key, 1, 3),
    ]



ARCHITECTURE_PROVENANCE_PATH = "docs/repairs/architecture-digest-scanner-provenance-2026-12-06.json"


def architecture_history_fixture_objects():
    """Reproduce each exception from the original inventory and actual source blob."""
    proof = json.loads((ROOT / ARCHITECTURE_PROVENANCE_PATH).read_text(encoding="utf-8"))
    if proof.get("schemaVersion") != 1 or len(proof.get("declarations", [])) != 13:
        raise ValueError("architecture_declaration_provenance")
    objects = {}
    seen = set()
    for item in proof["declarations"]:
        key = item["inventory"], item["source"]
        if key in seen or item["inventory"] not in {"docs/architecture/feature-map.json", "docs/architecture/intelligence-upgrade.json"}:
            raise ValueError("architecture_declaration_identity")
        seen.add(key)
        for name in ("inventoryObject", "sourceObject"):
            identity = item[name]
            if not re.fullmatch("[0-9a-f]{40}", identity):
                raise ValueError("architecture_declaration_object")
            objects[identity] = verified_public_object(identity, "blob")
        inventory = json.loads(objects[item["inventoryObject"]])
        source = objects[item["sourceObject"]]
        if item["algorithm"] == "git-blob-sha1":
            actual = item["sourceObject"]
            retained = inventory["file_blobs"].get(item["source"])
        elif item["algorithm"] == "sha256":
            actual = hashlib.sha256(source).hexdigest()
            retained = next((entry["source_binding"][item["source"]] for entry in inventory["evidence"].values()
                             if item["source"] in entry["source_binding"]), None)
        else:
            raise ValueError("architecture_declaration_algorithm")
        if item["value"] != actual or retained != actual:
            raise ValueError("architecture_source_fingerprint_mismatch")
    objects.update(_architecture_pins.current_evidence_objects(verified_public_object))
    # The isolated history fixture has no source repository alternates.
    # Supply the immutable inputs required by the December 11 controls.
    december_objects = {identity for pair in _architecture_pins.DECEMBER_11_MANIFEST_PINS for identity in pair}
    december_objects.add(_architecture_pins.DECEMBER_11_GOVERNOR_INVENTORY)
    december_objects.update(blob for _path, blob, _checksum in _architecture_pins.DECEMBER_11_GOVERNOR_PINS)
    for identity in december_objects - objects.keys():
        objects[identity] = verified_public_object(identity, "blob")
    objects.update(_recovery_pins.history_fixture_objects(ROOT, verified_public_object))
    objects.update(release_153_history_objects())
    objects.update(december_14_history_objects())
    return objects


def architecture_declaration_cases(alternate_digest):
    architecture_history_fixture_objects()
    proof = json.loads((ROOT / ARCHITECTURE_PROVENANCE_PATH).read_text(encoding="utf-8"))
    cases = []
    for index, item in enumerate(proof["declarations"]):
        name, path = f"architecture_digest_{index}", item["inventory"]
        line = json.dumps(item["source"]) + ":" + json.dumps(item["value"])
        adjacent = '"apiKey":"' + alternate_digest + '"'
        cases.extend([
            (name + "_exact", path, line, 0),
            (name + "_different_value", path, line.replace(item["value"], alternate_digest[:len(item["value"])]), 1),
            (name + "_different_path", path + ".other", line, 1),
            (name + "_different_field", path, line.replace(item["source"], "other_api_key"), 1),
            (name + "_same_line_credential", path, line + "," + adjacent, 1),
            (name + "_credential_after", path, line + "\n" + adjacent, 1, 3),
            (name + "_credential_before", path, adjacent + "\n" + line, 1),
        ])
    return cases


def verified_public_object(identity, kind):
    """Verify retained immutable Git bytes; never emit their contents on failure."""
    if kind not in {"blob", "commit"} or re.fullmatch(r"[0-9a-f]{40}", identity) is None:
        raise ValueError("public_reference_object_kind")
    # Only the closed, hash-bound catalog can use a larger exact object size.
    # Unlisted historical controls retain the existing two-MiB bound.
    registered_size = None
    if kind == "blob":
        registered_size = RELEASE_153_OBJECT_SIZES.get(identity)
        if registered_size is None:
            registered_size = _recovery_pins.object_limits(ROOT).get(identity)
    limit = registered_size if registered_size is not None else 2 * 1024 * 1024
    result = subprocess.run(["git", "cat-file", kind, identity], cwd=ROOT,
                            env=isolated_environment(), capture_output=True, timeout=10)
    raw = result.stdout
    if (result.returncode or len(raw) > limit
            or registered_size is not None and len(raw) != registered_size
            or hashlib.sha1(kind.encode() + b" " + str(len(raw)).encode() + b"\0" + raw).hexdigest() != identity):
        raise ValueError("public_reference_object_identity")
    return raw


def strict_public_declaration_cases(name, path, field, value, exact, alternate_digest):
    """Pin only a complete reviewed declaration, including same-line credential controls."""
    adjacent = '  "apiKey": "' + alternate_digest + '",'
    return [
        (name + "_exact", path, exact, 0),
        (name + "_different_value", path, exact.replace(value, alternate_digest[:len(value)], 1), 1),
        (name + "_different_path", path + ".other", exact, 1),
        (name + "_different_field", path, exact.replace(field, "other_api_key", 1), 1),
        (name + "_prefix_content", path, '"extra": true, ' + exact.lstrip(), 1),
        (name + "_trailing_content", path, exact + ' "extra": true,', 1),
        (name + "_secret_before", path, adjacent + "\n" + exact, 1),
        (name + "_secret_after", path, exact + "\n" + adjacent, 1, 3),
        (name + "_trailing_credential", path, exact + " " + adjacent.lstrip(), 2),
        (name + "_preceding_credential", path, adjacent + " " + exact.lstrip(), 2),
    ]


def release_153_history_objects():
    """Keep the reviewed declarations and their producer/consumer bytes immutable."""
    objects = {identity: verified_public_object(identity, "blob")
               for _name, _path, identity, _size in RELEASE_153_PUBLIC_INPUTS}
    map_identity = next(identity for name, _path, identity, _size in RELEASE_153_PUBLIC_INPUTS
                        if name == "feature_map")
    manifest = json.loads(objects[map_identity])
    base = "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/gateway/"
    for name in ("GatewayAPI.kt", "GatewayAPIImpl.kt"):
        identity = manifest["file_blobs"][base + name]
        objects[identity] = verified_public_object(identity, "blob")
    return objects


def release_153_declaration_cases(alternate_digest):
    """Exercise exact public labels, blob IDs, replay IDs and archived checksums.

    The archived receipt's original working-file bytes and the fixture ID's
    generation preimage are not retained. Their noncredential roles are bound
    to the frozen producer/schema/consumer; this does not requalify execution.
    """
    objects = release_153_history_objects()
    inputs = {name: (path, objects[identity]) for name, path, identity, _size in RELEASE_153_PUBLIC_INPUTS}
    cases = []

    def append(name, source, field, value, *, python=False):
        path, raw = inputs[source]
        literal = repr if python else json.dumps
        declaration = r"\s*" + re.escape(literal(field)) + r"\s*:\s*" + re.escape(literal(value)) + r",\s*"
        matches = [line for line in raw.decode().splitlines() if re.fullmatch(declaration, line)]
        if not matches or (source != "archive" and len(matches) != 1):
            raise ValueError("release_153_exact_declaration")
        cases.extend(strict_public_declaration_cases(
            "release_153_" + name, path, field, value, matches[0], alternate_digest))

    tree = ast.parse(inputs["crawler"][1])
    functions = [node for node in tree.body if isinstance(node, ast.FunctionDef)
                 and node.name == "evidence_projection"]
    labels = []
    for function in functions:
        for node in ast.walk(function):
            if isinstance(node, ast.Dict):
                for key, value in zip(node.keys, node.values):
                    if isinstance(key, ast.Constant) and key.value == "inputTokenEstimateMethod":
                        labels.append(ast.literal_eval(value))
    if labels != ["utf8_bytes_plus_fixed_framing_upper_bound"]:
        raise ValueError("release_153_crawler_diagnostic_label")
    append("crawler_method", "crawler", "inputTokenEstimateMethod", labels[0], python=True)

    manifest = json.loads(inputs["feature_map"][1])
    base = "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/network/gateway/"
    for index, name in enumerate(("GatewayAPI.kt", "GatewayAPIImpl.kt")):
        path = base + name
        identity = manifest["file_blobs"][path]
        raw = objects[identity]
        if hashlib.sha1(b"blob " + str(len(raw)).encode() + b"\0" + raw).hexdigest() != identity:
            raise ValueError("release_153_feature_map_source_blob")
        append("source_blob_" + str(index), "feature_map", path, identity)

    fixture = json.loads(inputs["failure_fixture"][1])
    failures = [row for run in fixture["runs"] for row in run["failures"]]
    if (fixture.get("schema") != "github.routing-replay.v2" or len(failures) != 1
            or set(failures[0]) != {"key", "category", "stage", "outcome", "receipt", "replayAllowed", "nextAction"}
            or not re.fullmatch(r"[0-9a-f]{64}", failures[0]["key"])
            or (failures[0]["category"], failures[0]["stage"], failures[0]["outcome"],
                failures[0]["replayAllowed"], failures[0]["nextAction"]) != (
                    "quota", "verification", "partial", False, "resume-checkpoint")):
        raise ValueError("release_153_failure_fixture_identity")
    reader = ast.parse(inputs["failure_reader"][1])
    dedup = ast.parse('failure_keys.add(failure["key"])', mode="eval").body
    if not any(isinstance(node, ast.Call) and ast.dump(node) == ast.dump(dedup)
               for node in ast.walk(reader)):
        raise ValueError("release_153_failure_identity_consumer")
    append("failure_id", "failure_fixture", "key", failures[0]["key"])

    receipt_path, receipt_raw = inputs["receipt"]
    receipt = json.loads(receipt_raw)
    runner_path, runner_raw = inputs["receipt_runner"]
    field = "gateway/v14/repository_provider_access.py"
    value = receipt["source_hashes"][field]
    if (receipt.get("schema") != "gateway.host-evidence.v1"
            or not re.fullmatch(r"[0-9a-f]{64}", value)
            or receipt["runner"] != {"path": runner_path, "sha256": hashlib.sha256(runner_raw).hexdigest()}
            or "working files" not in receipt["source_state"]):
        raise ValueError("release_153_archived_source_hash_receipt")
    runner = ast.parse(runner_raw)
    digest_function = [node for node in runner.body if isinstance(node, ast.FunctionDef) and node.name == "digest"]
    expression = ast.parse("hashlib.sha256(path.read_bytes()).hexdigest()", mode="eval").body
    if (len(digest_function) != 1 or len(digest_function[0].body) != 1
            or not isinstance(digest_function[0].body[0], ast.Return)
            or ast.dump(digest_function[0].body[0].value) != ast.dump(expression)):
        raise ValueError("release_153_archived_source_hash_producer")
    expected_receipt = {"path": receipt_path, "sha256": hashlib.sha256(receipt_raw).hexdigest()}
    retained = []

    def visit(item, trail=()):
        if isinstance(item, dict):
            if isinstance(item.get("sha256"), dict) and item["sha256"].get(field) == value:
                retained.append("previous_executions" in trail and item.get("execution_receipt") == expected_receipt)
            for key, child in item.items():
                visit(child, trail + (key,))
        elif isinstance(item, list):
            for child in item:
                visit(child, trail)

    visit(json.loads(inputs["archive"][1]))
    if len(retained) != 57 or not all(retained):
        raise ValueError("release_153_archived_source_hash_binding")
    append("archived_source_hash", "archive", field, value)
    return cases


def december_14_history_objects():
    """Retain every frozen receipt and producer in the isolated integrity fixture."""
    identities = {identity for _path, identity, _fields in DECEMBER_14_DEPENDENCY_INPUTS}
    identities.update(identity for _path, *pair in DECEMBER_14_CLASS_INPUTS for identity in pair)
    identities.update((DECEMBER_14_SOURCE_INPUT[1], DECEMBER_14_SOURCE_INPUT[3],
                       DECEMBER_14_DRIVER_INPUT[1]))
    return {identity: verified_public_object(identity, "blob") for identity in identities}


def december_14_declaration_cases(alternate_digest):
    """Bind the 42 exact metadata lines without exempting arbitrary hashes or receipts.

    Compiled class bytes are not retained. Their frozen receipt and matching
    producer establish their checksum role, not fresh host execution evidence.
    """
    objects = december_14_history_objects()
    pins = {}
    for artifact in ElementTree.parse(ROOT / VERIFICATION_PATH).getroot().findall(".//{*}artifact"):
        pins.setdefault(artifact.get("name"), set()).update(
            item.get("value") for item in artifact.findall("{*}sha256"))
    cases = []

    def append(path, raw, field, value):
        if not isinstance(value, str) or re.fullmatch(r"[0-9a-f]{40}|[0-9a-f]{64}", value) is None:
            raise ValueError("december_14_digest_shape")
        pattern = r"\s*" + re.escape(json.dumps(field)) + r"\s*:\s*" + re.escape(json.dumps(value)) + r",?\s*"
        exact = [line for line in raw.decode().splitlines() if re.fullmatch(pattern, line)]
        if len(exact) != 1:
            raise ValueError("december_14_exact_declaration")
        cases.extend(strict_public_declaration_cases(
            "december_14_" + str(len(cases) // 10), path, field, value, exact[0], alternate_digest))

    def values_for_field(document, field):
        values = []
        if isinstance(document, dict):
            for key, value in document.items():
                if key == field:
                    values.append(value)
                values.extend(values_for_field(value, field))
        elif isinstance(document, list):
            for value in document:
                values.extend(values_for_field(value, field))
        return values

    for path, identity, fields in DECEMBER_14_DEPENDENCY_INPUTS:
        raw = objects[identity]
        document = json.loads(raw)
        for field in fields:
            values = values_for_field(document, field)
            if len(values) != 1 or values[0] not in pins.get(field, set()):
                raise ValueError("december_14_dependency_pin")
            append(path, raw, field, values[0])

    path, inventory, field, source = DECEMBER_14_SOURCE_INPUT
    if json.loads(objects[inventory])["file_blobs"].get(field) != source:
        raise ValueError("december_14_source_blob_binding")
    # verified_public_object checked the Git blob identity of the actual source bytes.
    append(path, objects[inventory], field, source)

    digest_expression = ast.parse("lambda raw: hashlib.sha256(raw).hexdigest()", mode="eval").body
    class_expression = ast.parse(
        "{str(path.relative_to(evidence_classes)): sha(path.read_bytes()) "
        "for path in sorted(evidence_classes.rglob('*')) if path.is_file()}", mode="eval").body
    for path, inventory, producer in DECEMBER_14_CLASS_INPUTS:
        receipt = json.loads(objects[inventory])
        runner = objects[producer]
        if receipt.get("runner_sha256") != hashlib.sha256(runner).hexdigest():
            raise ValueError("december_14_class_producer_binding")
        tree = ast.parse(runner)
        digests = [node.value for node in ast.walk(tree) if isinstance(node, ast.Assign)
                   and any(isinstance(target, ast.Name) and target.id == "sha" for target in node.targets)]
        projections = [value for node in ast.walk(tree) if isinstance(node, ast.Dict)
                       for key, value in zip(node.keys, node.values)
                       if isinstance(key, ast.Constant) and key.value == "evidence_class_sha256"]
        if (len(digests) != 1 or ast.dump(digests[0]) != ast.dump(digest_expression)
                or len(projections) != 1 or ast.dump(projections[0]) != ast.dump(class_expression)):
            raise ValueError("december_14_class_hash_producer")
        for field in DECEMBER_14_CLASS_FIELDS:
            append(path, objects[inventory], field, receipt["evidence_class_sha256"][field])

    path, identity = DECEMBER_14_DRIVER_INPUT
    raw = objects[identity]
    tree = ast.parse(raw)
    names = [node for node in tree.body if isinstance(node, ast.Assign)
             and any(isinstance(target, ast.Name) and target.id == "names" for target in node.targets)]
    if len(names) != 1:
        raise ValueError("december_14_driver_artifact_names")
    artifacts = ast.literal_eval(names[0].value)
    if (not isinstance(artifacts, list) or len(artifacts) != 19 or len(set(artifacts)) != 19
            or not all(isinstance(value, str) and re.fullmatch(r"[A-Za-z0-9_.-]+\.jar", value)
                       and value in pins for value in artifacts)):
        raise ValueError("december_14_driver_artifact_names")
    consumer = ast.parse("[args.dependencies.resolve() / name for name in names]", mode="eval").body
    jars = [node.value for node in tree.body if isinstance(node, ast.Assign)
            and any(isinstance(target, ast.Name) and target.id == "jars" for target in node.targets)]
    if len(jars) != 1 or ast.dump(jars[0]) != ast.dump(consumer):
        raise ValueError("december_14_driver_dependency_consumer")
    if names[0].lineno != names[0].end_lineno:
        raise ValueError("december_14_driver_complete_line")
    exact = raw.decode().splitlines()[names[0].lineno - 1]
    adjacent = '"apiKey": "' + alternate_digest + '",'
    name = "december_14_driver"
    cases.extend([
        (name + "_exact", path, exact, 0),
        (name + "_different_value", path, 'names = ["api_key", "' + alternate_digest + '"]', 1),
        (name + "_different_path", path + ".other", exact, 1),
        (name + "_different_field", path, exact.replace("names", "other_names", 1), 1),
        (name + "_prefix_content", path, "unrelated " + exact, 1),
        (name + "_trailing_content", path, exact + " # unrelated", 1),
        (name + "_secret_before", path, adjacent + "\n" + exact, 1),
        (name + "_secret_after", path, exact + "\n" + adjacent, 1, 3),
        (name + "_trailing_credential", path, exact + " " + adjacent, 2),
        (name + "_preceding_credential", path, adjacent + " " + exact, 2),
    ])
    if len(cases) != 420:
        raise ValueError("december_14_declaration_count")
    return cases


def pr_repair_log_label_cases(alternate_digest):
    """Bind the public log selector to its recorded successful GitHub Actions job."""
    label = "a20_successful_apk_log"
    raw = (ROOT / PR_REPAIR_EVIDENCE_PATH).read_text(encoding="utf-8")
    evidence = json.loads(raw)
    observations = evidence["hostedTimeoutFollowup"]["uiAssemblyTimeout"]["review"]["observations"]
    selected = [row for row in observations if row.get("key") == label]
    if (evidence.get("pr") != 2651 or len(selected) != 1
            or selected[0].get("label") != "a20-apk-success"
            or selected[0].get("run") != 47597698782
            or selected[0].get("job") != 145918460695
            or selected[0].get("outcome") != "success"
            or selected[0].get("job_url") != (
                "https://github.com/tailscale-signin/GPT_Mobile_AI-improved/"
                "actions/runs/47597698782/job/145918460695")):
        raise ValueError("pr_repair_log_label_provenance")
    pattern = r'\s*"key": "' + re.escape(label) + r'",\s*'
    lines = [line for line in raw.splitlines() if re.fullmatch(pattern, line)]
    if len(lines) != 1:
        raise ValueError("pr_repair_log_label_declaration")
    return strict_public_declaration_cases(
        "pr_repair_log_label", PR_REPAIR_EVIDENCE_PATH, "key", label, lines[0], alternate_digest)


def estimate_declaration_cases(alternate_digest):
    """Bind the fixture label to the actual byte-count formula and direct copy."""
    field = "token_estimate_method"
    label = "UTF8_BYTES_DIVIDED_BY_FOUR"
    source = ast.parse((ROOT / ESTIMATE_SOURCE_PATH).read_text(encoding="utf-8"))
    functions = [node for node in source.body if isinstance(node, ast.FunctionDef) and node.name == "token_receipt"]
    if len(functions) != 1:
        raise ValueError("estimate_source_function")
    receipts = [{key.value: value for key, value in zip(node.keys, node.values) if isinstance(key, ast.Constant)}
                for node in ast.walk(functions[0]) if isinstance(node, ast.Dict)]
    receipts = [receipt for receipt in receipts if field in receipt]
    formula = ast.parse("math.ceil(len(text.encode()) / 4)", mode="eval").body
    if (len(receipts) != 1 or ast.literal_eval(receipts[0][field]) != label
            or ast.dump(receipts[0].get("token_estimate")) != ast.dump(formula)
            or ast.literal_eval(receipts[0].get("token_count_status")) != "NOT_MEASURED"):
        raise ValueError("estimate_source_provenance")
    generator = ast.parse((ROOT / ESTIMATE_GENERATOR_PATH).read_text(encoding="utf-8"))
    copies = [value for node in ast.walk(generator) if isinstance(node, ast.Dict)
              for key, value in zip(node.keys, node.values) if isinstance(key, ast.Constant) and key.value == field]
    expected_copy = ast.parse("selected['token_estimate_method']", mode="eval").body
    if len(copies) != 1 or ast.dump(copies[0]) != ast.dump(expected_copy):
        raise ValueError("estimate_generator_provenance")
    text = (ROOT / ESTIMATE_FIXTURE_PATH).read_text(encoding="utf-8")
    fixture = json.loads(text)["policies"]["pinned_symbol_context"]
    exact = '      "' + field + '": "' + label + '",'
    if (fixture[field] != label or fixture["token_count_status"] != "NOT_MEASURED"
            or fixture["token_count"] is not None
            or sum(line.strip() == exact.strip() for line in text.splitlines()) != 1):
        raise ValueError("estimate_fixture_provenance")
    return strict_public_declaration_cases("retrieval_estimate", ESTIMATE_FIXTURE_PATH, field, label, exact, alternate_digest)


def context_estimate_declaration_cases(alternate_digest):
    """Bind the exact fixture label to its public producer and direct projection."""
    field = "token_estimate_method"
    public_method = "UTF8_BYTES_DIVIDED_BY_FOUR"
    producer = ast.parse((ROOT / CONTEXT_ESTIMATE_SOURCE_PATH).read_text(encoding="utf-8"))
    benchmark = ast.parse((ROOT / CONTEXT_ESTIMATE_BENCHMARK_PATH).read_text(encoding="utf-8"))

    def declarations(module, function):
        return [value for definition in module.body
                if isinstance(definition, ast.FunctionDef) and definition.name == function
                for node in ast.walk(definition) if isinstance(node, ast.Dict)
                for key, value in zip(node.keys, node.values)
                if isinstance(key, ast.Constant) and key.value == field]

    produced = declarations(producer, "token_receipt")
    projected = declarations(benchmark, "run")
    expected_projection = ast.parse("selected[" + repr(field) + "]", mode="eval").body
    if (len(produced) != 1 or not isinstance(produced[0], ast.Constant)
            or produced[0].value != public_method or len(projected) != 1
            or ast.dump(projected[0]) != ast.dump(expected_projection)):
        raise ValueError("context_estimate_public_source_contract")
    raw = (ROOT / CONTEXT_ESTIMATE_EVIDENCE_PATH).read_text(encoding="utf-8")
    receipt = json.loads(raw)
    selected = receipt["policies"]["pinned_symbol_context"]
    if (receipt["schema"] != "gateway.large-pr-retrieval-fixture.v1"
            or receipt["evidence_lane"] != "SYNTHETIC_OFFLINE_FIXTURE"
            or selected[field] != public_method):
        raise ValueError("context_estimate_fixture_contract")
    pattern = r'\s*"' + re.escape(field) + r'": "' + re.escape(public_method) + r'",\s*'
    lines = [line for line in raw.splitlines() if re.fullmatch(pattern, line)]
    if len(lines) != 1:
        raise ValueError("context_estimate_declaration_contract")
    return strict_public_declaration_cases(
        "context_estimate_fixture", CONTEXT_ESTIMATE_EVIDENCE_PATH,
        field, public_method, lines[0], alternate_digest)


def portuguese_history_fixture_inputs():
    """Provide the exact reviewed blobs to the isolated whole-gate regression."""
    identities = dict(PORTUGUESE_FRONTEND_BLOBS)
    identities.update({
        PORTUGUESE_EVIDENCE_PATH: PORTUGUESE_EVIDENCE_BLOB,
        POCKET_PORTUGUESE_SCRIPT: POCKET_PORTUGUESE_SCRIPT_BLOB,
        POCKET_FLOW_EVIDENCE_PATH: POCKET_FLOW_EVIDENCE_BLOB,
    })
    return {path: verified_public_object(identity, "blob") for path, identity in identities.items()}


def portuguese_phoneme_declaration_cases(alternate_digest):
    """Reproduce all six digest preimages and bind every row to immutable public source."""
    evidence = json.loads(verified_public_object(PORTUGUESE_EVIDENCE_BLOB, "blob"))
    source_digests = {row["path"]: row["sha256"] for row in evidence["sources"]}
    for path, identity in PORTUGUESE_FRONTEND_BLOBS:
        raw = verified_public_object(identity, "blob")
        if source_digests.get(path) != hashlib.sha256(raw).hexdigest():
            raise ValueError("portuguese_frontend_source_provenance")
    rows = {row["id"]: row for row in evidence["cases"] if row.get("summary") is not True}
    expected_ids = [identifier for _, identifiers, _, _ in PORTUGUESE_PHONEME_PREIMAGES
                    for identifier in identifiers]
    if len(expected_ids) != 14 or len(set(expected_ids)) != 14 or set(rows) != set(expected_ids):
        raise ValueError("portuguese_evidence_case_identity")
    declarations = []
    reproduced = set()
    for name, identifiers, text, chunks in PORTUGUESE_PHONEME_PREIMAGES:
        payload = bytearray()
        for ids, stress_positions in chunks:
            if (not 2 <= len(ids) <= 128 or ids[0] != 1 or ids[-1] != 2
                    or any(type(value) is not int or not 3 <= value <= 52 or value == 4 for value in ids[1:-1])
                    or len(set(stress_positions)) != len(stress_positions)
                    or any(type(index) is not int or not 0 < index < len(ids) - 1 for index in stress_positions)):
                raise ValueError("portuguese_phoneme_preimage_shape")
            for index, value in enumerate(ids):
                payload.extend(struct.pack("<qq", value, int(index in stress_positions)))
        digest = hashlib.sha256(payload).hexdigest()
        reproduced.add(digest)
        for identifier in identifiers:
            row = rows[identifier]
            if (row["tokenSha256"] != digest or row["sourceSha256"] != hashlib.sha256(text.encode()).hexdigest()
                    or row["modelTokens"] != sum(len(ids) for ids, _ in chunks)
                    or row["modelChunks"] != len(chunks)):
                raise ValueError("portuguese_phoneme_preimage_evidence")
        exact = '  "tokenSha256": "' + digest + '",'
        declarations.extend(strict_public_declaration_cases(
            "portuguese_phonemes_" + name, PORTUGUESE_EVIDENCE_PATH, "tokenSha256", digest,
            exact, alternate_digest))
    if len(reproduced) != 6:
        raise ValueError("portuguese_phoneme_digest_count")
    return declarations


def portuguese_public_reference_cases(alternate_digest, publisher_file=None):
    """Bind historical tokenizer pins to publisher bytes and a baseline ref to its Git object."""
    source = verified_public_object(POCKET_PORTUGUESE_SCRIPT_BLOB, "blob").decode("utf-8")
    declarations = {}
    for node in ast.parse(source).body:
        if isinstance(node, ast.Assign) and len(node.targets) == 1 and isinstance(node.targets[0], ast.Name):
            if node.targets[0].id in {"TOKENIZER_REVISION", "TOKENIZER_SHA256"}:
                declarations[node.targets[0].id] = ast.literal_eval(node.value)
    expected = {"TOKENIZER_REVISION": PUBLIC_PORTUGUESE_REVISION,
                "TOKENIZER_SHA256": PUBLIC_PORTUGUESE_DIGEST}
    if (declarations != expected or '"kyutai/pocket-tts-without-voice-cloning"' not in source
            or '"languages/portuguese/tokenizer.json"' not in source):
        raise ValueError("portuguese_public_model_provenance")
    if publisher_file is not None:
        with publisher_file.open("rb") as stream:
            raw = stream.read(PUBLIC_PORTUGUESE_BYTES + 1)
        if len(raw) != PUBLIC_PORTUGUESE_BYTES or hashlib.sha256(raw).hexdigest() != PUBLIC_PORTUGUESE_DIGEST:
            raise ValueError("portuguese_public_model_bytes")
    cases = []
    for field, value in expected.items():
        lines = [line for line in source.splitlines() if line == field + ' = "' + value + '"']
        if len(lines) != 1:
            raise ValueError("portuguese_public_model_declaration")
        cases.extend(strict_public_declaration_cases(
            "portuguese_public_" + ("revision" if field.endswith("REVISION") else "digest"),
            POCKET_PORTUGUESE_SCRIPT, field, value, lines[0], alternate_digest))
    proof = json.loads(verified_public_object(POCKET_FLOW_EVIDENCE_BLOB, "blob"))
    field = "baseline_wrapper_and_mediapipe_factory_ref"
    if proof[field] != POCKET_FLOW_BASELINE_COMMIT:
        raise ValueError("pocket_flow_baseline_declaration")
    commit = verified_public_object(POCKET_FLOW_BASELINE_COMMIT, "commit")
    if not re.match(rb"tree [0-9a-f]{40}\n", commit):
        raise ValueError("pocket_flow_baseline_object")
    exact = '  "' + field + '": "' + POCKET_FLOW_BASELINE_COMMIT + '",'
    cases.extend(strict_public_declaration_cases(
        "pocket_flow_baseline", POCKET_FLOW_EVIDENCE_PATH, field,
        POCKET_FLOW_BASELINE_COMMIT, exact, alternate_digest))
    return cases


def isolated_environment():
    environment = {key: value for key, value in os.environ.items()
                   if not key.startswith(("GIT_", "GITLEAKS_"))}
    environment.update(GIT_CONFIG_NOSYSTEM="1", GIT_CONFIG_GLOBAL=os.devnull,
                       GIT_AUTHOR_NAME="Scanner fixture", GIT_AUTHOR_EMAIL="fixture@example.invalid",
                       GIT_COMMITTER_NAME="Scanner fixture", GIT_COMMITTER_EMAIL="fixture@example.invalid")
    return environment


def quiet(command, directory, environment, timeout=10):
    result = subprocess.run(command, cwd=directory, env=environment,
                            capture_output=True, text=True, timeout=timeout)
    if result.returncode:
        raise RuntimeError("fixture_command_failed")
    return result.stdout.strip()


def scan_case(scanner, config, parent, environment, name, path, line, expected, expected_line=2):
    directory = parent / name
    directory.mkdir()
    quiet(["git", "init", "--quiet", "--template="], directory, environment)
    target = directory / path
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_text("{\n" + line + '\n  "kind": "synthetic scanner fixture"\n}\n', encoding="utf-8")
    quiet(["git", "add", "--", path], directory, environment)
    quiet(["git", "-c", "commit.gpgsign=false", "commit", "--quiet", "-m", "Scanner fixture"], directory, environment)
    commit = quiet(["git", "rev-parse", "HEAD"], directory, environment)
    report = parent / (name + ".json")
    result = subprocess.run(
        [str(scanner), "git", "--config", str(config), "--redact=100", "--no-banner", "--no-color",
         "--report-format=json", "--report-path", str(report), "--log-opts=" + HISTORY_OPTIONS, "."],
        cwd=directory, env=environment, capture_output=True, text=True, timeout=30)
    findings = json.loads(report.read_text(encoding="utf-8"))
    if not isinstance(findings, list):
        raise ValueError("scanner_report_shape")
    observed = len(findings)
    redacted = all(item.get("Secret") == "REDACTED" and "REDACTED" in item.get("Match", "")
                   for item in findings)
    identity = all(item.get("RuleID") == "generic-api-key" and item.get("File") == path
                   and item.get("StartLine") == expected_line and item.get("Commit") == commit for item in findings)
    passed = observed == expected and result.returncode == (1 if expected else 0) and redacted and identity
    return {"case": name, "expectedFindings": expected, "observedFindings": observed,
            "exitCode": result.returncode, "redacted": redacted,
            "exactFindingIdentity": identity, "passed": passed}


def validate_batch_findings(cases, commits, findings, exit_code):
    """Account for every finding by its independent root commit, rule and line."""
    if (not isinstance(findings, list) or len(commits) != len(cases)
            or len(set(commits.values())) != len(cases)):
        raise ValueError("scanner_batch_identity")
    by_commit = {identity: [] for identity in commits.values()}
    for finding in findings:
        if (not isinstance(finding, dict) or finding.get("Commit") not in by_commit
                or not isinstance(finding.get("Match"), str)):
            raise ValueError("scanner_batch_unaccounted_finding")
        by_commit[finding["Commit"]].append(finding)
    expected_exit = 1 if any(case["expected"] for case in cases) else 0
    results = []
    for case in cases:
        observed = by_commit[commits[case["name"]]]
        identities = sorted((item.get("RuleID"), item.get("StartLine")) for item in observed)
        expected = sorted(tuple(item) for item in case["expected"])
        redacted = all(item.get("Secret") == "REDACTED" and "REDACTED" in item["Match"]
                       for item in observed)
        identity = identities == expected and all(item.get("File") == case["path"] for item in observed)
        passed = identity and redacted and exit_code == expected_exit
        results.append({"case": case["name"], "expectedFindings": len(expected),
                        "observedFindings": len(observed), "exitCode": exit_code,
                        "redacted": redacted, "exactFindingIdentity": identity,
                        "passed": passed})
    return results


def scan_case_batch(scanner, config, parent, environment, cases):
    """Scan isolated root commits together, retaining each case's full identity.

    Fast-import creates one independent history for each fixture; no case inherits
    another case's files. The unchanged history options scan every fixture ref.
    This avoids thousands of scanner startups without skipping any controls.
    """
    if not cases or len(cases) > 10000 or len({case["name"] for case in cases}) != len(cases):
        raise ValueError("scanner_batch_cases")
    directory = parent / "batch"
    directory.mkdir()
    quiet(["git", "init", "--quiet", "--template="], directory, environment)
    marks = parent / "batch-marks"
    stream = bytearray()
    for index, case in enumerate(cases, 1):
        if (not re.fullmatch(r"[a-zA-Z0-9_-]+", case["name"])
                or not case["path"] or case["path"].startswith("/")
                or ".." in Path(case["path"]).parts or "\x00" in case["path"]):
            raise ValueError("scanner_batch_case_path")
        raw = ("{\n" + case["line"] + '\n  "kind": "synthetic scanner fixture"\n}\n').encode()
        message = case["name"].encode()
        stream.extend((f"commit refs/heads/control-{index}\nmark :{index}\n"
                       "committer Scanner fixture <fixture@example.invalid> 1 +0000\n"
                       f"data {len(message)}\n").encode())
        stream.extend(message + b"\n")
        stream.extend(("M 100644 inline " + json.dumps(case["path"], ensure_ascii=True)
                       + f"\ndata {len(raw)}\n").encode())
        stream.extend(raw + b"\n\n")
        if len(stream) > 64 * 1024 * 1024:
            raise ValueError("scanner_batch_input_budget")
    result = subprocess.run(["git", "fast-import", "--quiet", "--export-marks=" + str(marks)],
                            cwd=directory, env=environment, input=bytes(stream),
                            capture_output=True, timeout=30)
    if result.returncode:
        raise ValueError("scanner_batch_import")
    imported = {}
    for row in marks.read_text(encoding="ascii").splitlines():
        match = re.fullmatch(r":([1-9][0-9]*) ([0-9a-f]{40})", row)
        if not match or int(match[1]) in imported:
            raise ValueError("scanner_batch_marks")
        imported[int(match[1])] = match[2]
    if set(imported) != set(range(1, len(cases) + 1)):
        raise ValueError("scanner_batch_missing_commit")
    roots = quiet(["git", "rev-list", "--all", "--parents"], directory, environment).splitlines()
    if len(roots) != len(cases) or set(roots) != set(imported.values()):
        raise ValueError("scanner_batch_history_scope")
    report = parent / "batch-findings.json"
    result = subprocess.run(
        [str(scanner), "git", "--config", str(config), "--redact=100", "--no-banner", "--no-color",
         "--report-format=json", "--report-path", str(report), "--log-opts=" + HISTORY_OPTIONS, "."],
        cwd=directory, env=environment, capture_output=True, timeout=120)
    if report.stat().st_size > 16 * 1024 * 1024:
        raise ValueError("scanner_batch_report_budget")
    findings = json.loads(report.read_text(encoding="utf-8"))
    commits = {case["name"]: imported[index] for index, case in enumerate(cases, 1)}
    return validate_batch_findings(cases, commits, findings, result.returncode)


def recovery_declaration_cases(alternate_digest):
    """Every new public declaration retains path/value/field/neighbor controls."""
    declarations = _recovery_pins.verified_declarations(ROOT, verified_public_object)
    cases = []
    adjacent = '"apiKey": "' + alternate_digest + '",'

    def append(name, path, line, rules=(), number=2):
        cases.append({"name": name, "path": path, "line": line,
                      "expected": [(rule, number) for rule in rules]})

    for declaration in declarations:
        name = "recovery_" + declaration["id"]
        path, field, value = declaration["inventory"], declaration["field"], declaration["value"]
        if declaration["syntax"] == "json":
            # A harmless neighboring property prevents the existing whole-line
            # source-file rule from masking a missing new match-scoped pin.
            line = json.dumps(field) + ": " + json.dumps(value) + ', "controlContext": true,'
            rules = sorted({witness["rule"] for witness in declaration["witnesses"]})
            append(name + "_exact", path, line)
            append(name + "_path", path + ".other", line, rules)
            append(name + "_value", path, line.replace(value, alternate_digest[:len(value)], 1), rules)
            append(name + "_field", path, line.replace(json.dumps(field), '"other_api_key"', 1),
                   ("generic-api-key",))
            append(name + "_same_line_after", path, line + " " + adjacent, ("generic-api-key",))
            append(name + "_same_line_before", path, adjacent + " " + line, ("generic-api-key",))
            append(name + "_next_line", path, line + "\n" + adjacent, ("generic-api-key",), 3)
            append(name + "_previous_line", path, adjacent + "\n" + line, ("generic-api-key",))
        elif declaration["syntax"] == "python-assignment":
            line = declaration["exact"]
            append(name + "_exact", path, line)
            append(name + "_path", path + ".other", line, ("generic-api-key",))
            append(name + "_value", path, 'names = ["api_key", "' + alternate_digest + '"]',
                   ("generic-api-key",))
            append(name + "_field", path, line.replace("names", "other_names", 1), ("generic-api-key",))
            append(name + "_prefix", path, "unrelated " + line, ("generic-api-key",))
            append(name + "_suffix", path, line + " # unrelated", ("generic-api-key",))
            append(name + "_same_line_after", path, line + " " + adjacent, ("generic-api-key",) * 2)
            append(name + "_same_line_before", path, adjacent + " " + line, ("generic-api-key",) * 2)
            append(name + "_next_line", path, line + "\n" + adjacent, ("generic-api-key",), 3)
            append(name + "_previous_line", path, adjacent + "\n" + line, ("generic-api-key",))
        else:
            raise ValueError("recovery_scanner_syntax")
        for index, exact in enumerate(declaration["exact_lines"]):
            append(name + "_original_" + str(index), path, exact)

    # Preserve the two unproven declarations as real negative controls. Reading
    # their closed original identities grants no exemption and emits no values.
    raw = (ROOT / _recovery_pins.REGISTRY_PATH).read_bytes()
    if (len(raw) != _recovery_pins.REGISTRY_BYTES
            or hashlib.sha256(raw).hexdigest() != _recovery_pins.REGISTRY_CHECKSUM):
        raise ValueError("recovery_registry_identity")
    for index, excluded in enumerate(json.loads(raw)["exclusions"]):
        document = json.loads(verified_public_object(excluded["object"], "blob"))
        value = document
        for part in excluded["pointer"]:
            value = value[part]
        line = json.dumps(excluded["field"]) + ": " + json.dumps(value)
        append("recovery_unproven_" + str(index), excluded["inventory"], line, ("generic-api-key",))
    return cases, len(declarations)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--scanner", required=True, type=Path)
    parser.add_argument("--config", type=Path, default=ROOT / ".gitleaks.toml")
    parser.add_argument("--report", type=Path)
    parser.add_argument("--litert-api-aar", type=Path,
                        help="Optionally reproduce the approved AAR-to-classes.jar byte proof")
    parser.add_argument("--recognition-model-root", type=Path,
                        help="Optionally verify publisher token bytes in zipformer-en/ and zipformer-fr/")
    parser.add_argument("--alignment-tokens", type=Path,
                        help="Optionally reproduce the pinned public multilingual vocabulary byte proof")
    parser.add_argument("--portuguese-tokenizer", type=Path,
                        help="Optionally reproduce the pinned public Portuguese tokenizer byte proof")
    args = parser.parse_args()
    scanner, config = args.scanner.resolve(), args.config.resolve()
    summary = {"scannerVersion": VERSION, "cases": [], "passed": False}
    environment = isolated_environment()
    try:
        if quiet([str(scanner), "version"], ROOT, environment, timeout=5) != VERSION:
            raise ValueError("scanner_version")
        summary["configSha256"] = hashlib.sha256(config.read_bytes()).hexdigest()
        known_digest = model_digest()
        alternate_digest = hashlib.sha256(b"unapproved model-file regression fixture").hexdigest()
        exact_line = '  "tokens.txt": "' + known_digest + '",'
        calibration_line = calibration_order_line()
        alternate_calibration = re.sub(r'"[^"]+"', '"' + alternate_digest + '"', calibration_line, count=1)
        mockk_line = mockk_dependency_line()
        alternate_mockk = f'    "{MOCKK_ARTIFACT}": "{alternate_digest}",'
        waveform_line = waveform_model_line(known_digest)
        alternate_waveform = waveform_line.replace(known_digest, alternate_digest)
        compose_line = compose_dependency_line()
        alternate_compose = '    "apiArtifactSha256": "' + alternate_digest + '"'
        nearby_api_key = '    "apiKey": "' + alternate_digest + '",'
        cases = [
            ("exact_evidence", EVIDENCE_PATH, exact_line, 0),
            ("existing_native_harness", NATIVE_PATH, exact_line, 0),
            ("different_checksum", EVIDENCE_PATH, '  "tokens.txt": "' + alternate_digest + '",', 1),
            ("different_path", EVIDENCE_PATH.replace("native-qnn.json", "other-native-qnn.json"), exact_line, 1),
            ("different_field", EVIDENCE_PATH, '  "tokens_other.txt": "' + known_digest + '",', 1),
            ("trailing_content", EVIDENCE_PATH, exact_line + ' "extra": true,', 1),
            ("calibration_exact_declaration", CALIBRATION_PATH, calibration_line, 0),
            ("calibration_historical_v3", CALIBRATION_PATH, re.sub(r'v[0-9]+"$', 'v3"', calibration_line), 0),
            ("calibration_unreviewed_version", CALIBRATION_PATH, re.sub(r'v[0-9]+"$', 'v99"', calibration_line), 1),
            ("calibration_different_value", CALIBRATION_PATH, alternate_calibration, 1),
            ("calibration_different_path", CALIBRATION_PATH.replace("VoiceCpuCalibrationProtocol.kt", "OtherCalibrationProtocol.kt"), calibration_line, 1),
            ("calibration_different_field", CALIBRATION_PATH, calibration_line.replace("ORDER_KEY", "OTHER_KEY"), 1),
            ("calibration_trailing_content", CALIBRATION_PATH, calibration_line + " // unrelated trailing content", 1),
            ("calibration_prefix_content", CALIBRATION_PATH, "private " + calibration_line.lstrip(), 1),
            ("calibration_secret_after", CALIBRATION_PATH, calibration_line + "\n" + alternate_calibration, 1, 3),
            ("calibration_secret_before", CALIBRATION_PATH, alternate_calibration + "\n" + calibration_line, 1),
            ("mockk_exact_declaration", MOCKK_EVIDENCE_PATH, mockk_line, 0),
            ("mockk_different_value", MOCKK_EVIDENCE_PATH, alternate_mockk, 1),
            ("mockk_different_path", MOCKK_EVIDENCE_PATH.replace("combined-host-source-tests.json", "other-host-source-tests.json"), mockk_line, 1),
            ("mockk_different_field", MOCKK_EVIDENCE_PATH, mockk_line.replace(MOCKK_ARTIFACT, "other-agent-api-jvm-1.14.11.jar"), 1),
            ("mockk_trailing_content", MOCKK_EVIDENCE_PATH, mockk_line + ' "extra": true,', 1),
            ("mockk_prefix_content", MOCKK_EVIDENCE_PATH, '"extra": true, ' + mockk_line.lstrip(), 1),
            ("mockk_secret_after", MOCKK_EVIDENCE_PATH, mockk_line + "\n" + alternate_mockk, 1, 3),
            ("mockk_secret_before", MOCKK_EVIDENCE_PATH, alternate_mockk + "\n" + mockk_line, 1),
            ("waveform_exact_declaration", WAVEFORM_EVIDENCE_PATH, waveform_line, 0),
            ("waveform_different_value", WAVEFORM_EVIDENCE_PATH, alternate_waveform, 1),
            ("waveform_different_path", WAVEFORM_EVIDENCE_PATH.replace("single-cpu-waveform-validation.json", "other-cpu-waveform-validation.json"), waveform_line, 1),
            ("waveform_different_field", WAVEFORM_EVIDENCE_PATH, waveform_line.replace("tokens.txt", "tokens_other.txt"), 1),
            ("waveform_trailing_content", WAVEFORM_EVIDENCE_PATH, waveform_line + ' "extra": true,', 1),
            ("waveform_prefix_content", WAVEFORM_EVIDENCE_PATH, '"extra": true, ' + waveform_line.lstrip(), 1),
            ("waveform_secret_after", WAVEFORM_EVIDENCE_PATH, waveform_line + "\n" + alternate_waveform, 1, 3),
            ("waveform_secret_before", WAVEFORM_EVIDENCE_PATH, alternate_waveform + "\n" + waveform_line, 1),
            ("compose_exact_declaration", COMPOSE_EVIDENCE_PATH, compose_line, 0),
            ("compose_different_value", COMPOSE_EVIDENCE_PATH, alternate_compose, 1),
            ("compose_different_path", COMPOSE_EVIDENCE_PATH.replace("-task.json", "-other.json"), compose_line, 1),
            ("compose_different_field", COMPOSE_EVIDENCE_PATH, compose_line.replace("apiArtifactSha256", "apiKey"), 1),
            ("compose_trailing_content", COMPOSE_EVIDENCE_PATH, compose_line + ', "extra": true,', 1),
            ("compose_prefix_content", COMPOSE_EVIDENCE_PATH, '"extra": true, ' + compose_line.lstrip(), 1),
            ("compose_secret_after", COMPOSE_EVIDENCE_PATH, compose_line + "\n" + nearby_api_key, 1, 3),
            ("compose_secret_before", COMPOSE_EVIDENCE_PATH, nearby_api_key + "\n" + compose_line, 1),
        ]
        for name, path, digest in PUBLIC_WRAPPER_DECLARATIONS:
            cases.extend(exact_declaration_cases(
                name, path, "scripts/scan_secret_history.sh", digest, alternate_digest))
        cases.extend(kotlin_api_dependency_cases(alternate_digest))
        cases.extend(exact_declaration_cases(
            "pronunciation_tokens", PRONUNCIATION_EVIDENCE_PATH, "tokens_txt", known_digest, alternate_digest))
        cases.extend(adaptive_context_label_cases(alternate_digest))
        summary["adaptiveContextLabelSourceVerified"] = True
        trace = json.loads((ROOT / ROUTING_FIXTURE_PATH).read_text(encoding="utf-8"))
        routing_digests = sorted({row["key"] for run in trace["runs"] for row in run["requirements"]})
        if len(routing_digests) != 2 or not all(re.fullmatch(r"[a-f0-9]{64}", digest) for digest in routing_digests):
            raise ValueError("routing_requirement_identifiers")
        for index, digest in enumerate(routing_digests, 1):
            cases.extend(exact_declaration_cases(
                f"routing_requirement_{index}", ROUTING_FIXTURE_PATH, "key", digest, alternate_digest))
        cases.extend(pr_repair_log_label_cases(alternate_digest))
        summary["prRepairLogLabelSourceVerified"] = True
        cases.extend(release_153_declaration_cases(alternate_digest))
        summary["release153PublicDeclarationRolesVerified"] = 5
        cases.extend(retained_architecture_declaration_cases(ROOT, verified_public_object, alternate_digest))
        cases.extend(_architecture_pins.december_11_declaration_cases(verified_public_object, alternate_digest))
        summary["december11HistoricalSourcePinsVerified"] = (
            len(_architecture_pins.DECEMBER_11_MANIFEST_PINS) + len(_architecture_pins.DECEMBER_11_GOVERNOR_PINS))
        summary["architectureSourcePinsVerified"] = (
            len(_architecture_pins.MANIFEST_PINS) + len(_architecture_pins.EVIDENCE_PINS)
            + len(_architecture_pins.CURRENT_EVIDENCE_PINS))
        cases.extend(outer_evidence_cases(alternate_digest))
        cases.extend(estimate_declaration_cases(alternate_digest))
        cases.extend(context_estimate_declaration_cases(alternate_digest))
        cases.extend(pocket_declaration_cases(alternate_digest, args.litert_api_aar))
        summary["pocketDependencyArchiveBytesVerified"] = args.litert_api_aar is not None
        cases.extend(recognition_declaration_cases(alternate_digest, args.recognition_model_root))
        summary["recognitionArtifactBytesVerified"] = args.recognition_model_root is not None
        cases.extend(reviewed_declaration_cases(alternate_digest, args.alignment_tokens))
        summary["alignmentArtifactBytesVerified"] = args.alignment_tokens is not None
        cases.extend(portuguese_phoneme_declaration_cases(alternate_digest))
        summary["portuguesePhonemeDigestsReproduced"] = 6
        summary["portugueseEvidenceRowsReproduced"] = 14
        cases.extend(portuguese_public_reference_cases(alternate_digest, args.portuguese_tokenizer))
        summary["portuguesePublisherBytesVerified"] = args.portuguese_tokenizer is not None
        cases.extend(architecture_declaration_cases(alternate_digest))
        summary["architectureSourceFingerprintsVerified"] = 13
        cases.extend(december_14_declaration_cases(alternate_digest))
        summary["december14PublicMetadataLinesVerified"] = 42
        summary["december14CompiledClassBytesReproduced"] = False
        summary["retainedControlCount"] = len(cases)
        batched = [{"name": case[0], "path": case[1], "line": case[2],
                    "expected": [("generic-api-key", case[4] if len(case) > 4 else 2)] * case[3]}
                   for case in cases]
        recovery_cases, count = recovery_declaration_cases(alternate_digest)
        batched.extend(recovery_cases)
        summary["recoveryPublicDeclarationsVerified"] = count
        summary["recoveryUnprovenDeclarationsStillDetected"] = 2
        summary["controlIsolation"] = "independent root commit and exact finding identity per case"
        if len({case["name"] for case in batched}) != len(batched):
            raise ValueError("duplicate_scanner_case")
        with tempfile.TemporaryDirectory(prefix="gitleaks-model-pin-") as temporary:
            parent = Path(temporary)
            summary["cases"] = scan_case_batch(scanner, config, parent, environment, batched)
        summary["passed"] = all(case["passed"] for case in summary["cases"])
    except (OSError, ValueError, KeyError, TypeError, SyntaxError, RuntimeError, subprocess.TimeoutExpired,
            ElementTree.ParseError, zipfile.BadZipFile):
        # Child output and exception text can contain the fixture values.
        summary["error"] = "scanner_fixture_validation_failed"
    if args.report:
        args.report.write_text(json.dumps(summary, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(summary, sort_keys=True))
    return 0 if summary["passed"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
