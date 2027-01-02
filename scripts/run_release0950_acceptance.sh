#!/usr/bin/env bash
set -euo pipefail
acceptance_output=app/build/acceptance-0950
mkdir -p "$acceptance_output"
# CI builds one APK pair. Both suites run on each API. Only the joined evidence can pass.
shard=${ACCEPTANCE_SHARD:-all}
case "$shard" in
  all|library|interface) ;;
  *) echo "Unknown acceptance shard" >&2; exit 2 ;;
esac
if [[ "${1:-}" == --verify ]]; then
  for suite in library interface; do
    test "$(cat "$acceptance_output/$suite.receipt")" = "$GITHUB_SHA/$ACCEPTANCE_EMULATOR_API/$suite"
  done
else
# Preserve the original status while retaining evidence even when preparation
# fails before any instrumentation starts. Never clear away boot/setup ANRs.
capture_acceptance_diagnostics() {
  acceptance_exit=$?
  trap - EXIT
  set +e
  timeout 10s adb logcat -d > "$acceptance_output/exit-logcat.txt"
  timeout 10s adb shell dumpsys window -a > "$acceptance_output/window-state.txt"
  timeout 10s adb shell dumpsys activity processes > "$acceptance_output/process-state.txt"
  timeout 10s adb shell dumpsys activity lastanr > "$acceptance_output/last-anr.txt"
  exit "$acceptance_exit"
}
trap capture_acceptance_diagnostics EXIT
timeout 10s adb logcat -d > "$acceptance_output/boot-logcat.txt"
application_apk=$(python3 scripts/select_android_test_apk.py app/build/intermediates/apk/debug --application-id dev.melo.gptmobile.improved --abi x86_64)
instrumentation_apk=$(python3 scripts/select_android_test_apk.py app/build/intermediates/apk/androidTest/debug --application-id dev.melo.gptmobile.improved.test)
# The API 36 Google launcher timed out binding its notification listener
# during native library installation. Drain boot callbacks before that load.
if [[ "${ACCEPTANCE_EMULATOR_API:-}" == 36 && "${ACCEPTANCE_EMULATOR_TARGET:-}" == google_apis ]]; then
  python3 scripts/prepare_emulator_ui.py --before-install --output "$acceptance_output/emulator-install.json"
fi
# AGP marks IDE-targeted APKs test-only; both installs are confined to this emulator.
adb install -r -t "$application_apk"
adb install -r -t "$instrumentation_apk"
python3 scripts/prepare_emulator_ui.py --output "$acceptance_output/emulator-ui.json"
# Constrain the display with the lightweight test HOME in the foreground.
# Keep the stock launcher's QuickStep service available to SystemUI's taskbar.
adb shell wm size 640x1280
adb shell wm density 320
adb shell settings put system font_scale 2.0
python3 scripts/prepare_emulator_ui.py --settle-display --output "$acceptance_output/emulator-display.json"
timeout 10s adb logcat -d > "$acceptance_output/setup-logcat.txt"
adb shell pm list instrumentation > "$acceptance_output/instrumentations.txt"
# Gradle's connected-test cleanup uninstalls the app. Run explicit named cases
# directly, validate their actual protocol packets, then collect private files.
set +e
if [[ "$shard" == all || "$shard" == library ]]; then
# Keep host evidence even when the guest stops responding. Restrict process
# output to emulator counters and never record command lines or environments.
record_emulator_host() {
  {
    printf 'phase=%s time=%s\n' "$1" "$(date -u +%FT%TZ)"
    awk '/^MemAvailable:|^SwapFree:/' /proc/meminfo
    df -Pk . | awk 'NR==2 { print "workspace_available_kib=" $4 }'
    if [ -r /sys/fs/cgroup/memory.events ]; then
      awk '/^oom / || /^oom_kill /' /sys/fs/cgroup/memory.events
    fi
    ps -eo comm=,stat=,rss=,pcpu= | awk '/^(qemu-system|emulator)/ {print "emulator_state=" $2, "rss_kib=" $3, "cpu_pct=" $4; seen=1} END {if(!seen) print "emulator_state=unobserved"}'
  } >> "$acceptance_output/response-actions-host.txt" 2>/dev/null
}
record_emulator_host before
# Exercise selection on a fresh guest, before other suites can leave focus or windows behind.
# If the emulator disappears during selection, the exit trap cannot read its buffers.
# Capture only runner events and crashes. Keep this bounded independently of the tests.
timeout -k 3s 185s adb logcat -T 1 -v threadtime TestRunner:I ResponseSelection:I AndroidRuntime:E libc:F DEBUG:F Watchdog:W lmkd:I lowmemorykiller:I InputDispatcher:W SurfaceFlinger:E '*:S' \
  > "$acceptance_output/response-actions-live.txt" 2>&1 &
response_log_pid=$!
timeout 180s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.presentation.ui.chat.ResponseActionsInstrumentedTest dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/response-actions-instrumentation.txt"
response_actions_status=${PIPESTATUS[0]}
record_emulator_host after
kill "$response_log_pid" 2>/dev/null || :
wait "$response_log_pid" 2>/dev/null || :
if [ "$response_actions_status" -ne 0 ] && ! timeout 5s adb shell true >/dev/null 2>&1; then
  # Further device calls cannot produce evidence. Preserve the instrumentation
  # failure even when the normal end-of-run logcat command would time out.
  echo "Lost the emulator during response actions (status $response_actions_status)" >&2
  exit "$response_actions_status"
fi
timeout 180s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.presentation.ui.chat.EditorialPhotoInstrumentedTest dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/editorial-photo-instrumentation.txt"
editorial_photo_status=${PIPESTATUS[0]}
timeout 180s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.presentation.ui.chat.GitHubQuestionCardInstrumentedTest dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/question-card-instrumentation.txt"
question_card_status=${PIPESTATUS[0]}
timeout 180s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.presentation.ui.setting.Release0950InstrumentedTest#planEditorAppliesStepsAtCompactWidthLargeFontAndRtl dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/editor-instrumentation.txt"
editor_status=${PIPESTATUS[0]}
timeout 180s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.data.telemetry.tool.StatisticsPerformanceInstrumentedTest#catalogParseAndStatisticsOverheadProduceMeasuredEvidence dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/performance-instrumentation.txt"
performance_status=${PIPESTATUS[0]}
timeout 180s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.data.memory.MemoryDurabilityInstrumentedTest dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/memory-durability-instrumentation.txt"
memory_status=${PIPESTATUS[0]}
# Exercise the packaged tokenizer and vector-index JNI on both emulator matrices.
# A separate minified native-smoke workflow is not acceptance for this device receipt.
timeout 240s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.data.memory.LocalSemanticMemoryInstrumentedTest#nativeIndexSurvivesReopenAndHonorsScopeAndDeletion dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/native-memory-instrumentation.txt"
native_memory_status=${PIPESTATUS[0]}
timeout 180s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.data.agent.ToolCallBudgetFenceInstrumentedTest dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/tool-budget-fence-instrumentation.txt"
tool_budget_fence_status=${PIPESTATUS[0]}
# Execute the real Room migration and transaction regressions on each device;
# compiling their test APK does not establish database or privacy persistence.
timeout 180s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.data.database.PrivacyModeMigrationInstrumentedTest dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/privacy-migration-instrumentation.txt"
privacy_migration_status=${PIPESTATUS[0]}
timeout 240s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.data.database.AgentPersistenceDaoInstrumentedTest dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/agent-persistence-instrumentation.txt"
agent_persistence_status=${PIPESTATUS[0]}
timeout 240s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.data.backup.DebugOffRestoreInstrumentedTest dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/backup-restore-instrumentation.txt"
backup_restore_status=${PIPESTATUS[0]}
# Verify persisted per-profile schemas, live permission fencing and restart reuse
# on SQLite. A host-only metadata inspection cannot qualify these boundaries.
timeout 240s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.data.agent.tool.ProfileToolRegistryTest dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/profile-tool-registry-instrumentation.txt"
profile_tool_registry_status=${PIPESTATUS[0]}
timeout 120s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.data.agent.IntelligenceRestoreInstrumentedTest dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/intelligence-restore-instrumentation.txt"
intelligence_restore_status=${PIPESTATUS[0]}
timeout 120s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.data.agent.IssueRecoveryInstrumentedTest dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/issue-recovery-instrumentation.txt"
issue_recovery_status=${PIPESTATUS[0]}
timeout 240s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.presentation.ui.home.PlatformPickerInstrumentedTest dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/picker-instrumentation.txt"
picker_status=${PIPESTATUS[0]}
timeout 180s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.presentation.ui.home.GatewayProfileCardInstrumentedTest dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/gateway-profile-card-instrumentation.txt"
gateway_profile_card_status=${PIPESTATUS[0]}
timeout 180s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.presentation.ui.home.PrivacyProfileSelectionInstrumentedTest dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/privacy-profile-selection-instrumentation.txt"
privacy_profile_selection_status=${PIPESTATUS[0]}
timeout 180s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.presentation.ui.chat.BubbleActionMenuInstrumentedTest dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/bubble-actions-instrumentation.txt"
bubble_status=${PIPESTATUS[0]}
# The API 36 run reached case 33 of 36 at 175 s. Keep all gestures within the existing job deadline.
timeout 300s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.presentation.ui.chat.HighlightEditorInstrumentedTest dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/highlight-editor-instrumentation.txt"
highlight_editor_status=${PIPESTATUS[0]}
timeout 180s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.presentation.ui.chat.VoiceHighlightInstrumentedTest dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/voice-highlight-instrumentation.txt"
voice_highlight_status=${PIPESTATUS[0]}
timeout 180s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.presentation.ui.home.FavoriteVoiceJumpTest dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/favorite-voice-jump-instrumentation.txt"
favorite_voice_jump_status=${PIPESTATUS[0]}
# Each route must independently finish. A hung first test must not starve the
# remaining cases or obscure the stage that stopped progressing. Preserve both the
# combined report and the complete raw packets for each individual invocation.
mesh_class=dev.chungjungsoo.gptmobile.presentation.ui.chat.MeshChatEntryInstrumentedTest
mesh_chat_status=0
: > "$acceptance_output/mesh-chat-instrumentation.txt"
for route in single multi combined github research researchLanding gateway privateChat voiceTranscript delayedTranscriptCannotAcquireStudiosFromAPoppedEntry; do
  : > "$acceptance_output/mesh-chat-$route-instrumentation.txt"
  timeout 90s adb shell am instrument -w -r -e class "$mesh_class#$route" dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee -a "$acceptance_output/mesh-chat-$route-instrumentation.txt" "$acceptance_output/mesh-chat-instrumentation.txt"
  mesh_route_status=${PIPESTATUS[0]}
  if [ "$mesh_route_status" -ne 0 ]; then
    mesh_chat_status=$mesh_route_status
    echo "3D Studio route $route instrumentation exited $mesh_route_status"
    timeout 10s adb shell am force-stop dev.melo.gptmobile.improved
  fi
