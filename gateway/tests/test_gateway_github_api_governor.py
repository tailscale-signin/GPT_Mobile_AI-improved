"""One-in-flight GitHub API and durable cooldown contract."""
import sqlite3
import sys
import tempfile
import threading
import unittest

import requests
from pathlib import Path
from types import SimpleNamespace

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from v14.github_api_governor import DurableGitHubCooldowns, GitHubApiGovernor, GitHubApiRateWait, GitHubTransportWait


class GovernorTests(unittest.TestCase):
    def test_transport_outage_restart_single_probe_and_mutation_fence(self):
        wall = [1_800_000_000.0]
        db = sqlite3.connect(':memory:')
        self.addCleanup(db.close)

        def transaction(action):
            with db:
                return action(db)

        def start():
            return GitHubApiGovernor(wall=lambda: wall[0], cooldowns=DurableGitHubCooldowns(transaction))

        first = start()
        for _ in range(3):
            with self.assertRaises(requests.ConnectionError), first.lease('one'):
                raise requests.ConnectionError('DNS unavailable')
        after = start()
        with self.assertRaises(GitHubTransportWait) as caught, after.lease('one'):
            self.fail('cooldown must survive a restart')
        self.assertFalse(caught.exception.dispatched)
        self.assertIsNone(caught.exception.response)
        with after.lease('other'):
            after.observe('other', 200, {})
        wall[0] += caught.exception.retry_after_seconds
        with self.assertRaises(GitHubTransportWait), after.lease('one', mutating=True):
            self.fail('mutation cannot probe')
        with first.lease('one'):
            with self.assertRaises(GitHubTransportWait), after.lease('one'):
                self.fail('second host cannot take the same half-open slot')
            first.observe('one', 403, {})
        with after.lease('one', mutating=True):
            after.observe('one', 201, {})

    def test_abandoned_probe_expires_and_late_success_cannot_heal_the_new_outage(self):
        from v14.github_api_governor import TransportWindow
        open_window = TransportWindow(5, 3, 100)
        abandoned = open_window.admit(101, False)
        replacement = abandoned.admit(222, False)
        failed = replacement.finish(replacement, 223, 'transient')
        self.assertEqual(failed, failed.finish(abandoned, 224, 'response'))
        self.assertEqual(233, failed.retry_at)

    def test_tls_failures_and_local_admission_do_not_open_transport_circuit(self):
        governor = GitHubApiGovernor()
        for _ in range(4):
            with self.assertRaises(requests.exceptions.SSLError), governor.lease('one'):
                raise requests.exceptions.SSLError('certificate')
        with governor.lease('one', mutating=True):
            governor.observe('one', 200, {})

    def test_one_inflight_per_account_and_independent_accounts(self):
        governor = GitHubApiGovernor()
        barrier = threading.Event()
        completed = threading.Event()
        def second():
            with governor.lease('same'):
                completed.set()
        with governor.lease('same'):
            thread = threading.Thread(target=second)
            thread.start()
            self.assertFalse(completed.wait(.2))
            with governor.lease('other'):
                self.assertFalse(completed.is_set())
        self.assertTrue(completed.wait(2))
        thread.join(2)

    def test_429_returns_cooldown_without_a_busy_retry(self):
        now = [100.0]
        governor = GitHubApiGovernor(clock=lambda: now[0], wall=lambda: 1_800_000_000)
        governor.observe('account', 429, {'Retry-After': '600'})
        with self.assertRaises(GitHubApiRateWait) as caught:
            with governor.lease('account'):
                self.fail('cooldown must block physical dispatch')
        self.assertEqual(429, caught.exception.response.status_code)
        self.assertGreaterEqual(int(caught.exception.response.headers['Retry-After']), 600)
        now[0] += 601
        with governor.lease('account'):
            pass

    def test_restart_restores_only_exhausted_resource_and_credential(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / 'cooldowns.sqlite3'

            def transaction(fn):
                db = sqlite3.connect(path)
                try:
                    with db:
                        return fn(db)
                finally:
                    db.close()

            wall = [1_800_000_000]
            before = GitHubApiGovernor(clock=lambda: 200.0, wall=lambda: wall[0],
                                       cooldowns=DurableGitHubCooldowns(transaction))
            before.observe('one', 403, {'X-RateLimit-Resource': 'search', 'X-RateLimit-Remaining': '0',
                                        'X-RateLimit-Reset': str(wall[0] + 120)})
            before.observe('two', 429, {'Retry-After': '120'})
            wall[0] += 61
            now = [7.0]
            after = GitHubApiGovernor(clock=lambda: now[0], wall=lambda: wall[0],
                                      cooldowns=DurableGitHubCooldowns(transaction))
            with after.lease('one'):
                pass
            with after.lease('three', resource='search'):
                pass
            with self.assertRaises(GitHubApiRateWait) as caught:
                with after.lease('one', resource='search'):
                    self.fail('the primary resource cooldown must survive a restart')
            self.assertEqual('59', caught.exception.response.headers['Retry-After'])
            with self.assertRaises(GitHubApiRateWait):
                with after.lease('two', resource='graphql'):
                    self.fail('the account-wide cooldown must survive a restart')
            now[0] += 60
            with after.lease('one', resource='search'), after.lease('two', resource='graphql'):
                pass

    def test_live_governors_refresh_shared_cooldown_before_dispatch(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / 'cooldowns.sqlite3'

            def transaction(fn):
                db = sqlite3.connect(path)
                try:
                    with db:
                        return fn(db)
                finally:
                    db.close()

            wall = [1_800_000_000.0]
            elapsed = [0.0]
            first = GitHubApiGovernor(clock=lambda: 100 + elapsed[0], wall=lambda: wall[0] + elapsed[0],
                                      cooldowns=DurableGitHubCooldowns(transaction))
            second = GitHubApiGovernor(clock=lambda: 7 + elapsed[0], wall=lambda: wall[0] + elapsed[0],
                                       cooldowns=DurableGitHubCooldowns(transaction))
            # Both governors already hold local account records before the restriction.
            with first.lease('one'), second.lease('one'):
                pass
            first.observe('one', 403, {'X-RateLimit-Resource': 'search', 'X-RateLimit-Remaining': '0',
                                       'X-RateLimit-Reset': str(int(wall[0] + 120))})
            with self.assertRaises(GitHubApiRateWait) as caught, second.lease('one', resource='search'):
                self.fail('an already-running governor must honor a committed resource cooldown')
            self.assertFalse(caught.exception.dispatched)
            self.assertEqual('OBSERVED_QUOTA_EXHAUSTED', caught.exception.reason)
            self.assertEqual('120', caught.exception.response.headers['Retry-After'])
            with second.lease('one'), second.lease('other', resource='search'):
                pass
            first.observe('one', 429, {'Retry-After': '180'})
            # An older in-flight response cannot shorten the shared deadline.
            second.observe('one', 429, {'Retry-After': '30'})
            elapsed[0] += 31
            with self.assertRaises(GitHubApiRateWait) as caught, second.lease('one', mutating=True):
                self.fail('shared account cooldown must fence new mutations')
            self.assertEqual('RATE_LIMIT_COOLDOWN', caught.exception.reason)
            self.assertEqual('149', caught.exception.response.headers['Retry-After'])
            self.assertFalse(caught.exception.dispatched)
            elapsed[0] += 150
            with second.lease('one', resource='search'), first.lease('one'):
                pass

    def test_mixed_throttle_keeps_resource_reset_and_credential_wait_across_restart(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / 'cooldowns.sqlite3'

            def transaction(fn):
                db = sqlite3.connect(path)
                try:
                    with db:
                        return fn(db)
                finally:
                    db.close()

            wall = 1_800_000_000
            for seconds in (45, 180):
                with self.subTest(retry_after=seconds):
                    token = 'test-credential-' + str(seconds)
                    elapsed = [0.0]
                    retained = DurableGitHubCooldowns(transaction)
                    before = GitHubApiGovernor(clock=lambda: elapsed[0], wall=lambda: wall + elapsed[0], cooldowns=retained)
                    before.observe(token, 429, {'Retry-After': str(seconds), 'X-RateLimit-Resource': 'search',
                                               'X-RateLimit-Remaining': '0', 'X-RateLimit-Reset': str(wall + 120)})
                    self.assertEqual({'search': wall + 120, 'account': wall + seconds},
                                     retained.load(before._identity(token), wall))
                    elapsed[0] = 15
                    after = GitHubApiGovernor(clock=lambda: elapsed[0] - 15, wall=lambda: wall + elapsed[0], cooldowns=retained)
                    with self.assertRaises(GitHubApiRateWait) as search, after.lease(token, resource='search'):
                        self.fail('The search request must stay parked through both deadlines')
                    with self.assertRaises(GitHubApiRateWait) as core, after.lease(token, mutating=True):
                        self.fail('Another resource must honor the explicit credential cooldown')
                    self.assertEqual(str(max(120, seconds) - 15), search.exception.response.headers['Retry-After'])
                    self.assertEqual(str(seconds - 15), core.exception.response.headers['Retry-After'])
                    self.assertFalse(search.exception.dispatched)
                    self.assertFalse(core.exception.dispatched)
                    with after.lease('independent-credential', resource='search'):
                        pass
                    elapsed[0] = seconds
                    with after.lease(token):
                        pass
                    if seconds < 120:
                        with self.assertRaises(GitHubApiRateWait) as still_parked, after.lease(token, resource='search'):
                            self.fail('Credential recovery must not clear the primary quota')
                        self.assertEqual('75', still_parked.exception.response.headers['Retry-After'])
                    elapsed[0] = max(120, seconds)
                    with after.lease(token, resource='search'):
                        pass

    def test_secondary_403_paces_and_auth_403_does_not(self):
        now = [10.0]
        governor = GitHubApiGovernor(clock=lambda: now[0], wall=lambda: 1_800_000_000)
        governor.observe('readonly', 403, {})
        with governor.lease('readonly'):
            pass
        governor.observe('readonly', 403, {'X-RateLimit-Remaining': '0'})
        with self.assertRaises(GitHubApiRateWait):
            with governor.lease('readonly'):
                pass

    def test_non_mapping_response_headers_do_not_break_observation(self):
        governor = GitHubApiGovernor()
        governor.observe('account', 200, object())
        with governor.lease('account'):
            pass

    def test_observed_core_reserve_defers_only_bulk_reads_and_expires_at_reset(self):
        now = [100.0]
        governor = GitHubApiGovernor(clock=lambda: now[0], wall=lambda: 1_800_000_000 + now[0] - 100)
        governor.observe('account', 200, {'X-RateLimit-Resource': 'core', 'X-RateLimit-Remaining': '101',
                                       'X-RateLimit-Reset': '1800000600'})
        with governor.lease('account', reserve=100):
            pass
        # Admission spends the last bulk request even with missing response headers.
        with self.assertRaises(GitHubApiRateWait) as caught:
            with governor.lease('account', reserve=100):
                self.fail('bulk reads must preserve the foreground allowance')
        self.assertFalse(caught.exception.dispatched)
        self.assertEqual('FOREGROUND_RESERVE', caught.exception.reason)
        self.assertEqual('600', caught.exception.response.headers['Retry-After'])
        with governor.lease('account'):
            pass
        with governor.lease('account', resource='search', reserve=100):
            pass
        with governor.lease('another-account', reserve=100):
            pass
        now[0] += 601
        with governor.lease('account', reserve=100):
            pass

    def test_reserve_requires_valid_observed_core_metadata_and_zero_blocks_all_core_reads(self):
        governor = GitHubApiGovernor(clock=lambda: 100.0, wall=lambda: 1_800_000_000)
        cases = [{}, {'X-RateLimit-Resource': 'search', 'X-RateLimit-Remaining': '0', 'X-RateLimit-Reset': '1800000600'},
                 {'X-RateLimit-Resource': 'core', 'X-RateLimit-Remaining': '0'},
                 {'X-RateLimit-Resource': 'core', 'X-RateLimit-Remaining': '-1', 'X-RateLimit-Reset': '1800000600'},
                 {'X-RateLimit-Resource': 'core', 'X-RateLimit-Remaining': '9' * 5000, 'X-RateLimit-Reset': '1800000600'},
                 {'X-RateLimit-Resource': 'core', 'X-RateLimit-Remaining': '0', 'X-RateLimit-Reset': 'NaN'}]
        for headers in cases:
            governor.observe('account', 200, headers)
            with governor.lease('account', reserve=100):
                pass
        governor.observe('account', 200, {'X-RateLimit-Resource': 'core', 'X-RateLimit-Remaining': '0',
                                       'X-RateLimit-Reset': '1800000600'})
        with self.assertRaises(GitHubApiRateWait) as caught:
            with governor.lease('account'):
                pass
        self.assertEqual('OBSERVED_QUOTA_EXHAUSTED', caught.exception.reason)

    def test_retry_delay_distinguishes_access_rejection_and_authoritative_rate_waits(self):
        self.assertIsNone(GitHubApiGovernor.retry_delay(403, {}, 1_800_000_000))
        self.assertEqual(60, GitHubApiGovernor.retry_delay(429, {}, 1_800_000_000))
        self.assertEqual(900, GitHubApiGovernor.retry_delay(403, {'X-RateLimit-Remaining': '0',
                                                             'X-RateLimit-Reset': '1800000900'}, 1_800_000_000))
        self.assertEqual(120, GitHubApiGovernor.retry_delay(429, {'Retry-After': '120'}, 1_800_000_000))
        self.assertEqual(120, GitHubApiGovernor.retry_delay(429, {'Retry-After': '120', 'X-RateLimit-Remaining': '4000',
                                                               'X-RateLimit-Reset': '1800003600'}, 1_800_000_000))
        self.assertEqual(60, GitHubApiGovernor.retry_delay(429, {'X-RateLimit-Remaining': '4000',
                                                              'X-RateLimit-Reset': '1800003600'}, 1_800_000_000))


if __name__ == '__main__':
    unittest.main()
