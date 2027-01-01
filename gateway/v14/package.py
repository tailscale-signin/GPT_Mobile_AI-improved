"""Validate a complete versioned package before imports or installation."""
import hashlib
import json
from pathlib import Path
from v14 import VERSION

REQUIRED = {"v14/progress_wire.py", "gateway.py", "gateway_v14.py", "gateway_v13.py", "gateway_v13_runtime.py", "gateway_v13_transport.py", "gateway_security.py", "gateway_multisearch.py", "requirements.txt", "v14/__init__.py", "v14/config.py", "v14/identity.py", "v14/account_connection.py", "v14/package.py", "v14/research.py", "v14/jobs.py", "v14/memory.py", "v14/tools.py", "v14/browser.py", "v14/browser-bootstrap.js"}
REQUIRED.update({'v14/journal.py', 'v14/service.py', 'v14/mcp.py', 'v14/health.py', 'v14/contracts.py', 'v14/actions.py', 'v14/catalog.py', 'v14/results.py', 'v14/operations.py', 'v14/github.py', 'v14/batch.py', 'v14/engineering.py', 'v14/engineering_backend.py', 'v14/engineering_routes.py'})
REQUIRED.update({'v14/evidence.py', 'v14/engineering_diagnostics.py', 'v14/acceptance_dependencies.py'})
REQUIRED.update({'v14/engineering_intent.py', 'v14/code_graph/jvm_hierarchy.py', 'v14/code_graph/jvm_origin.py'})
REQUIRED.update({'v14/engineering_ownership.py', 'v14/engineering_history.py'})
REQUIRED.update({'v14/engineering_source.py', 'v14/mirror_comparison.py'})
REQUIRED.add('v14/agent_execution_qualification.py')
REQUIRED.update({'v14/exclusive_contract.py', 'v14/exclusive_vision.py'})
REQUIRED.add('v14/llama_launch.py')
REQUIRED.add('v14/exclusive_tools.py')
REQUIRED.add('v14/reasoning_policy.py')
REQUIRED.update({'v14/paired_plugins.py', 'v14/paired_catalog.py', 'v14/paired_mcp.py'})
REQUIRED.add('v14/tool_gate.py')
REQUIRED.update({'v14/web_local_adapters.py', 'v14/gateway_automatic.py', 'v14/web_discovery.py', 'v14/web_filters.py', 'v14/web_crawl_policy.py', 'v14/crawler_worker.py'})
REQUIRED.update({'desktop/phone_approval.py', 'desktop/gateway_discovery.py', 'desktop/native/MainWindow.Automatic.cs'})
REQUIRED.update('crawler_worker/' + name for name in (
    'Dockerfile', 'article.cjs', 'worker.py', 'core.in', 'browser.in', 'documents.in', 'package.json', 'NOTICE.md',
    'core.lock', 'browser.lock', 'documents.lock', 'package-lock.json', 'build_pillow.py', 'pillow-build.lock'))
REQUIRED.add('desktop/Update-GatewayService.ps1')
REQUIRED.update({'desktop/interactive_reply.py', 'desktop/native/ConversationDemo.cs',
                 'desktop/native/Core/UiDemo.cs', 'desktop/native/Core/UiDemoExport.cs'})
REQUIRED.add('v14/queue_observation.py')
REQUIRED.add('v14/github_origins.py')
REQUIRED.add('v14/windows_resources.py')
REQUIRED.update({'v14/engineering_memory.py', 'v14/engineering_crypto.py'})
REQUIRED.add('v14/engineering_secret_scan.py')
REQUIRED.update({'v14/task_context.py', 'v14/workspace_lsp.py', 'v14/workspace_process.py', 'v14/workspace_terminal.py'})
REQUIRED.update({'v14/engineering_backup.py', 'v14/engineering_incremental_backup.py', 'v14/maintenance.py', 'v14/debug.py'})
REQUIRED.update({'v14/repository_lifecycle.py', 'v14/adaptive_sampling.py'})
REQUIRED.update({'v14/engineering_batch_plan.py', 'v14/engineering_batch_policy.py', 'v14/github_api_governor.py'})
REQUIRED.update({'v14/conversation_metadata.py', 'benchmarks/__init__.py', 'benchmarks/service.py', 'benchmarks/contracts.py', 'benchmarks/store.py', 'benchmarks/runner.py', 'benchmarks/fixtures.py', 'benchmarks/capstones.py', 'benchmarks/coding.py', 'benchmarks/sandbox.py', 'benchmarks/settings.py'})
REQUIRED.update({'benchmarks/github_intelligence.py', 'benchmarks/github_intelligence_targets.py', 'benchmarks/product_cli.py',
                 'benchmarks/product_trials.py', 'benchmarks/preview_study.py', 'benchmarks/target_review.py', 'grade_external_reference.py'})