done
timeout 10s adb logcat -s MeshAcceptance:I TestRunner:I -d > "$acceptance_output/mesh-chat-progress.txt"
timeout 180s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.presentation.ui.setting.GitHubWorkspaceIsolationInstrumentedTest dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/github-workspace-isolation-instrumentation.txt"
github_workspace_isolation_status=${PIPESTATUS[0]}
timeout 180s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.presentation.ui.chat.InteractiveResponseInstrumentedTest dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/interactive-response-instrumentation.txt"
interactive_response_status=${PIPESTATUS[0]}
# Exercise the packaged JNI recognizer and installed models, including recovery after an invalid figure.
timeout 180s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.util.OfflinePhotoOcrInstrumentedTest dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/offline-photo-ocr-instrumentation.txt"
offline_photo_ocr_status=${PIPESTATUS[0]}
timeout 180s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.presentation.ui.chat.ResearchRunOptionsInstrumentedTest dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/research-options-instrumentation.txt"
research_options_status=${PIPESTATUS[0]}
timeout 180s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.presentation.ui.chat.ResearchWindowsInstrumentedTest dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/research-windows-instrumentation.txt"
research_windows_status=${PIPESTATUS[0]}
timeout 180s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.presentation.ui.research.ResearchReportInstrumentedTest dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/research-chart-instrumentation.txt"
research_chart_status=${PIPESTATUS[0]}
timeout 180s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.presentation.ui.setting.BatchResearchPickerInstrumentedTest dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/batch-research-instrumentation.txt"
batch_research_status=${PIPESTATUS[0]}
timeout 420s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.presentation.ui.setting.BatchExplorerInstrumentedTest dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/batch-explorer-instrumentation.txt"
batch_explorer_status=${PIPESTATUS[0]}
# Require device receipts for suggestion lifecycle and inference diagnostics.
timeout 180s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.presentation.ui.chat.ComposerPredictionInstrumentedTest dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/composer-prediction-instrumentation.txt"
composer_prediction_status=${PIPESTATUS[0]}
timeout 180s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.presentation.ui.chat.ReplySuggestionsInstrumentedTest dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/reply-suggestions-instrumentation.txt"
reply_suggestions_status=${PIPESTATUS[0]}
timeout 180s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.presentation.ui.chat.InferenceOriginInstrumentedTest dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/inference-origin-instrumentation.txt"
inference_origin_status=${PIPESTATUS[0]}
timeout 180s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.presentation.ui.setting.UltraProfileInstrumentedTest dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/ultra-profile-instrumentation.txt"
ultra_profile_status=${PIPESTATUS[0]}
fi
if [[ "$shard" == all || "$shard" == interface ]]; then
timeout 180s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.presentation.common.GlassBackdropInstrumentedTest dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/glass-instrumentation.txt"
glass_status=${PIPESTATUS[0]}
timeout 180s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.presentation.ui.chat.ComposerControlsInstrumentedTest dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/composer-controls-instrumentation.txt"
composer_status=${PIPESTATUS[0]}
timeout 420s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.presentation.ui.studio.StudioInteractionInstrumentedTest dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/studio-interaction-instrumentation.txt"
studio_interaction_status=${PIPESTATUS[0]}
timeout 120s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.presentation.ui.chat.PromptDeliveryInstrumentedTest dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/prompt-delivery-instrumentation.txt"
prompt_delivery_status=${PIPESTATUS[0]}
timeout 180s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatStartupContentInstrumentedTest dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/startup-content-instrumentation.txt"
startup_content_status=${PIPESTATUS[0]}
timeout 180s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatStartupTransitionInstrumentedTest dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/startup-transition-instrumentation.txt"
startup_transition_status=${PIPESTATUS[0]}
timeout 180s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.presentation.ui.chat.ConversationGlassInstrumentedTest dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/conversation-glass-instrumentation.txt"
conversation_glass_status=${PIPESTATUS[0]}
timeout 180s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.presentation.ui.chat.CombinedSettingsInstrumentedTest dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/combined-settings-instrumentation.txt"
combined_settings_status=${PIPESTATUS[0]}
timeout 180s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.presentation.ui.chat.CombinedFinalizationLifecycleInstrumentedTest dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/combined-finalization-instrumentation.txt"
combined_finalization_status=${PIPESTATUS[0]}
timeout 180s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.presentation.ui.workspace.GitHubWorkflowExecutionInstrumentedTest dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/github-workflow-execution-instrumentation.txt"
github_workflow_execution_status=${PIPESTATUS[0]}
timeout 180s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.presentation.ui.setting.GitHubExecutionDashboardInstrumentedTest dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/github-execution-dashboard-instrumentation.txt"
github_execution_dashboard_status=${PIPESTATUS[0]}
timeout 180s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.data.github.GitHubBoundTransportInstrumentedTest dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/github-bound-transport-instrumentation.txt"
github_bound_transport_status=${PIPESTATUS[0]}
# The suite requests both 320 dp and 600 dp layouts; the device must accommodate the wider one.
timeout 30s adb shell wm size 1200x2560
settings_home_display_status=$?
if [ "$settings_home_display_status" -eq 0 ]; then
  python3 scripts/prepare_emulator_ui.py --settle-display --size 1200x2560 --output "$acceptance_output/settings-home-display.json"
  settings_home_display_status=$?
fi
if [ "$settings_home_display_status" -ne 0 ]; then
  printf 'Settings Home 600 dp viewport setup failed (exit %s).\n' "$settings_home_display_status" >&2
fi
settings_home_status=125
if [ "$settings_home_display_status" -eq 0 ]; then
  timeout 240s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.presentation.ui.setting.SettingsHomeInstrumentedTest dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/settings-home-instrumentation.txt"
  settings_home_status=${PIPESTATUS[0]}
fi
timeout 30s adb shell wm size 640x1280
settings_home_restore_status=$?
if [ "$settings_home_restore_status" -eq 0 ]; then
  python3 scripts/prepare_emulator_ui.py --settle-display --output "$acceptance_output/settings-home-restore.json"
  settings_home_restore_status=$?
fi
if [ "$settings_home_restore_status" -ne 0 ]; then
  printf 'Settings Home 320 dp viewport restore failed (exit %s).\n' "$settings_home_restore_status" >&2
fi
# These device suites measure intermediate navigation, chat and voice translation frames.
navigation_setup_status=0
for navigation_scale in animator_duration_scale window_animation_scale transition_animation_scale; do
  timeout 30s adb shell settings put global "$navigation_scale" 1
  navigation_scale_status=$?
  if [ "$navigation_scale_status" -ne 0 ]; then
    navigation_setup_status=$navigation_scale_status
    printf 'Navigation animation setup failed for %s (exit %s).\n' "$navigation_scale" "$navigation_scale_status" >&2
  fi
done
navigation_motion_status=125
github_prompt_motion_status=125
chat_reply_interaction_status=125
horizon_visual_status=125
highlight_isolation_status=125
chat_bottom_scroll_status=125
if [ "$navigation_setup_status" -eq 0 ]; then
  timeout 180s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.presentation.navigation.NavigationMotionInstrumentedTest dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/navigation-motion-instrumentation.txt"
  navigation_motion_status=${PIPESTATUS[0]}
  timeout 180s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.presentation.ui.chat.GitHubPromptMotionInstrumentedTest dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/github-prompt-motion-instrumentation.txt"
  github_prompt_motion_status=${PIPESTATUS[0]}
  # API 36 reached case 16 of 17 at 277 s with the 19-theme, nine-route matrix.
  # Keep all methods and the job deadline. Reserve time for the final gestures.
  timeout 420s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatReplyInteractionInstrumentedTest dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/chat-reply-interaction-instrumentation.txt"
  chat_reply_interaction_status=${PIPESTATUS[0]}
  timeout 300s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.presentation.ui.chat.HorizonVisualInstrumentedTest dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/horizon-visual-instrumentation.txt"
  horizon_visual_status=${PIPESTATUS[0]}
  timeout 180s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.presentation.ui.chat.HighlightIsolationInstrumentedTest dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/highlight-isolation-instrumentation.txt"
  highlight_isolation_status=${PIPESTATUS[0]}
  timeout 180s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatBottomAutoScrollerInstrumentedTest dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/chat-bottom-scroll-instrumentation.txt"
  chat_bottom_scroll_status=${PIPESTATUS[0]}
fi
timeout 180s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.presentation.ui.voice.VoiceConversationInstrumentedTest dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/voice-conversation-instrumentation.txt"
voice_conversation_status=${PIPESTATUS[0]}
timeout 180s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.presentation.ui.voice.VoiceMicrophoneButtonInstrumentedTest dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/voice-microphone-instrumentation.txt"
voice_microphone_status=${PIPESTATUS[0]}
navigation_restore_status=0
for navigation_scale in animator_duration_scale window_animation_scale transition_animation_scale; do
  timeout 30s adb shell settings put global "$navigation_scale" 0
  navigation_scale_status=$?
  if [ "$navigation_scale_status" -ne 0 ]; then
    navigation_restore_status=$navigation_scale_status
    printf 'Navigation animation restore failed for %s (exit %s).\n' "$navigation_scale" "$navigation_scale_status" >&2
  fi
