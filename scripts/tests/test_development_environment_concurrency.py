"""Exercise checked-in candidate admission against Actions' default pending-slot semantics.

The model covers the documented one-running/one-pending concurrency group, not
GitHub runner allocation or execution. Waiting order follows recipe completion,
which need not match the order in which candidate workflows were dispatched.
https://docs.github.com/en/actions/how-tos/write-workflows/choose-when-workflows-run/control-workflow-concurrency
"""
from pathlib import Path
import re
import unittest

import yaml


WORKFLOW = Path(__file__).resolve().parents[2] / '.github/workflows/development-environments.yml'


def render(value, context):
    """Evaluate only the workflow's property lookups and documented OR fallbacks."""
    def expression(match):
        for key in match[1].split('||'):
            key = key.strip()
            if not re.fullmatch(r'[a-zA-Z_][\w]*(?:\.[a-zA-Z_][\w]*)*', key):
                raise AssertionError(f'Unsupported expression in concurrency regression: {key}')
            if context.get(key):
                return str(context[key])
        return ''
    return re.sub(r'\$\{\{\s*(.*?)\s*\}\}', expression, value)


class PendingGroups:
    """Default Actions admission: retain one active job and replace a waiting job."""
    def __init__(self):
        self.groups = {}
        self.states = {}

    def submit(self, identity, policy, context):
        group = render(policy['group'], context).lower()
        active, waiting = self.groups.get(group, (None, None))
        if active is not None and policy.get('cancel-in-progress', False):
            self.states[active] = 'cancelled'
            active = None
        if waiting is not None:
            self.states[waiting] = 'cancelled'
        if active is None:
            self.groups[group] = (identity, None)
            self.states[identity] = 'active'
        else:
            self.groups[group] = (active, identity)
            self.states[identity] = 'pending'


class DevelopmentEnvironmentConcurrencyTest(unittest.TestCase):
    def setUp(self):
        self.workflow = yaml.safe_load(WORKFLOW.read_text())
        self.prepare = self.workflow['jobs']['prepare']

    def context(self, head, profile='android', event='pull_request', recipe='d' * 64):
        return {
            'github.event.pull_request.number': 2651 if event == 'pull_request' else None,
            'github.event.pull_request.head.sha': head if event == 'pull_request' else None,
            # Pull-request github.sha is the merge ref, not the requested source.
            'github.sha': 'f' * 40 if event == 'pull_request' else head,
            'github.ref': 'refs/pull/2651/merge' if event == 'pull_request' else 'refs/heads/main',
            'matrix.profile': profile,
            'needs.recipe.outputs.digest': recipe,
        }

    def test_workflow_admission_is_independent_of_recipe_completion_order(self):
        # Admission occurs at workflow dispatch, before the recipe job completes.
        # A delayed recipe cannot submit a second workflow or cancel the current one.
        self.assertNotIn('concurrency', self.prepare)
        for profile in self.prepare['strategy']['matrix']['profile']:
            with self.subTest(profile=profile):
                groups = PendingGroups()
                groups.submit('old', self.policy(), self.context('a' * 40, profile))
                groups.submit('current', self.policy(), self.context('c' * 40, profile))
                self.assertEqual('cancelled', groups.states['old'])
                self.assertEqual('active', groups.states['current'])
                # Recipe identities do not participate in workflow admission.
                self.assertEqual(self.group('c' * 40, profile, recipe='d' * 64),
                                 self.group('c' * 40, profile, recipe='e' * 64))
                self.assertEqual('active', groups.states['current'])

    def group(self, head, profile='android', event='pull_request', recipe='d' * 64, run_id='1'):
        policy = self.policy(event, run_id)
        return render(policy['group'], self.context(head, profile, event, recipe))

    def policy(self, event='pull_request', run_id='1'):
        policy = self.workflow['concurrency']
        # Bind the exact supported Actions expression, keeping unexpected changes visible.
        self.assertEqual(
            "${{ github.event_name == 'pull_request' && format('development-pr-{0}', github.event.pull_request.number) || format('development-run-{0}', github.run_id) }}",
            policy['group']
        )
        self.assertEqual("${{ github.event_name == 'pull_request' }}", policy['cancel-in-progress'])
        group = 'development-pr-2651' if event == 'pull_request' else f'development-run-{run_id}'
        return {'group': group, 'cancel-in-progress': event == 'pull_request'}

    def test_pr_supersedes_active_but_independent_runs_do_not(self):
        for event in ('pull_request', 'push', 'workflow_dispatch'):
            groups = PendingGroups()
            for identity in ('first', 'second'):
                groups.submit(identity, self.policy(event, identity), self.context('c' * 40, event=event))
            self.assertEqual('cancelled' if event == 'pull_request' else 'active', groups.states['first'])
            self.assertEqual('active', groups.states['second'])

    def test_profiles_share_workflow_admission_and_keep_distinct_artifacts(self):
        groups = {self.group('c' * 40, profile, recipe=recipe)
                  for profile in self.prepare['strategy']['matrix']['profile']
                  for recipe in ('d' * 64, 'e' * 64)}
        self.assertEqual({'development-pr-2651'}, groups)
        self.assertNotIn('concurrency', self.prepare)
        upload = next(step for step in self.prepare['steps'] if step.get('uses', '').startswith('actions/upload-artifact@'))
        artifacts = {render(upload['with']['name'], self.context('c' * 40, profile))
                     for profile in self.prepare['strategy']['matrix']['profile']}
        self.assertEqual(len(self.prepare['strategy']['matrix']['profile']), len(artifacts))

    def test_recipe_checkout_execution_checkout_and_artifact_keep_candidate_identity(self):
        jobs = (self.workflow['jobs']['recipe'], self.prepare)
        upload = next(step for step in self.prepare['steps'] if step.get('uses', '').startswith('actions/upload-artifact@'))
        for event in ('pull_request', 'push', 'workflow_dispatch'):
            outputs = []
            for head in ('b' * 40, 'c' * 40):
                context = self.context(head, event=event)
                for job in jobs:
                    checkout = next(step for step in job['steps'] if step.get('uses', '').startswith('actions/checkout@'))
                    self.assertEqual(head, render(checkout['with']['ref'], context))
                outputs.append(render(upload['with']['name'], context))
            self.assertNotEqual(*outputs)
        execution = next(step for step in self.prepare['steps'] if step.get('name') == 'Prepare image and execute offline')
        self.assertEqual('python gateway/tests/prepared_environment_smoke.py android build/reports/environment.json', render(execution['run'], self.context('c' * 40)))
        self.assertFalse(execution.get('continue-on-error', False))
        self.assertFalse(self.prepare.get('continue-on-error', False))
        self.assertNotIn('if', execution)


if __name__ == '__main__':
    unittest.main()
