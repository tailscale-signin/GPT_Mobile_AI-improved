"""Exercise every advertised GitHub inspection through the host dispatch owner.

Only the HTTP provider is substituted. A passing contract does not authorize
a live mutation or prove provider availability.
"""
from contextlib import contextmanager
from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import test_gateway_github_children as children
import test_gateway_github_surface as fixtures
from v14.engineering_backend import is_graphql_read
from v14 import workspace_github_surface as surface


class CatalogExecutionTests(unittest.TestCase):
    @contextmanager
    def admitted(self, name):
        case = children.WorkspaceChildrenTests()
        try:
            case.setUp()
            case.metadata.update(has_issues=True, has_discussions=True)
            yield case
            self.assertEqual([], case.documents, name)
            for method, url, options in case.calls:
                if method != 'GET':
                    self.assertTrue(url.endswith('/graphql'))
                    self.assertTrue(is_graphql_read('/graphql', method, options['json']))
        finally:
            case.doCleanups()

    def empty(self, case, operation):
        if operation in surface.REST_OPERATIONS:
            key = surface.REST_OPERATIONS[operation][1]
            return fixtures.response({key: [], 'total_count': 0} if key else [])
        number = 8 if surface.GRAPH_OPERATIONS[operation][1] else None
        return fixtures.response(case.graph([], parent=number))

    def test_all_named_inspections_dispatch_an_authorized_bound_request(self):
        seen = set()
        for entry in surface.capabilities()['operations']:
            name, key = entry['operation'], entry['required_identifier']
            with self.subTest(name), self.admitted(name) as case:
                if name == 'discussion_replies':
                    case.documents = [fixtures.response(case.graph([{'id': 'C-1', 'bodyText': 'parent'}], parent=8)),
                                      case.nested('C-1', [], discussion=8)]
                    case.execute('discussion_comments', discussion_number=8)
                    result = case.child(name, comment_id='C-1')
                elif name == 'package_versions':
                    package = {'id': 'PK-1', 'repository': {'nameWithOwner': 'owner/repo'}}
                    case.documents = [fixtures.response(case.graph([package])), case.nested('PK-1', [])]
                    case.execute('packages')
                    result = case.child(name, package_id='PK-1')
                else:
                    case.documents = [self.empty(case, name)]
                    result = case.execute(name, **({key: 8} if key else {}))
                self.assertTrue(result['pagination_complete'])
                self.assertEqual(0, result['record_count'])
                self.assertEqual(name, result['operation'])
                self.assertTrue(case.calls)
                self.assertNotIn(name, seen)
                seen.add(name)
        self.assertEqual(set(surface.REST_OPERATIONS) | set(surface.GRAPH_OPERATIONS), seen)

    def test_every_composite_workflow_dispatches_its_advertised_steps_in_order(self):
        seen = set()
        for entry in surface.capabilities()['workflows']:
            name, key = entry['workflow'], entry['required_identifier']
            with self.subTest(name), self.admitted(name) as case:
                case.documents = [fixtures.response([surface.REST_PIN])]
                case.documents.extend(self.empty(case, step) for step in entry['steps'])
                result = case.execute('workflow', workflow=name, **({key: 8} if key else {}))
                self.assertTrue(result['pagination_complete'])
                self.assertFalse(result['completion_authority'])
                self.assertEqual(entry['steps'], [row['operation'] for row in result['steps']])
                self.assertEqual(len(entry['steps']), result['pages_fetched'])
                self.assertNotIn(name, seen)
                seen.add(name)
        self.assertEqual(set(surface.WORKFLOWS), seen)