done
timeout 240s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.presentation.ui.chat.ResponseSwipeInstrumentedTest dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/response-swipe-instrumentation.txt"
swipe_status=${PIPESTATUS[0]}
timeout 240s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.presentation.ui.setting.AuditActionsInstrumentedTest dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/audit-actions-instrumentation.txt"
audit_actions_status=${PIPESTATUS[0]}
timeout 240s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.presentation.ui.setting.GitHubAiAuditControlsInstrumentedTest dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/github-ai-audit-instrumentation.txt"
audit_status=${PIPESTATUS[0]}
timeout 180s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.data.localmodel.NativeModelSourceInstrumentedTest dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/model-source-instrumentation.txt"
model_source_status=${PIPESTATUS[0]}
timeout 180s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.data.security.SecretVaultInstrumentedTest dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/secret-vault-instrumentation.txt"
secret_vault_status=${PIPESTATUS[0]}
timeout 180s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.presentation.ui.voice.LocalVoicePluginInstrumentedTest dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/local-voice-instrumentation.txt"
local_voice_status=${PIPESTATUS[0]}
timeout 180s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.presentation.ui.voice.VoiceEntryInstrumentedTest dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/voice-entry-instrumentation.txt"
voice_entry_status=${PIPESTATUS[0]}
timeout 180s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.presentation.ui.voice.VoiceMessageControlsInstrumentedTest dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/voice-message-controls-instrumentation.txt"
voice_message_controls_status=${PIPESTATUS[0]}
timeout 180s adb shell am instrument -w -r -e class dev.chungjungsoo.gptmobile.presentation.ui.voice.VoiceTranscriptInstrumentedTest dev.melo.gptmobile.improved.test/androidx.test.runner.AndroidJUnitRunner | tee "$acceptance_output/voice-transcript-instrumentation.txt"
voice_transcript_status=${PIPESTATUS[0]}
fi
set -e
timeout 10s adb logcat -d > "$acceptance_output/logcat.txt"
if [[ "$shard" == all || "$shard" == library ]]; then
adb exec-out run-as dev.melo.gptmobile.improved cat files/acceptance-0950-performance.json > "$acceptance_output/performance.json" || true
adb exec-out run-as dev.melo.gptmobile.improved cat files/acceptance-0950-editor.png > "$acceptance_output/editor-rtl-200-percent.png" || true
adb exec-out run-as dev.melo.gptmobile.improved cat files/acceptance-0950-plan-dialog.png > "$acceptance_output/plan-dialog-rtl-200-percent.png" || true
for picker_theme in light dark-rtl; do
  adb exec-out run-as dev.melo.gptmobile.improved cat "files/picker-$picker_theme-200-percent.png" > "$acceptance_output/picker-$picker_theme-200-percent.png"
done
if [ "$privacy_migration_status" -ne 0 ]; then exit "$privacy_migration_status"; fi
if [ "$agent_persistence_status" -ne 0 ]; then exit "$agent_persistence_status"; fi
if [ "$backup_restore_status" -ne 0 ]; then exit "$backup_restore_status"; fi
if [ "$intelligence_restore_status" -ne 0 ]; then exit "$intelligence_restore_status"; fi
if [ "$issue_recovery_status" -ne 0 ]; then exit "$issue_recovery_status"; fi
if [ "$profile_tool_registry_status" -ne 0 ]; then exit "$profile_tool_registry_status"; fi
if [ "$bubble_status" -ne 0 ]; then exit "$bubble_status"; fi
if [ "$response_actions_status" -ne 0 ]; then exit "$response_actions_status"; fi
if [ "$editorial_photo_status" -ne 0 ]; then exit "$editorial_photo_status"; fi
if [ "$question_card_status" -ne 0 ]; then exit "$question_card_status"; fi
if [ "$highlight_editor_status" -ne 0 ]; then exit "$highlight_editor_status"; fi
if [ "$voice_highlight_status" -ne 0 ]; then exit "$voice_highlight_status"; fi
if [ "$favorite_voice_jump_status" -ne 0 ]; then exit "$favorite_voice_jump_status"; fi
if [ "$mesh_chat_status" -ne 0 ]; then exit "$mesh_chat_status"; fi
if [ "$github_workspace_isolation_status" -ne 0 ]; then exit "$github_workspace_isolation_status"; fi
if [ "$interactive_response_status" -ne 0 ]; then exit "$interactive_response_status"; fi
if [ "$offline_photo_ocr_status" -ne 0 ]; then exit "$offline_photo_ocr_status"; fi
if [ "$research_options_status" -ne 0 ]; then exit "$research_options_status"; fi
if [ "$research_windows_status" -ne 0 ]; then exit "$research_windows_status"; fi
if [ "$research_chart_status" -ne 0 ]; then exit "$research_chart_status"; fi
if [ "$batch_research_status" -ne 0 ]; then exit "$batch_research_status"; fi
if [ "$batch_explorer_status" -ne 0 ]; then exit "$batch_explorer_status"; fi
if [ "$composer_prediction_status" -ne 0 ]; then exit "$composer_prediction_status"; fi
if [ "$reply_suggestions_status" -ne 0 ]; then exit "$reply_suggestions_status"; fi
if [ "$inference_origin_status" -ne 0 ]; then exit "$inference_origin_status"; fi
if [ "$ultra_profile_status" -ne 0 ]; then exit "$ultra_profile_status"; fi
if [ "$picker_status" -ne 0 ]; then exit "$picker_status"; fi
if [ "$gateway_profile_card_status" -ne 0 ]; then exit "$gateway_profile_card_status"; fi
if [ "$privacy_profile_selection_status" -ne 0 ]; then exit "$privacy_profile_selection_status"; fi
if [ "$editor_status" -ne 0 ]; then exit "$editor_status"; fi
if [ "$performance_status" -ne 0 ]; then exit "$performance_status"; fi
if [ "$memory_status" -ne 0 ]; then exit "$memory_status"; fi
if [ "$native_memory_status" -ne 0 ]; then exit "$native_memory_status"; fi
if [ "$tool_budget_fence_status" -ne 0 ]; then exit "$tool_budget_fence_status"; fi
fi
if [[ "$shard" == all || "$shard" == interface ]]; then
studio_settings_artifact_status=0
timeout 45s adb exec-out run-as dev.melo.gptmobile.improved tar -cf - -C files/ui-review studio-settings > "$acceptance_output/studio-settings.tar" || studio_settings_artifact_status=$?
settings_home_artifact_status=0
timeout 30s adb exec-out run-as dev.melo.gptmobile.improved tar -cf - -C files/ui-review settings-home > "$acceptance_output/settings-home.tar" || settings_home_artifact_status=$?
voice_artifact_status=0
timeout 30s adb exec-out run-as dev.melo.gptmobile.improved tar -cf - -C files/ui-review voice-chat > "$acceptance_output/voice-chat.tar" || voice_artifact_status=$?
horizon_artifact_status=0
timeout 30s adb exec-out run-as dev.melo.gptmobile.improved tar -cf - -C files/ui-review horizon > "$acceptance_output/horizon-visual.tar" || horizon_artifact_status=$?
for github_fixture_case in bound-read owned-deletion; do
  adb exec-out run-as dev.melo.gptmobile.improved cat "files/github-$github_fixture_case-evidence.json" > "$acceptance_output/github-$github_fixture_case-evidence.json"
done
for glass_state in off 40dp stacked; do
  adb exec-out run-as dev.melo.gptmobile.improved cat "files/glass-$glass_state.png" > "$acceptance_output/glass-$glass_state.png"
done
adb exec-out run-as dev.melo.gptmobile.improved cat files/chat-glass-controls.png > "$acceptance_output/chat-glass-controls.png"
for conversation_theme in light dark; do
  for conversation_state in opacity sharp blur; do
    adb exec-out run-as dev.melo.gptmobile.improved cat "files/conversation-glass-$conversation_state-$conversation_theme.png" > "$acceptance_output/conversation-glass-$conversation_state-$conversation_theme.png"
  done
done
if [ "$audit_actions_status" -ne 0 ]; then exit "$audit_actions_status"; fi
if [ "$secret_vault_status" -ne 0 ]; then exit "$secret_vault_status"; fi
if [ "$local_voice_status" -ne 0 ]; then exit "$local_voice_status"; fi
if [ "$voice_entry_status" -ne 0 ]; then exit "$voice_entry_status"; fi
if [ "$voice_conversation_status" -ne 0 ]; then exit "$voice_conversation_status"; fi
if [ "$voice_microphone_status" -ne 0 ]; then exit "$voice_microphone_status"; fi
if [ "$voice_message_controls_status" -ne 0 ]; then exit "$voice_message_controls_status"; fi
if [ "$voice_transcript_status" -ne 0 ]; then exit "$voice_transcript_status"; fi
if [ "$voice_artifact_status" -ne 0 ]; then exit "$voice_artifact_status"; fi
if [ "$model_source_status" -ne 0 ]; then exit "$model_source_status"; fi
if [ "$swipe_status" -ne 0 ]; then exit "$swipe_status"; fi
if [ "$audit_status" -ne 0 ]; then exit "$audit_status"; fi
if [ "$settings_home_display_status" -ne 0 ]; then exit "$settings_home_display_status"; fi
if [ "$settings_home_restore_status" -ne 0 ]; then exit "$settings_home_restore_status"; fi
if [ "$navigation_setup_status" -ne 0 ]; then exit "$navigation_setup_status"; fi
if [ "$navigation_restore_status" -ne 0 ]; then exit "$navigation_restore_status"; fi
if [ "$combined_settings_status" -ne 0 ]; then exit "$combined_settings_status"; fi
if [ "$combined_finalization_status" -ne 0 ]; then exit "$combined_finalization_status"; fi
if [ "$github_workflow_execution_status" -ne 0 ]; then exit "$github_workflow_execution_status"; fi
if [ "$github_execution_dashboard_status" -ne 0 ]; then exit "$github_execution_dashboard_status"; fi
if [ "$github_bound_transport_status" -ne 0 ]; then exit "$github_bound_transport_status"; fi
if [ "$settings_home_status" -ne 0 ]; then exit "$settings_home_status"; fi
if [ "$navigation_motion_status" -ne 0 ]; then exit "$navigation_motion_status"; fi
if [ "$github_prompt_motion_status" -ne 0 ]; then exit "$github_prompt_motion_status"; fi
if [ "$chat_reply_interaction_status" -ne 0 ]; then exit "$chat_reply_interaction_status"; fi
if [ "$horizon_visual_status" -ne 0 ]; then exit "$horizon_visual_status"; fi
if [ "$horizon_artifact_status" -ne 0 ]; then exit "$horizon_artifact_status"; fi
if [ "$chat_bottom_scroll_status" -ne 0 ]; then exit "$chat_bottom_scroll_status"; fi
if [ "$studio_settings_artifact_status" -ne 0 ]; then exit "$studio_settings_artifact_status"; fi
if [ "$settings_home_artifact_status" -ne 0 ]; then exit "$settings_home_artifact_status"; fi
if [ "$conversation_glass_status" -ne 0 ]; then exit "$conversation_glass_status"; fi
if [ "$composer_status" -ne 0 ]; then exit "$composer_status"; fi
if [ "$studio_interaction_status" -ne 0 ]; then exit "$studio_interaction_status"; fi
if [ "$prompt_delivery_status" -ne 0 ]; then exit "$prompt_delivery_status"; fi
if [ "$startup_content_status" -ne 0 ]; then exit "$startup_content_status"; fi
if [ "$startup_transition_status" -ne 0 ]; then exit "$startup_transition_status"; fi
if [ "$glass_status" -ne 0 ]; then exit "$glass_status"; fi
if [ "$highlight_isolation_status" -ne 0 ]; then exit "$highlight_isolation_status"; fi
fi
if [[ "$shard" != all ]]; then
  printf '%s/%s/%s\n' "$GITHUB_SHA" "$ACCEPTANCE_EMULATOR_API" "$shard" > "$acceptance_output/$shard.receipt"
  exit 0
