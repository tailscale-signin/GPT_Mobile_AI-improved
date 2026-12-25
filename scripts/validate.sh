#!/usr/bin/env bash
# Stable local/CI validation entry point. Use `provenance` to require a qualified QNN dispatch build.
set -euo pipefail

# Local validation follows CI: optional ObjectBox build telemetry stays off.
export OBX_DISABLE_ANALYTICS="${OBX_DISABLE_ANALYTICS:-true}"

TASK="${1:-all}"
GRADLE=(./gradlew --no-daemon --stacktrace)

run_resources() {
    python3 scripts/check_android_resources.py
    python3 scripts/generate_app_icon.py --check
    python3 scripts/check_qnn_provenance.py
}

# Provision explicitly before invoking Gradle. The verified cache works offline;
# an air-gapped host can seed it with provision_memory_model.py --file PATH.
case "$TASK" in
    all|test|lint|build) python3 scripts/provision_memory_model.py ;;
esac

case "$TASK" in
    all)
        run_resources
        "${GRADLE[@]}" :core-domain:jvmTest :caption-core:jvmTest :app:testDebugUnitTest :app:lintDebug assembleDebug
        python3 scripts/check_local_runtime_apk.py app/build/outputs/apk/debug/*.apk
        python3 scripts/check_no_telemetry.py app/build/outputs/apk/debug/*.apk
        ;;
    resources)
        run_resources
        ;;
    test)
        "${GRADLE[@]}" :core-domain:jvmTest :caption-core:jvmTest :app:testDebugUnitTest
        ;;
    lint)
        "${GRADLE[@]}" :app:lintDebug
        ;;
    build)
        "${GRADLE[@]}" assembleDebug
        python3 scripts/check_local_runtime_apk.py app/build/outputs/apk/debug/*.apk
        python3 scripts/check_no_telemetry.py app/build/outputs/apk/debug/*.apk
        ;;
    provenance)
        python3 scripts/check_qnn_provenance.py
        ;;
    *)
        echo "Unknown validation target: $TASK" >&2
        echo "Usage: bash scripts/validate.sh [all|resources|test|lint|build|provenance]" >&2
        exit 2
        ;;
esac