REQUIRED.update({'benchmarks/context_experiment.py', 'benchmarks/context_fixture.py', 'benchmarks/context_semantic.py'})
REQUIRED.update({'benchmarks/continuity_authority_qualification.py', 'benchmarks/engineering_rollout.py', 'benchmarks/engineering_gate.py', 'local_repository.py'})
REQUIRED.update({'benchmarks/architecture_corpus.py', 'benchmarks/architecture-corpus-v1.json',
                 'benchmarks/architecture_quality.py'})
REQUIRED.update({'benchmarks/campaign.py', 'benchmarks/campaign_gateway.py', 'benchmarks/campaign_synthetic.py',
                 'benchmarks/campaign_assets/config/lab.example.json', 'benchmarks/campaign_assets/config/quick.json',
                 'benchmarks/campaign_assets/config/comprehensive.json', 'benchmarks/campaign_assets/scripts/Invoke-NativeCampaign.ps1',
                 'benchmarks/campaign_assets/scenarios/github-intelligence-catalog.json', 'benchmarks/NATIVE_CAMPAIGNS.md',
                 'desktop/benchmark_campaigns.py', 'desktop/native/MainWindow.NativeProducts.cs',
                 'desktop/native/Core/NativeProductCampaignPresentation.cs'})
REQUIRED.update({'v14/model_preparation.py', 'v14/model_preparation_routes.py', 'v14/model_preparation_states.py', 'v14/inference_capabilities.py', 'v14/model_lifecycle.py'})
REQUIRED.update({'v14/voice.py', 'v14/voice_process.py', 'voice_worker.py', 'prepare_voice_pack.py', 'setup_voice_cuda.py', 'requirements-voice.txt'})

REQUIRED.update({'desktop/repository_validation.py', 'desktop/repository_validation_panel.py', 'desktop/engineering_setup.py', 'desktop/engineering_setup_panel.py', 'v14/validation_host.py'})
REQUIRED.update({'desktop/workspace_client.py', 'desktop/native/MainWindow.AgentWorkspace.cs', 'desktop/native/MainWindow.NativeGitWorkspace.cs',
                 'v14/workspace_board.py', 'v14/workspace_progress_view.py', 'v14/workspace_commands.py', 'v14/workspace_discovery.py',
                 'v14/workspace_checkpoint.py', 'v14/workspace_intelligence.py', 'v14/workspace_context_pack.py',
                 'v14/workspace_evidence.py', 'v14/workspace_progress.py',
                 'v14/workspace_github_surface.py',
                 'v14/workspace_repository_assets.py',
                 'v14/workspace_next_edit.py', 'v14/workspace_task_plan.py', 'v14/workspace_tool_integrations.py',
                 'v14/agent_config.py', 'v14/agent_runs.py', 'v14/agent_cloud.py', 'v14/agent_http_worker.py', 'v14/agent_local.py',
                 'v14/agent_process.py', 'v14/agent_candidates.py', 'v14/agent_sdk_driver.py', 'v14/agent_cline_driver.mjs'})