fi
fi
python3 - <<'CHECK'
import json
import os
import re
import subprocess
import sys
import tarfile
from pathlib import Path
sys.path.insert(0, 'scripts')
from check_native_memory_smoke import check_instrumentation
folder = Path('app/build/acceptance-0950')
check_instrumentation(folder / 'native-memory-instrumentation.txt')
for test in ('encryptedChatsRestoreWithDebugOffAfterInterruptedReplacement',):
    check_instrumentation(folder / 'backup-restore-instrumentation.txt', 'dev.chungjungsoo.gptmobile.data.backup.DebugOffRestoreInstrumentedTest', test)
for test in (
    'upgradePreservesConversationHistoryAndPrivacyUseSurvivesReopen',
    'upgradeLocksOnlyPreviouslyPrivateRoomsAndStaleUpdatesCannotUnlockThem',
):
    check_instrumentation(folder / 'privacy-migration-instrumentation.txt', 'dev.chungjungsoo.gptmobile.data.database.PrivacyModeMigrationInstrumentedTest', test)
for test in (
    'unmaskedProfilePermanentlyRemovesTheSharedUserHighlightInEitherOrder',
    'staleUserSnapshotCannotRestoreHighlightsAfterAnUnmaskedSend',
    'staleSnapshotCannotClearPrivacyMarkerOrChangeAnotherConversation',
    'permanentPrivacySurvivesAllSnapshotWritesAndRemainsSeparateFromUseEvidence',
    'durablePrivatePolicyMarksInputPendingEvenOutsidePrivateExecutionContext',
    'duplicatesBranchesAndEvidenceFreeRetriesInheritPermanentPrivacy',
    'staleSnapshotsCannotRestoreOrWidenProtectionForCurrentBodyAndRevisions',
    'editedSnapshotBodiesAndUnownedRevisionsCannotBorrowProtection',
    'snapshotRejectsMessagesOwnedByAnotherConversation',
    'protectionReceiptCannotAuthorizeLegacyOrEditedMessageText',
    'recordingProtectionPreservesCompressedArchivedBodies',
    'onlyTheChosenFollowUpJoinsTheAnswerAndQueueWaitsAtEveryEffort',
    'removedQueuedProfileCannotDispatchOrOverwriteCurrentMembership',
    'persistAgentTurn_assignsIdsAndQueuesEveryProfileInOneTransaction',
    'interruptActiveRuns_marksQueuedAndRunningWithoutTouchingTerminalRuns',
    'startupRestoresOnlyBlankInterruptedDirectRepliesOnce',
    'startupRechecksLocalOwnershipBeforeRestoringAnInterruptedReply',
    'startupRecoversWhitespaceWithoutOverwritingATimelineAnswer',
    'finishActiveRun_terminalizesRunningRunBeforeLateCompletion',
    'persistAgentRetry_preservesPriorRunRevisionAndQueuesNewRun',
    'finalAnswerCommit_rollsBackAnswerWhenTerminalStatusWriteFails',
    'finalAnswerCommit_rejectsCanceledAndSupersededRuns',
    'finishAgentRun_persistsAssistantAndTerminalStatusTogether',
    'editedTurn_truncatesFutureHistoryBeforeQueuingReplacementRun',
    'duplicateChatWithHistory_regeneratesMessageRunAndEventIds',
    'deletePlatform_removesItsToolBindings',
    'builtInToolBinding_rejectsDuplicateProfileAndTool',
    'builtInToolBinding_replacesAtomicallyDuringConcurrentEnables',
    'builtInToolBinding_replacesImportedBindingsWithinItsExactScope',
    'builtInToolBinding_rejectsForeignOwnershipAndInvalidRequests',
    'builtInToolBinding_failedReplacementRollsBackThePreviousGrant',
    'builtInToolBinding_concurrentUiAndImportWritesKeepOneGrant',
    'builtInToolBinding_stagedRestorePreservesUnselectedTools',
    'retryingAnEarlierSessionReportSeesOnlyItsPrecedingChatTurns',
):
    check_instrumentation(folder / 'agent-persistence-instrumentation.txt', 'dev.chungjungsoo.gptmobile.data.database.AgentPersistenceDaoInstrumentedTest', test)
for test in (
    'oneStartAndStopKeepsAReadableExport',
    'selectedStreamingPackCanStartVoiceChatWithoutTheNativeKokoroPack',
    'voiceButtonIsLeftOfNewChatAndReportsItsRevealOrigin',
    'disabledPluginWaitsForExplicitOptIn',
):
    check_instrumentation(folder / 'voice-entry-instrumentation.txt', 'dev.chungjungsoo.gptmobile.presentation.ui.voice.VoiceEntryInstrumentedTest', test)
for test in (
    'longCaptionsAndLargeTextKeepTheMicrophoneVisibleAndFixed',
    'readablePreviewKeepsItsOpacityAndReaderWhenTimingArrivesAndSameTextReplayStartsFresh',
    'microphoneAndLanguageControlsFollowTheTurnAndPickerState',
    'translationLanguageChoicesKeepEachVoiceAndOfferSourceRecoveryAndPackInstallation',
    'quickRepliesRequireACompletedTurnAndYieldToDraftsAndTranslation',
    'translationKeepsTheSourceAboveTheResponseAndControlsAcrossCaptures',
    'translationSourceFadesWithinOneSecondAndKeepsItsOpacityOnPartialCorrections',
    'theProfilePickerChangesProfileOnlyBetweenTurns',
    'drawnHighlightsKeepGlyphGeometryAndSilenceKeepsItsPlace',
    'accessibilityCaptionScrollingCanReadEarlierWordsAndResumeFollowing',
    'accessibilityCaptionScrollingPausesObservedRangeFollowingUntilTheReaderReturnsToTheBottom',
    'returnToLiveUsesTheCurrentSpokenLineAndDoesNotChangePlayback',
    'correctedCaptionTextKeepsTheReadersPositionAndControlsStable',
    'themedVoiceStagesRetainRenderedEvidence',
):
    check_instrumentation(folder / 'voice-conversation-instrumentation.txt', 'dev.chungjungsoo.gptmobile.presentation.ui.voice.VoiceConversationInstrumentedTest', test)
for test in (
    'pressingTheIdleMicrophoneHighlightsAndPulsesWhileStopRemainsStatic',
    'reducedMotionKeepsCaptureHighlightedAndReadinessDisablesTheIdleControl',
):
    check_instrumentation(folder / 'voice-microphone-instrumentation.txt', 'dev.chungjungsoo.gptmobile.presentation.ui.voice.VoiceMicrophoneButtonInstrumentedTest', test)
for test in (
    'fullDetailsActionKeepsTheOriginalMessageAndUsesTheSingleStopControl',
    'voiceAnswerShowsItsSpeechAndKeepsDetailsCollapsedUntilSelected',
    'everyResponseHasItsOwnThemedReadActionAndOnlyTheActiveReplyStops',
    'autoplayStopBelongsToTheLatestRunAndHistoricalReplayKeepsItsOwnRevision',
):
    check_instrumentation(folder / 'voice-message-controls-instrumentation.txt', 'dev.chungjungsoo.gptmobile.presentation.ui.voice.VoiceMessageControlsInstrumentedTest', test)
for test in (
    'themedTranscriptControlsRetainRenderedEvidence',
    'largeTextTranscriptActionsRemainReachableAndKeepMessageOwnership',
):
    check_instrumentation(folder / 'voice-transcript-instrumentation.txt', 'dev.chungjungsoo.gptmobile.presentation.ui.voice.VoiceTranscriptInstrumentedTest', test)
# API34's AOSP guest has no English Android TTS engine; API36 Google APIs must
# still run actual Android fallback playback. Never ignore other failures.
aosp_tts_assumptions = {}
if os.environ.get('ACCEPTANCE_EMULATOR_API') == '34' and os.environ.get('ACCEPTANCE_EMULATOR_TARGET') == 'default':
    aosp_tts_assumptions = {
        ('dev.chungjungsoo.gptmobile.presentation.ui.voice.LocalVoicePluginInstrumentedTest',
         'kokoroDelegateFallsBackToRealAndroidTextToSpeechWhenModelIsMissing'):
        'The Android device has no available English TTS voice'
    }
