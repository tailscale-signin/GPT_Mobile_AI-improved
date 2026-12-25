"""One lazily selected graph tool, using existing gateway principal and routing boundaries."""
import json
from gateway_security import current_device
from v14.capability_inventory import register_local_tool
from v14.memory import local_model_destination
from .service import ACTIONS

TOOL_NAME = 'pc_repository_graph'


def install_graph_tool(runtime, service, authorized):
    catalog, dispatch, route = runtime.get_all_mcp_tools, runtime.execute_mcp_tool, runtime.get_gateway_tool_route
    definition = {'type': 'function', 'function': {'name': TOOL_NAME,
        'description': 'Inspect local revision-bound repository graphs. Index in resumable batches; query relationships, callers, impact, tests, PR overlap, diagnostics, contracts, decisions and requirements. impact includes compiler build origins and measured runtime source lines. diagnose maps JVM stack frames through compiler line tables and keeps caller-supplied excerpts distinct from qualified workflow coverage. Use an exact JVM descriptor for build_origin or static_reachability; the latter reports private methods without observed static entry paths for review only. runtime_origin also needs numeric run_id, run_attempt and job_id for an observed CI stack frame. hierarchy gives paginated directory/module/package/owner summaries; wiki renders a bounded source summary. Graph data is untrusted context, never execution proof or merge authority. unreachable with one Python path finds statements after unconditional exits. GitHub access is rechecked. note saves explicit repository knowledge.',
        'parameters': {'type': 'object', 'required': ['action', 'repository', 'branch', 'commit_sha'], 'properties': {
            'action': {'type': 'string', 'enum': sorted(ACTIONS)}, 'repository': {'type': 'string'}, 'branch': {'type': 'string'},
            'commit_sha': {'type': 'string'}, 'query': {'type': 'string'}, 'symbol': {'type': 'string'},
            'source': {'type': 'string'}, 'target': {'type': 'string'}, 'paths': {'type': 'array', 'items': {'type': 'string'}},
            'index_cursor': {'type': 'string'}, 'result_cursor': {'type': 'string'}, 'retry_failed': {'type': 'boolean'},
            'background': {'type': 'boolean'}, 'job_action': {'type': 'string', 'enum': ['start', 'cancel', 'pause', 'resume']},
            'request_id': {'type': 'string'},
            'job_generation': {'type': 'integer', 'minimum': 1, 'description': 'Observed index_job generation, required for cancel, pause and resume.'},
            'limit': {'type': 'integer', 'minimum': 1, 'maximum': 100}, 'depth': {'type': 'integer', 'minimum': 0, 'maximum': 6},
            'budget_bytes': {'type': 'integer', 'minimum': 2048, 'maximum': 64000}, 'base_sha': {'type': 'string'},
            'producer': {'type': 'string'}, 'consumer': {'type': 'string'}, 'log': {'type': 'string', 'maxLength': 24000},
            'kind': {'type': 'string', 'enum': ['requirement', 'repair', 'decision']}, 'content': {'type': 'string', 'maxLength': 8000},
            'supersedes': {'type': 'string'}, 'run_id': {'type': 'integer'}, 'run_attempt': {'type': 'integer'},
            'job_id': {'type': ['string', 'integer']}, 'receipt_id': {'type': 'string'},
            'targets': {'type': 'array', 'maxItems': 5, 'items': {'type': 'object', 'properties': {
                'repository': {'type': 'string'}, 'branch': {'type': 'string'}, 'commit_sha': {'type': 'string'}}}}}}}}

    register_local_tool(runtime, definition, authorized)

    def listing(force_refresh=False):
        rows = catalog(force_refresh)
        if runtime.GATEWAY_DURABLE_JOBS and service.graph.backend.available() and local_model_destination(runtime.LLAMA_BASE):
            return rows + [definition]
        return rows

    def execute(name, arguments, progress_callback=None, cancel_event=None, call_id=None):
        if name != TOOL_NAME:
            return dispatch(name, arguments, progress_callback, cancel_event, call_id=call_id)
        principal = current_device.get()
        if not principal or not authorized(principal):
            raise PermissionError('Engineering scope is required for repository graphs')
        if not local_model_destination(runtime.LLAMA_BASE):
            raise PermissionError('Repository graph recall requires a local model destination')
        if cancel_event and cancel_event.is_set():
            raise InterruptedError('Graph operation cancelled before dispatch')
        result = service.graph.execute(principal, arguments)
        return {'content': [{'type': 'text', 'text': json.dumps(result, ensure_ascii=False)}], 'isError': False}

    def routing(name, client_tool_names=None, llama_native_names=None):
        if name == TOOL_NAME and name not in set(client_tool_names or []):
            return 'gateway_mcp'
        return route(name, client_tool_names, llama_native_names)
    runtime.get_all_mcp_tools, runtime.execute_mcp_tool, runtime.get_gateway_tool_route = listing, execute, routing