# Unconditional first-party imports from gateway_v14.py and its mandatory
# installers must be authenticated before composition. Optional or lazy platform
# integrations keep their existing feature-specific requirements.
REQUIRED.update({
    'benchmark_selected_model.py',
    'benchmarks/verified_python.py',
    'desktop/__init__.py',
    'desktop/addons.py',
    'desktop/benchmark.py',
    'desktop/configuration.py',
    'desktop/control_security.py',
    'desktop/control_store.py',
    'desktop/marketplace.py',
    'desktop/gateway_plugins.py',
    'desktop/plugin_catalog.py',
    'desktop/plugin_creative.py',
    'desktop/plugin_data.py',
    'desktop/plugin_utilities.py',
    'desktop/native/MainWindow.Shell.cs',
    'desktop/native/MainWindow.Visuals.cs',
    'desktop/native/MainWindow.Home.cs',
    'desktop/native/MainWindow.Setup.cs',
    'desktop/native/MainWindow.RenderStudio.cs',
    'desktop/native/MainWindow.MeshStudio.cs',
    'desktop/native/MainWindow.RouterMesh.cs',
    'desktop/native/Core/RouterMesh.cs',
    'desktop/native/Core/RenderStudio.cs',
    'desktop/native/Core/GatewayHomePresentation.cs',
    'desktop/native/MainWindow.Marketplace.cs',
    'desktop/native/MainWindow.Pairing.cs',
    'desktop/native/Core/PluginCatalog.cs',
    'desktop/native/Core/PairingCodePresentation.cs',
    'desktop/development_profiles.py',
    'desktop/github_credentials.py',
    'desktop/github_setup.py',
    'desktop/phone_policies.py',
    'desktop/validation_policy.py',
    'gateway_stream_observation.py',
    'v14/activity.py',
    'v14/backend_observation.py',
    'v14/build_reports.py',
    'v14/capability_inventory.py',
    'v14/code_graph/__init__.py',
    'v14/code_graph/engine.py',
    'v14/code_graph/extract.py',
    'v14/code_graph/fragments.py',
    'v14/code_graph/recovery.py',
    'v14/code_graph/hierarchy.py',
    'v14/code_graph/index_errors.py',
    'v14/code_graph/index_priority.py',
    'v14/code_graph/jvm_impact.py',
    'v14/code_graph/jvm_reachability.py',
    'v14/code_graph/jvm_index_limits.py',
    'v14/code_graph/jvm_index_wire.py',
    'v14/code_graph/source_roles.py',
    'v14/code_graph/paging.py',
    'v14/code_graph/public_github.py',
    'v14/code_graph/service.py',
    'v14/code_graph/sync_receipts.py',
    'v14/code_graph/tools.py',
    'v14/code_graph/unreachable.py',
    'v14/repository_providers.py',
    'v14/repository_provider_access.py',
    'v14/repository_provider_mutations.py',
    'v14/repository_provider_git.py',
    'v14/repository_provider_proposals.py',
    'v14/control_settings.py',
    'v14/conversation_policy.py',
    'v14/conversations.py',
    'v14/copilot_tasks.py',
    'v14/deadlines.py',
    'v14/debug_projection.py',
    'v14/diagnostic_events.py',
    'v14/diagnostic_schema.py',
    'v14/diagnostic_support.py',
    'v14/engineering_artifacts.py',
    'v14/engineering_check_inventory.py', 'v14/engineering_ci_failure.py', 'v14/engineering_ci_wake.py', 'v14/github_collection.py',
    'v14/engineering_defaults.py',
    'v14/engineering_operations.py',
    'v14/engineering_preflight.py',
    'v14/engineering_recovery.py',
    'v14/engineering_rejection.py',
    'v14/engineering_scope.py',
    'v14/engineering_validation.py',
    'v14/engineering_workspace.py',
    'v14/engineering_team.py',
    'v14/errors.py',
    'v14/events.py',
    'v14/execution_binding.py',
    'v14/execution_budget_receipt.py',
    'v14/github_credential_use.py',
    'v14/graph_context.py',
    'v14/inference_budget.py',
    'v14/inference_execution.py',
    'v14/inference_resources.py',
    'v14/inference_device_memory.py',
    'v14/inference_scheduler.py',
    'v14/job_catalog.py',
    'v14/mcp_protocol.py',
    'v14/signed_mcp_manifest.py',
    'v14/pull_change_review.py',
    'v14/engineering_branch_review.py',
    'v14/operator_schedule.py',
    'v14/prefix_cache.py',
    'v14/private_inference.py',
    'v14/profile_metadata.py',
    'v14/readiness.py',
    'v14/retained_work_control.py',
    'v14/scheduled_publications.py',
    'v14/scheduled_validation.py',
    'v14/scheduled_app.py',
    'v14/workspace_companions.py',
    'v14/scheduled_engineering.py',
    'v14/scheduled_engineering_reads.py',
    'v14/engineering_pause.py',
    'v14/engineering_decisions.py',
    'v14/engineering_validation_resources.py',
    'v14/state_lock.py',
    'v14/text_delivery.py',
    'v14/usage.py',
    'v14/workspace_environment.py',
})