for test in (
    'packagedNativeSpeechRuntimeMatchesItsJavaApi',
    'kokoroPlaybackClassVerifiesBeforeAnyModelIsInstalled',
    'kokoroDelegateFallsBackToRealAndroidTextToSpeechWhenModelIsMissing',
    'modelInstallRequiresExplicitAction',
    'downloadCancellationAndModelRemovalHaveSeparateActions',
):
    check_instrumentation(folder / 'local-voice-instrumentation.txt', 'dev.chungjungsoo.gptmobile.presentation.ui.voice.LocalVoicePluginInstrumentedTest', test,
                          optional_assumption_reasons=aosp_tts_assumptions)
for test in ('encryptsLegacyWalHistoryAndPreservesItIfTheDeviceKeyIsLost', 'roundTripOverwriteAndDelete', 'rejectsUnsafeReferencesAndOversizedSecrets', 'rejectsMalformedRecords', 'oversizedRecordIsRejectedBeforeAllocationAndSizeDoesNotRequireAKey', 'rejectsRecordMovedToAnotherReference', 'missingKeystoreKey_preservesEncryptedRecord'):
    check_instrumentation(folder / 'secret-vault-instrumentation.txt', 'dev.chungjungsoo.gptmobile.data.security.SecretVaultInstrumentedTest', test)
for test in ('readableDescriptorWithDeniedPathCanBeExplicitlyImported', 'compatibleSourceRemainsInPlaceAndProbeDoesNotOwnItsDescriptor', 'oversizedFileIsRejectedInsteadOfOfferingAnImpossibleCopy'):
    check_instrumentation(folder / 'model-source-instrumentation.txt', 'dev.chungjungsoo.gptmobile.data.localmodel.NativeModelSourceInstrumentedTest', test)
for test in ('horizontalSwipeSwitchesProfilesAndVerticalScrollDoesNot', 'rtlSwipeUsesReadingDirectionAndDoesNotWrap'):
    check_instrumentation(folder / 'response-swipe-instrumentation.txt', 'dev.chungjungsoo.gptmobile.presentation.ui.chat.ResponseSwipeInstrumentedTest', test)
check_instrumentation(folder / 'audit-actions-instrumentation.txt', 'dev.chungjungsoo.gptmobile.presentation.ui.setting.AuditActionsInstrumentedTest', 'modelPickerKeepsTheChosenProfileAfterReordering')
check_instrumentation(folder / 'audit-actions-instrumentation.txt', 'dev.chungjungsoo.gptmobile.presentation.ui.setting.AuditActionsInstrumentedTest', 'localModelCopyIsExplicitAndRestrictedSourcesExplainStorage')
check_instrumentation(folder / 'github-ai-audit-instrumentation.txt', 'dev.chungjungsoo.gptmobile.presentation.ui.setting.GitHubAiAuditControlsInstrumentedTest', 'explicitProfileCoverageAndPolicySurviveReorderingAndDispatchTogether')
check_instrumentation(folder / 'github-ai-audit-instrumentation.txt', 'dev.chungjungsoo.gptmobile.presentation.ui.setting.GitHubAiAuditControlsInstrumentedTest', 'unavailableSelectionAndExecutionOwnershipPreventNewRequests')
check_instrumentation(folder / 'editor-instrumentation.txt', 'dev.chungjungsoo.gptmobile.presentation.ui.setting.Release0950InstrumentedTest', 'planEditorAppliesStepsAtCompactWidthLargeFontAndRtl')
check_instrumentation(folder / 'performance-instrumentation.txt', 'dev.chungjungsoo.gptmobile.data.telemetry.tool.StatisticsPerformanceInstrumentedTest', 'catalogParseAndStatisticsOverheadProduceMeasuredEvidence')
for test in ('encryptedCutoverPreservesIdentityAndRejectsStaleWrites', 'portableRestoreUsesNewKeyAndCannotResurrectDeletedFacts', 'assistantReopensEncryptedFactsAtEveryLevelAndHonoursRevocation'):
    check_instrumentation(folder / 'memory-durability-instrumentation.txt', 'dev.chungjungsoo.gptmobile.data.memory.MemoryDurabilityInstrumentedTest', test)
check_instrumentation(folder / 'tool-budget-fence-instrumentation.txt', 'dev.chungjungsoo.gptmobile.data.agent.ToolCallBudgetFenceInstrumentedTest', 'privateFilesystemFenceSurvivesPayloadLossAndRejectsDeletedChatWrites')
for test in ('restoredTurnsKeepDepthAndRespectRevokedTools', 'translationOnlyDoesNotInheritSearchOrReasoningDepth',
             'automaticPhotosPreserveReviewedQueriesAndWorkflowOnAndroid'):
    check_instrumentation(folder / 'intelligence-restore-instrumentation.txt', 'dev.chungjungsoo.gptmobile.data.agent.IntelligenceRestoreInstrumentedTest', test)
for test in (
    'reportedProjectionAndWorkspaceRefStayOnSelectedPull',
    'journalRecoversBeforeLaterStagesOnAndroid',
    'catalogAndPullRequestChecksStayBoundToTheRequest',
    'pendingChecksRemainUnverifiedAtTheDeadline',
    'restoredIncompleteTaskRequestsOnlyTheMissingCheck',
    'issuePagesSurviveSerializationWithoutCrossingScopes',
    'retainedReadNeverClearsUncertainWrites',
    'quotaAndPaidPagesCannotSilentlyReplayOrInventFindings',
):
    check_instrumentation(folder / 'issue-recovery-instrumentation.txt', 'dev.chungjungsoo.gptmobile.data.agent.IssueRecoveryInstrumentedTest', test)
for test in (
    'restartRestoresFullSchemaWithZeroDiscoveryCalls',
    'warmReadsDoNotDecodeSchemasAndOneChangedContractWritesOnlyItsDeclaration',
    'publishedAndWarmInventoriesOwnTheExactPersistedDeclaration',
    'connectionInvalidationIsDurableScopedAndFencesPendingDiscovery',
    'unsupportedExternalSchemaRetainsFullInventoryWithExplicitAvailabilityReason',
    'retiredAuthorityQuotaCollectsUnreferencedBodiesAndPreservesActiveRefresh',
    'v1MigrationPreservesCompleteGenerationsAndFullContracts',
    'incompleteFailedAndCancelledListingsPreserveLastCompleteInventory',
    'concurrentWarmReadersShareOneCompleteRefresh',
    'profileProviderConnectionAndGrantsIsolateMetadataAndOutcomes',
    'revokedGrantAndDeletedProfileFenceInFlightRefresh',
    'removingAnotherProfileDoesNotInterruptActiveDiscovery',
    'forgettingDuringSuspendedAuthorityCheckCannotReturnCachedInventory',
    'completeReconciliationReplacesChangedAndRemovedContracts',
    'healthHistoryAndChangesRemainBoundToTheObservedContractAndAuthority',
    'corruptGenerationCannotSupplyAChangeComparison',
    'repeatedSchemaErrorsOnlyExpireTheMatchingConnectionOnce',
    'malformedRequiredFieldsCannotReplaceVerifiedSchema',
    'corruptCurrentSnapshotRecoversFromPreviousAndIndependentCopy',
    'unchangedLightweightProbeAvoidsListingAndChangedVersionReconciles',
    'retryingAReceiptIsIdempotentAndDiscoveryNeverCountsAsExecution',
    'failureKnowledgeSurvivesRestartWithoutCountingPrechecksAsExecution',
    'v2MigrationPreservesHealthWithoutInventingVersionedFailureKnowledge',
    'operationalQualificationCountsOnlyCurrentWindowWithoutLosingHistoricalHealth',
):
    check_instrumentation(folder / 'profile-tool-registry-instrumentation.txt', 'dev.chungjungsoo.gptmobile.data.agent.tool.ProfileToolRegistryTest', test)
for test in ('compactLightSelectionAndAccessibleFavorite', 'compactDarkRtlSelectionAndAccessibleFavorite'):
    check_instrumentation(folder / 'picker-instrumentation.txt', 'dev.chungjungsoo.gptmobile.presentation.ui.home.PlatformPickerInstrumentedTest', test)
for test in ('onlineStatusRemainsReadableAndDoesNotChangeSelectionAtLargeText', 'onlineStatusRemainsReadableAndDoesNotChangeSelectionInDarkRtl'):
    check_instrumentation(folder / 'gateway-profile-card-instrumentation.txt', 'dev.chungjungsoo.gptmobile.presentation.ui.home.GatewayProfileCardInstrumentedTest', test)
for test in ('privacyOffAndEveryVerificationStatusAllowSelectionAndDeselection',):
    check_instrumentation(folder / 'privacy-profile-selection-instrumentation.txt', 'dev.chungjungsoo.gptmobile.presentation.ui.home.PrivacyProfileSelectionInstrumentedTest', test)
for test in ('dialogBlurSwitchActuallyFiltersTheBackground', 'stackedDialogSamplesItsVisibleParentInsteadOfOnlyTheActivity', 'settingsBackdropAndTypographyChangesKeepNavigationContentComposed', 'openingSettingsWhileHomeBlurStillDrawsDoesNotReplayLiveHomeLayers'):
    check_instrumentation(folder / 'glass-instrumentation.txt', 'dev.chungjungsoo.gptmobile.presentation.common.GlassBackdropInstrumentedTest', test)
for test in (
    'composerAnchorRetainsMeasuredSizeWhenAnAncestorClipsIt',
    'explicitOverlayMatchesTheComposerAndOnlyOutsideTapCommits',
    'openingAndClosingWithoutAdjustmentKeepsInheritedModeAndNoSettingsDialog',
    'deselectionMovesBothControlsForOneSecondWithoutChangingTheDraft',
    'narrowLargeFontComposerKeepsEffortStopAndSendReachable',
    'largeFontConversationRetainsSenderLabelsAndAnnouncesTerminalFailureAfterRestoration',
    'selectedPdfPageRendersAsABoundedImageForTheVisionComposer',
    'previewedImageReturnsToItsOriginalComposer',
    'compactDraftCanOpenDeliveryWithoutFocusingOrStoppingTheRun',
    'typingFollowUpKeepsStopAndSendIndependent',
    'glassComposerKeepsSendStopAndLatestActionsIndependent',
    'backgroundRunStartingDoesNotTakeFocusFromADraft',
):
    check_instrumentation(folder / 'composer-controls-instrumentation.txt', 'dev.chungjungsoo.gptmobile.presentation.ui.chat.ComposerControlsInstrumentedTest', test)
