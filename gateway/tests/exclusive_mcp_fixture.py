"""Local stdio MCP fixture for exclusive execution tests."""
import json
import sys

for line in sys.stdin:
    request = json.loads(line)
    if 'id' not in request:
        continue
    method = request.get('method')
    if method == 'initialize':
        result = {'protocolVersion': request['params']['protocolVersion'],
                  'capabilities': {'tools': {}}, 'serverInfo': {'name': 'fixture', 'version': '1'}}
    elif method == 'tools/list':
        result = {'tools': [{'name': 'get_issue', 'description': 'Read an issue',
                             'inputSchema': {'type': 'object', 'properties': {'number': {'type': 'integer'}},
                                             'required': ['number'], 'additionalProperties': False}}]}
    elif method == 'tools/call':
        result = {'content': [{'type': 'text', 'text': 'Issue evidence ' + str(request['params']['arguments']['number'])}]}
    else:
        result = {}
    print(json.dumps({'jsonrpc': '2.0', 'id': request['id'], 'result': result}), flush=True)