REQUIRED.update({'v14/execution_lanes.py', 'v14/inference_resources.py', 'v14/engineering_archive_stream.py',
                 'v14/engineering_cold_history.py', 'v14/engineering_state_history.py'})
REQUIRED.update({'v14/engineering_syntax.py', 'v14/workspace_test_selection.py', 'v14/workspace_resources.py'})
REQUIRED.add('v14/workspace_test_updates.py')
REQUIRED.update({'v14/dependency_update_policy.py', 'v14/workspace_dependency_updates.py'})
REQUIRED.add('v14/workspace_git.py')
REQUIRED.add('v14/workspace_git_retention.py')
REQUIRED.update({'desktop/windows_job.py', 'desktop/managed_backend.py'})
REQUIRED.update({'v14/web_performance.py', 'v14/web_assignments.py'})
REQUIRED.update({'v14/web_intelligence.py', 'v14/web_intelligence_routes.py', 'v14/web_render_worker.py', 'install_web_intelligence.ps1'})
REQUIRED.update({'v14/crawler_contracts.py', 'v14/crawler_ledger.py', 'v14/crawler_inference.py', 'v14/crawler_routes.py'})
REQUIRED.add('v14/retrieval_local.py')
REQUIRED.add('v14/execution_telemetry.py')
REQUIRED.add('v14/academic.py')
REQUIRED.update({'v14/photo_search.py', 'photo_search/compose.yaml', 'photo_search/settings.yml'})
REQUIRED.update({'v14/image_catalog.py', 'v14/image_download.py', 'v14/image_market.py',
                 'v14/image_market_state.py', 'v14/image_model_profiles.py', 'v14/image_model_capabilities.py',
                 'tests/test_image_marketplace.py', 'tests/test_image_install_recovery.py',
                 'tests/test_image_market_routes.py',
                 'tests/test_image_model_discovery.py', 'tests/test_image_tool_catalog.py',
                 'tests/test_image_dispatch_binding.py', 'tests/test_image_desktop_selection.py',
                 'tests/test_image_backend_metadata.py', 'tests/test_image_discovery_concurrency.py',
                 'tests/test_image_ming_install.py', 'tests/test_image_workflow_contracts.py',
                 'desktop/image_access.py', 'tests/test_image_flux3.py'})
REQUIRED.update({'v14/image_comfy.py', 'v14/image_jobs.py', 'v14/image_routes.py', 'v14/image_tools.py', 'v14/image_cloud.py',
                 'desktop/image_setup.py', 'desktop/native/MainWindow.ImageStudio.cs',
                 'desktop/native/Core/ImageModelSelection.cs'})
REQUIRED.add('v14/engineering_intelligence.py')
REQUIRED.update({'v14/unreal_routes.py', 'v14/unreal_jobs.py', 'v14/unreal_mcp.py'})
REQUIRED.update({'desktop/mesh_setup.py', 'desktop/mesh_kandinsky.py', 'v14/kandinsky-windows.json',
                 'tests/test_mesh_managed.py'})
REQUIRED.update({'desktop/mesh_studio.py', 'v14/mesh_comfy.py', 'v14/mesh_jobs.py', 'v14/mesh_routes.py',
                 'v14/mesh_blender.py', 'v14/mesh_blender_worker.py', 'v14/mesh_catalog.py', 'tests/test_mesh_downloads.py'})


def validate_package(root):
    root = Path(root).resolve()
    manifest = json.loads((root / "manifest-v14.json").read_text(encoding="utf-8"))
    hashes = manifest.get("files", {})
    if manifest.get("version") != VERSION or not REQUIRED <= hashes.keys():
        raise ValueError("Incomplete or incompatible v14 manifest")
    for relative, expected in hashes.items():
        path = root / relative
        if Path(relative).is_absolute() or ".." in Path(relative).parts or path.is_symlink() or not path.resolve().is_relative_to(root):
            raise ValueError("Unsafe package path")
        if not path.is_file() or hashlib.sha256(path.read_bytes()).hexdigest() != expected:
            raise ValueError("Package hash mismatch: " + relative)
    return manifest