for test in (
    'livePortraitPreviewKeepsItsFullFrameThroughAnUnreadableUpdate',
    'localOutputSeparatesFullscreenFromTheToolbarAndTransfersTheSelectedImage',
    'pluginSwitchesHideOnlyTheirOwnSettingsAndKeepSavedChoices',
    'studioEditorsSaveAndReopenAcrossAllNexusThemes',
    'allChatModesAndLevelsProduceLocalPixelsAndGateMeshReview',
):
    check_instrumentation(folder / 'studio-interaction-instrumentation.txt', 'dev.chungjungsoo.gptmobile.presentation.ui.studio.StudioInteractionInstrumentedTest', test)
for test in (
    'cardUsesDistinctCallbacksAndDismissDoesNotDispatch',
    'attachmentOffersOnlyASeparateTurn',
    'transcriptSwipesFollowButNeverRevealQueuedText',
):
    check_instrumentation(folder / 'prompt-delivery-instrumentation.txt', 'dev.chungjungsoo.gptmobile.presentation.ui.chat.PromptDeliveryInstrumentedTest', test)
for test in (
    'privacySwitchIsAvailableDuringCreationAndAbsentFromComposer',
    'singleSelectionAndRestoredProfileHaveAccessibleIdentity',
    'researchAndBatchPluginsControlNewChatLaunchers',
    'selectedProfilesAreNamesOnlyAndBetaLabelsAreOwnedByTheirModes',
    'modeSelectionRetainsProfilesAndMultiPickerStaysOpenUntilExplicitDismissal',
    'multiPickerSurvivesSavingAndCanRemoveAnUnavailableParticipant',
    'unavailableLastProfileRequiresExplicitChoiceAndOffersProfileManagement',
    'disabledControlsAndUnregisteredModesCannotChangeSelection',
    'largeTextInNarrowShortRtlWindowKeepsEveryModeReachable',
):
    check_instrumentation(folder / 'startup-content-instrumentation.txt', 'dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatStartupContentInstrumentedTest', test)
check_instrumentation(folder / 'startup-transition-instrumentation.txt', 'dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatStartupTransitionInstrumentedTest', 'clippedSourcesAreSkippedAndRtlFlightUsesPhysicalBoundsWithImmediateReducedMotionExit')
for test in (
    'recessedComposerIsOpaqueOverBrightAndFadedMessages',
    'composerRejectsBrightBackgroundDetailWithGlassEnabledOrDisabled',
    'composerKeepsItsSurfaceBeforeAndAfterEntryRestoration',
    'composerThemeRemainsStableDuringMemoryPressureAndRecovery',
    'jumpToBottomKeepsTheArrowWithoutItsFormerGlassCircle',
):
    check_instrumentation(folder / 'conversation-glass-instrumentation.txt', 'dev.chungjungsoo.gptmobile.presentation.ui.chat.ConversationGlassInstrumentedTest', test)
for test in ('combinedTabStagesBothAxesAndRemovesDelegationCard', 'cancelKeepsCommittedMembershipAndPreventsEmptySave', 'membershipRowStagesChangesWithoutSavingImmediately', 'saveableDraftRestoresTheTwoAxesTogether', 'unsupportedFutureControlsStayVisibleButCannotBeEdited'):
    check_instrumentation(folder / 'combined-settings-instrumentation.txt', 'dev.chungjungsoo.gptmobile.presentation.ui.chat.CombinedSettingsInstrumentedTest', test)
check_instrumentation(folder / 'combined-finalization-instrumentation.txt', 'dev.chungjungsoo.gptmobile.presentation.ui.chat.CombinedFinalizationLifecycleInstrumentedTest', 'finalizationWhilePointerIsDownAndScrollingDisposesThePreviousRenderer')
for test in ('savedAcceptanceStatesRemainDistinctFromSuccessfulOperations', 'recoverableReadRoutesResumeAndRetryToSavedRun', 'unavailableSavedReadOffersDetailsWithoutRepeatingTheExpiredView', 'unknownMutationOffersReconciliationAndIncidentDetailsWithoutRetry', 'unknownGatewayOutcomeKeepsDetailsWithoutResumeOrRetry', 'authorizationBlockKeepsDetailsWithoutRecovery', 'submittingRequestDisablesRecoveryButPreservesDetails'):
    check_instrumentation(folder / 'github-workflow-execution-instrumentation.txt', 'dev.chungjungsoo.gptmobile.presentation.ui.workspace.GitHubWorkflowExecutionInstrumentedTest', test)
check_instrumentation(folder / 'github-execution-dashboard-instrumentation.txt', 'dev.chungjungsoo.gptmobile.presentation.ui.setting.GitHubExecutionDashboardInstrumentedTest', 'failedOperationCanExpandWithMotionDisabled')
check_instrumentation(folder / 'github-execution-dashboard-instrumentation.txt', 'dev.chungjungsoo.gptmobile.presentation.ui.setting.GitHubExecutionDashboardInstrumentedTest', 'metricPreservesUnknownInsteadOfInventingZero')
check_instrumentation(folder / 'github-execution-dashboard-instrumentation.txt', 'dev.chungjungsoo.gptmobile.presentation.ui.setting.GitHubExecutionDashboardInstrumentedTest', 'ultraFiltersRecoveryAndExpandsOnlyTheSelectedNotebook')
for test in ('boundReadUsesExactRepositoryAndRetainsRuntimeRevision', 'ownedDeletionReconcilesExactRefAbsenceWithoutRepeatingMutation'):
    check_instrumentation(folder / 'github-bound-transport-instrumentation.txt', 'dev.chungjungsoo.gptmobile.data.github.GitHubBoundTransportInstrumentedTest', test)
expected_revision = os.environ.get('GITHUB_SHA') or subprocess.check_output(['git', 'rev-parse', 'HEAD'], text=True).strip()
for fixture in ('bound-read', 'owned-deletion'):
    receipt = json.loads((folder / f'github-{fixture}-evidence.json').read_text())
    assert receipt['schema'] == 'github.android-stub-acceptance.v1' and receipt['result'] == 'PASS'
    assert receipt['runtime']['app_source_sha'] == expected_revision, 'GitHub device fixture came from a different app revision'
    assert receipt['runtime']['identity_source'] == 'RUNNING_PROCESS_BUILD_CONFIG'
    assert int(receipt['runtime']['device_environment']['sdk_int']) >= 34
    assert re.fullmatch(r'[a-f0-9]{40}', receipt['repository_commit_sha'])
    assert receipt['evidence_class'] == 'CURRENT_DEVICE_STUB_EXECUTION' and receipt['transport'] == 'KTOR_MOCK_ENGINE'
    assert receipt['live_account_execution'] is False and receipt['live_side_effects'] == 0
    assert receipt['stub_http_requests'] > 0 and receipt['elapsed_realtime_ms'] >= 0
for test in ('oneToFiveItemsAtCompactWidth', 'oneToFiveItemsAtWideWidth', 'oneToFiveItemsAtLargeFontAndRtl', 'homeScreenNamesItsDestinationEnforcesFiveAndAllowsZero'):
    check_instrumentation(folder / 'settings-home-instrumentation.txt', 'dev.chungjungsoo.gptmobile.presentation.ui.setting.SettingsHomeInstrumentedTest', test)
check_instrumentation(folder / 'navigation-motion-instrumentation.txt', 'dev.chungjungsoo.gptmobile.presentation.navigation.NavigationMotionInstrumentedTest', 'backUsesFadeWithoutScalingAndCompletesOnThePreviousScreen')
for test in (
    'singleReplyUsesItsRunAndTimeline',
    'standaloneGitHubUsesWorkspaceStepNotices',
    'embeddedGitHubRetainsWorkspaceStepNotices',
    'privateReplyMasksCredentialsInLiveAndSavedSummaries',
    'researchKeepsToolOutputOutOfTheReplyAndPreview',
    'savedGatewayWaitDoesNotPanAndResumesIntoTheSameReply',
    'voiceTranscriptSeparatesPlaybackFromTiming',
    'multiChatUsesTheSelectedProfileRunAndTimeline',
    'combinedReplyUsesWorkersAndSynthesis',
    'finishedRepliesReturnToPromptAndSweepAcrossAllModes',
    'quietStarsFollowSavedRepliesAcrossAllModes',
    'plainAndRichFindingsStayWhiteOnTintedDarkSurfaces',
    'incomingSummaryIsWhiteBetweenRowsOnItsFirstFrame',
    'liveAndReopenedSummariesUseOpaqueInkAcrossThemes',
    'onlyActiveTextMovesAndSummaryTapDoesNotToggleActions',
    'citationsWaitForAnAnswerTapAndSlideInWithoutReflow',
    'answerTapRaisesAndReversesTheDurationWithoutMovingTheReply',
    'reducedMotionKeepsHistoryOpenWhileSummaryAndAnswerToggleTheSameDuration',
):
    check_instrumentation(folder / 'chat-reply-interaction-instrumentation.txt', 'dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatReplyInteractionInstrumentedTest', test)
for test in (
    'proIconStaysSteadyUntilGenerationAndAfterCompletion',
    'ultraCosmosContinuesAtIdleAfterCompletion',
    'foregroundLifecyclePausesAndResumesVisibleHorizon',
):
    check_instrumentation(folder / 'horizon-visual-instrumentation.txt', 'dev.chungjungsoo.gptmobile.presentation.ui.chat.HorizonVisualInstrumentedTest', test)
for test in (
    'spokenReplyYieldsToCompletionAndResumesWithoutReplayingTheSweep',
    'shortReplyClearsHistoryAndTheSecondSwipeReopensItEvenWithMotionOff',
    'flingFromInsideTheAnswerStopsAtThePromptAndRearmsAfterReadingDown',
    'shortStreamHandsOffToPromptAndKeepsTheNextSwipeBoundary',
    'longStreamHandsOffToPromptAndKeepsTheNextSwipeBoundary',
    'promptMovesOverOneAndHalfSecondsWithoutAnImmediateJump',
    'reattachmentWaitsForTheUserScrollAndRechecksAnchorIntent',
):
    check_instrumentation(folder / 'github-prompt-motion-instrumentation.txt', 'dev.chungjungsoo.gptmobile.presentation.ui.chat.GitHubPromptMotionInstrumentedTest', test)
for test in ('openingExistingChat_overridesOldPositionAndShowsTrueBottomOfLongResponse', 'openingUnreadResponse_centersItsBeginningBetweenHeaderAndComposer', 'growingContentWhileFollowing_keepsTheTrueBottomVisible', 'bottomButton_reenablesFollowingForLateContentGrowth'):
    check_instrumentation(folder / 'chat-bottom-scroll-instrumentation.txt', 'dev.chungjungsoo.gptmobile.presentation.ui.chat.ChatBottomAutoScrollerInstrumentedTest', test)
for test in ('shortHoldDoesNotOpenMenuAndOneSecondHoldPreservesAction', 'movingToScrollCancelsTheHold'):
    check_instrumentation(folder / 'bubble-actions-instrumentation.txt', 'dev.chungjungsoo.gptmobile.presentation.ui.chat.BubbleActionMenuInstrumentedTest', test)
for test in (
    'favoritePreviewRendersTheOriginalResponseInsteadOfTheSearchSnippet',
    'promptTapShowsItsOwnTimeWithoutMovingEitherBubbleLayer',
    'shortTapRevealsActionButChildTapAndLongPressDoNot',
    'markingOnlySecondOccurrencePreservesTextAndChangingRevisionClearsTemporaryMark',
    'movingBetweenParagraphsKeepsOnlyTheLatestSelectionAction',
    'repeatedParagraphStaysWithItsTextPartWhenCitationCardsAreHidden',
    'tapWordAndQuickColourMarkOnlyTheTouchedOccurrenceEvenOnAFullToolbar',
    'quickColourCanBeUndoneWithoutLeavingTheReply',
    'selectedCustomInkStaysVisibleAndEditingPreservesItsStrength',
    'switchingRepliesClosesTheOldPaletteAndSelection',
    'replacingAnIsolatedReplyClearsOnlyItsOwnShade',
    'pinningThePaletteMarksSeveralWordsAndResetsOnDone',
    'aColouredPassageCanBeInvertedAndRecolouredBeforeThePaletteCloses',
    'undoPreservesTheNextPinnedSelection',
    'staleColourActionCannotPaintAfterTheSelectionMoves',
    'revokingTheOpenReplyClearsItsInkAndIsolation',
    'savedSourceExpandsOnlyTheMatchingPartAndReopensOnJump',
):
    check_instrumentation(folder / 'response-actions-instrumentation.txt', 'dev.chungjungsoo.gptmobile.presentation.ui.chat.ResponseActionsInstrumentedTest', test)
for test in (
    'selectingRequiresExplicitSend',
    'customAnswerReplacesSelectionAndSurvivesMinimizeAndNavigation',
    'scrollingParentDoesNotCollapseQuestionOptionsOrCustomAnswer',
    'collapsedViewportOpensOneDialogWithTheSameDraftAndSelection',
    'restoredCardWakesOnlyTheOriginalTaskOnce',
    'questionColorsStayReadableInBothThemes',
    'modeCardsRenderDistinctQuestionInkAndBorders',
    'compactReviewKeepsBothActionsVisibleWhileScrollingChoices',
):
    check_instrumentation(folder / 'question-card-instrumentation.txt', 'dev.chungjungsoo.gptmobile.presentation.ui.chat.GitHubQuestionCardInstrumentedTest', test)
for test in (
    'tallPhotosKeepTheTopAndBottomOfTheSourceInTheInlineFrame',
    'swipingChangesTheVisiblePixelsAndCreditTogether',
):
    check_instrumentation(folder / 'editorial-photo-instrumentation.txt', 'dev.chungjungsoo.gptmobile.presentation.ui.chat.EditorialPhotoInstrumentedTest', test)
for test in (
    'lineBreakAloneHasNoPaletteAndTheNextWordCanBeHighlighted',
    'invalidSliderProgressKeepsTheDraftAndAllowsFurtherColourChanges',
    'penAndOpacityOnlyAffectMatchingColourWhenScopeIsEnabled',
    'validateNamedCustomColourAndSaveItForReuse',
    'changingLightnessPreservesGreyUntilHueIsAdjusted',
    'temporaryReplyCanUseACustomColourWithoutRetainingItsName',
    'navigationWrapsAndGroupEraseRequiresConfirmation',
    'erasingOnePassageKeepsAnotherPassagesNewColour',
    'erasingAColourUsesTheOriginalGroupAndKeepsStagedChanges',
    'browseThenJumpToOriginalPassage',
    'browseAndEditPreservesOtherMarks',
    'clearAllRequiresConfirmation',
    'paletteTracksSelectionAcrossHorizontalScroll',
    'extendToMixedDirectionWordIncludesBothVisualEdges',
    'joinedEmojiAndAdjacentWordsKeepSeparateEndpoints',
    'extendingBackwardThenChoosingSentencePreservesEveryParagraph',
    'tapSelectsWholeSupplementaryCharacter',
    'forwardDragSelectsWrappedSentencesThroughPunctuation',
    'reverseDragSelectsAcrossBlankLines',
    'verticalSwipeOnTextScrollsWithoutSelecting',
    'dragBetweenParagraphsSavesOnlyTheSpannedText',
    'sentenceActionIncludesPunctuationWithoutSurroundingSpaces',
    'briefHoldThenVerticalDragShowsPaletteOnlyAfterRelease',
    'cancelledDragDiscardsThePartialSelection',
    'edgeHoldContinuesSelectionWhileScrolling',
    'toolbarHighlightKeepsPopupTextOutOfTheReplyAcrossModeChanges',
    'multilineExtendAndColourStayIndependentOfDocumentSelection',
    'combinedSourceDialogKeepsSelectionInItsOwnWindow',
    'leavingExtendDiscardsTheDetachedAnchorAndAllowsANewColour',
    'extendTapAcrossThreeParagraphsPreservesTheChosenEndpoints',
    'reverseDragKeepsOnePaletteAfterTheEndpointScrollsAway',
    'cancellingExtendRestoresThePaletteAndOrdinaryWordTaps',
    'extendIgnoresCodeThenGrowsBackwardAndForwardAcrossLines',
    'slowSwipeDuringExtendScrollsAndKeepsTheFirstWord',
    'quickColourOnCollapsedReplyKeepsTheFullRangeWhenExpanded',
    'partialEmojiSelectionDoesNotOpenPaletteAndNextValidSelectionCanRecolour',
):
    check_instrumentation(folder / 'highlight-editor-instrumentation.txt', 'dev.chungjungsoo.gptmobile.presentation.ui.chat.HighlightEditorInstrumentedTest', test)
for test in (
    'tapIsolatesOnlyMatchingGlyphsAcrossLinesAndPagesAndConsumesTheExitTap',
    'recolouringTheSameWordReplacesItsIsolationTarget',
    'collapsedParagraphKeepsItsMarkButCannotIsolateInvisibleInk',
    'isolationActionsFollowTheVisiblePortionOfAWideLine',
    'delayedEditCannotOpenASheetOverIsolation',
    'savedJumpNeedsVisibleInkEvenWhenTheClippedTextHasALayout',
    'delayedExitCannotDismissANewerIsolationOfTheSameColour',
    'draggingScrollsWithoutLeavingIsolation',
    'accessibilityCanIsolateTheLastOfManyIdenticallyNamedColours',
    'holdEditsOnlyTheTouchedPassageAndWhitespaceDoesNotHitAMark',
):
    check_instrumentation(folder / 'highlight-isolation-instrumentation.txt', 'dev.chungjungsoo.gptmobile.presentation.ui.chat.HighlightIsolationInstrumentedTest', test)
for test in ('spokenSelectionKeepsItsOffsetsWhenReopenedInSavedText',):
    check_instrumentation(folder / 'voice-highlight-instrumentation.txt', 'dev.chungjungsoo.gptmobile.presentation.ui.chat.VoiceHighlightInstrumentedTest', test)
for test in (
    'jumpCanFindBothTranscriptAndOriginalMarksWithoutDuplicatingTheAnswer',
    'emptyVoiceReaderExplainsMissingTextWithoutExposingStoredContent',
    'aRefreshingColourFilterCanBeClearedBeforeItsFirstMatchLoads',
):
    check_instrumentation(folder / 'favorite-voice-jump-instrumentation.txt', 'dev.chungjungsoo.gptmobile.presentation.ui.home.FavoriteVoiceJumpTest', test)
for test in ('single', 'multi', 'combined', 'github', 'research', 'researchLanding', 'gateway', 'privateChat', 'voiceTranscript', 'delayedTranscriptCannotAcquireStudiosFromAPoppedEntry'):
    check_instrumentation(folder / f'mesh-chat-{test}-instrumentation.txt', 'dev.chungjungsoo.gptmobile.presentation.ui.chat.MeshChatEntryInstrumentedTest', test)
for test in ('isolationBelongsToTheDialogAndResetsWhenSwitchingTabsOrChats',):
    check_instrumentation(folder / 'github-workspace-isolation-instrumentation.txt', 'dev.chungjungsoo.gptmobile.presentation.ui.setting.GitHubWorkspaceIsolationInstrumentedTest', test)
for test in (
    'previewControlsGateToolsAcrossTabsAndReset',
    'mixedProjectionFencesBecomeTwoPlotsAndATableWithSortableValues',
    'chartTapAndLegendUpdateValuesAndQuestionsRequireExplicitDraftConfirmation',
    'chartExportRoundTripsPngSvgAndWorkbookForTheSelectedWindow',
    'allPalettesFollowTheSelectedObservationAcrossTheThreeChartViews',
    'designSearchUndoAndImplementationPreserveOnlyMatchesAndTheirDependencies',
):
    check_instrumentation(folder / 'interactive-response-instrumentation.txt', 'dev.chungjungsoo.gptmobile.presentation.ui.chat.InteractiveResponseInstrumentedTest', test)
for test in (
    'installedRecognizerReadsLatinPhotoAndPreservesFigureRows',
    'malformedOrOversizedImagesLeaveTheReaderAvailableForTheNextFigure',
):
    check_instrumentation(folder / 'offline-photo-ocr-instrumentation.txt', 'dev.chungjungsoo.gptmobile.util.OfflinePhotoOcrInstrumentedTest', test)
for test in (
    'sliderAndSourcePickerEditOneTotalWithoutChangingTimeOrRoute',
    'researchKeepsUltraDistinctFromProAtTheSameSourceTotal',
    'scopeTimeAndProcessingRoutePreserveTheTargetAndOtherLimits',
    'papersAccessRequiresConfirmationForTheSelectedParticipant',
    'disabledGlobalIntelligencePreventsMisleadingPermissionPromptOnEveryPreset',
    'processingFollowsWhoAnswersUntilTheUserChoosesAnOverride',
    'allSevenDepthsKeepNewChatRoutesAcrossThemeChangeAndRecreation',
    'missingWriterCanReturnToNewChatWithoutChangingProcessingOrLimits',
):
    check_instrumentation(folder / 'research-options-instrumentation.txt', 'dev.chungjungsoo.gptmobile.presentation.ui.chat.ResearchRunOptionsInstrumentedTest', test)
for test in (
    'toolbarShowsOnlyAvailableModesAndReopensAfterDismissal',
    'answeringProfilesAreVisibleInOneSheetAndStaySelectedAcrossRecreation',
    'researchTracksLiveThemeColoursTypographyAndButtonContrast',
    'readerPaintsItsOwnThemeOverTheTransparentNavigationBackground',
    'comparingAnOlderVersionRevealsTheResultAboveTheScrolledList',
    'readerKeepsContentAndActionsReachableInAShortWindow',
):
    check_instrumentation(folder / 'research-windows-instrumentation.txt', 'dev.chungjungsoo.gptmobile.presentation.ui.chat.ResearchWindowsInstrumentedTest', test)
for test in (
    'nativeChartKeepsAllViewsAndRespectsDisabledDownloads',
    'diagramTableSourcesAndContinueWorkWithoutPrivateDownloads',
    'recheckAndSeparateQuestionDoNotDispatchWhileChoosing',
    'restoredVersionRequiresTheExactLinkedPublicationAndCurrentAccess',
    'longPdfContainsMultipleRenderablePages',
):
    check_instrumentation(folder / 'research-chart-instrumentation.txt', 'dev.chungjungsoo.gptmobile.presentation.ui.research.ResearchReportInstrumentedTest', test)
for test in (
    'eachPresetRequiresExplicitSelectionAndConfirmation',
):
    check_instrumentation(folder / 'batch-research-instrumentation.txt', 'dev.chungjungsoo.gptmobile.presentation.ui.setting.BatchResearchPickerInstrumentedTest', test)
for test in (
    'interruptedPrivateBatchReopensFromAndroidKeystoreWithoutReplayingPaidRows',
    'privateAndDiscountedRequestsKeepPrivacyScopedToBatch',
    'reviewOnlyStagesExplicitlyConfirmedFailuresAtAllSixLevels',
    'longAnswersProduceReadableMultiplePdfPages',
    'expiredPricesRefreshWithoutReviewingOrSending',
    'failedDraftReadBlocksEditingUntilRetryAndChecksEachAccount',
    'everyNexusPaletteKeepsRunControlsReadableAndAllSixLevelsSelectable',
    'completedJobOpensStandardTurnsAndReturnsToJobsInEveryPalette',
    'matchingOffersUseOneEstimateAndNeverSubstituteAnotherModel',
    'planningReviewsOneSeparateRequestWithoutEditingTheOriginalRows',
):
    check_instrumentation(folder / 'batch-explorer-instrumentation.txt', 'dev.chungjungsoo.gptmobile.presentation.ui.setting.BatchExplorerInstrumentedTest', test)
for test in (
    'physicalSpaceInsertsOnceAndSendStaysExplicit',
    'androidImeSpaceInBatchUsesCurrentTurnAndLeavesLaterSpacesAlone',
    'backspaceDismissesAndAComposingSpaceRemainsLiteral',
    'explanationDoesNotAcceptAndTouchAlternativeCreatesAnEditableDraft',
    'typingNeverGetsOverwrittenByLatePredictionsOrGenerationChanges',
):
    check_instrumentation(folder / 'composer-prediction-instrumentation.txt', 'dev.chungjungsoo.gptmobile.presentation.ui.chat.ComposerPredictionInstrumentedTest', test)
for test in (
    'finishedTurnSendsTheFullQuestionOnlyOnce',
    'changingTheReplyDropsOldQuestionsAndLeavesOneContinuation',
    'changingEffortReranksTheSameAnswerWithoutSubmittingOrRevivingDismissedChips',
    'previewRequiresExplicitSendAndCancelLeavesTheQuestionAvailable',
    'askAllPreviewShowsBothQuestionsBeforeSendingOneBatch',
    'changingEffortWhilePreviewingCannotSendTheRetiredQuestion',
    'pendingClicksAreInvalidatedWhenTheEffortChangesOrTheRowLeavesComposition',
    'reviewRecoveryIsDistinctFromTheNextPartOfAnAnswer',
    'voicePreviewIsBoundToTheAnswerAndSlider',
    'allSevenStopsRankFollowUpsOnOneCompletedAnswer',
):
    check_instrumentation(folder / 'reply-suggestions-instrumentation.txt', 'dev.chungjungsoo.gptmobile.presentation.ui.chat.ReplySuggestionsInstrumentedTest', test)
for test in (
    'localInferenceIsOnlyOnPrivacyAndPreservesTheLockWhileBusy',
    'turningDebugOffRemovesPreparationDetailsAndSpacingWithoutRestartingTheRun',
):
    check_instrumentation(folder / 'inference-origin-instrumentation.txt', 'dev.chungjungsoo.gptmobile.presentation.ui.chat.InferenceOriginInstrumentedTest', test)
for test in ('profileAssignmentsReachTheSamePlanUsedByOrdinaryChat',):
    check_instrumentation(folder / 'ultra-profile-instrumentation.txt', 'dev.chungjungsoo.gptmobile.presentation.ui.setting.UltraProfileInstrumentedTest', test)
for name in ('picker-light-200-percent.png', 'picker-dark-rtl-200-percent.png', 'glass-off.png', 'glass-40dp.png', 'glass-stacked.png', 'chat-glass-controls.png'):
    assert (folder / name).read_bytes().startswith(b'\x89PNG\r\n\x1a\n')
for theme in ('light', 'dark'):
    for state in ('opacity', 'sharp', 'blur'):
        assert (folder / f'conversation-glass-{state}-{theme}.png').read_bytes().startswith(b'\x89PNG\r\n\x1a\n')
palette_source = Path('app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/dto/NexusPalettes.kt')
studio_themes = re.findall(r'preset\("([a-z0-9-]+)"', palette_source.read_text(encoding='utf-8'))
assert len(studio_themes) == len(set(studio_themes)) == 19
with tarfile.open(folder / 'studio-settings.tar') as captures:
    for theme in studio_themes:
        for editor in ('image-studio', '3d-studio'):
            name = f'studio-settings/{theme}-{editor}.png'
            member = captures.getmember(name)
            assert member.isfile(), name
            with captures.extractfile(member) as image:
                assert image.read(8) == b'\x89PNG\r\n\x1a\n', name
with tarfile.open(folder / 'settings-home.tar') as captures:
    for layout in ('compact', 'wide', 'large-rtl'):
        for theme in ('light', 'dark'):
            for count in range(1, 6):
                name = f'settings-home/{layout}-{theme}-{count}.png'
                member = captures.getmember(name)
                assert member.isfile(), name
                with captures.extractfile(member) as image:
                    assert image.read(8) == b'\x89PNG\r\n\x1a\n', name
with tarfile.open(folder / 'voice-chat.tar') as captures:
    for state in ('listening-dark', 'speaking-light', 'transcript-controls-dark', 'transcript-controls-light', 'transcript-controls-large-dark'):
        name = f'voice-chat/{state}.png'
        member = captures.getmember(name)
        assert member.isfile(), name
        with captures.extractfile(member) as image:
            assert image.read(8) == b'\x89PNG\r\n\x1a\n', name
with tarfile.open(folder / 'horizon-visual.tar') as captures:
    for state in (
        'pro-idle', 'pro-generating', 'pro-generating-later', 'pro-completed',
        'ultra-generating', 'ultra-generating-later', 'ultra-completed', 'ultra-completed-later',
        'ultra-lifecycle-running', 'ultra-lifecycle-stopped', 'ultra-lifecycle-resumed',
    ):
        name = f'horizon/{state}.png'
        member = captures.getmember(name)
        assert member.isfile(), name
        with captures.extractfile(member) as image:
            assert image.read(8) == b'\x89PNG\r\n\x1a\n', name
data = json.loads((folder / 'performance.json').read_text())
assert data['samples'] == 100 and data['representativeDevice'] is False
assert data['qualification'] == 'measurement_only'
assert data['acknowledgedStarts'] + data['unacknowledgedStarts'] == 100
assert len(data['writeAttemptNanos']) == len(data['acceptedStarts']) == 100
if data['unacknowledgedStarts'] or data['recordedInProgress']:
    print('Recording gaps observed; performance remains unqualified:', data['unacknowledgedStarts'], data['recordedInProgress'])
assert data['screenWidthDp'] == 320 and data['densityDpi'] == 320
assert data['fontScale'] == 2.0
for name in ('editor-rtl-200-percent.png', 'plan-dialog-rtl-200-percent.png'):
    assert (folder / name).read_bytes().startswith(b'\x89PNG\r\n\x1a\n')
CHECK
