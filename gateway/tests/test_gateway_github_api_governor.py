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
    def durable(self, path):
        def transaction(action):
            db = sqlite3.connect(path, timeout=10)
            try:
                with db:
                    db.execute('BEGIN IMMEDIATE')
                    return action(db)
            finally:
                db.close()
        return DurableGitHubCooldowns(transaction)

    def test_verified_rotated_credentials_share_capacity_without_merging_other_accounts(self):
        with tempfile.TemporaryDirectory() as directory:
            for persistent in (False, True):
                with self.subTest(persistent=persistent):
                    elapsed = [0.0]
                    now = lambda: 1_800_000_000 + elapsed[0]
                    store = self.durable(Path(directory) / 'primary.sqlite3') if persistent else None
                    governor = GitHubApiGovernor(clock=lambda: elapsed[0], wall=now, cooldowns=store)
                    governor.observe('before-rotation', 200, {'X-RateLimit-Resource': 'core',
                        'X-RateLimit-Remaining': '2', 'X-RateLimit-Reset': '1800000120'})
                    governor.bind_account('before-rotation', 42)
                    governor.bind_account('after-rotation', 42)
                    governor.bind_account('another-account', 99)
                    with governor.lease('before-rotation'):
                        pass
                    # A delayed response or a higher-limit credential cannot
                    # refill the shared allowance in the same observed window.
                    governor.observe('after-rotation', 200, {'X-RateLimit-Resource': 'core',
                        'X-RateLimit-Remaining': '800', 'X-RateLimit-Reset': '1800000120'})
                    with governor.lease('after-rotation'):
                        pass
                    for token in ('before-rotation', 'after-rotation'):
                        with self.assertRaises(GitHubApiRateWait) as caught, governor.lease(token):
                            self.fail('Rotating credentials must not restore primary capacity')
                        self.assertFalse(caught.exception.dispatched)
                        self.assertEqual('OBSERVED_QUOTA_EXHAUSTED', caught.exception.reason)
                    with governor.lease('another-account'), governor.lease('unverified-credential'):
                        pass
                    with governor.lease('after-rotation', resource='search'):
                        pass
                    with self.assertRaises(ValueError):
                        governor.bind_account('after-rotation', 99)
                    for invalid in (True, 0, -1, '42', None):
                        with self.assertRaises(ValueError):
                            governor.bind_account('invalid-actor', invalid)
                    elapsed[0] = 121
                    with governor.lease('after-rotation'):
                        pass

    def test_primary_reservation_is_atomic_across_governors_and_survives_restart(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / 'primary.sqlite3'
            elapsed = [0.0]
            start = lambda: GitHubApiGovernor(clock=lambda: elapsed[0], wall=lambda: 1_800_000_000 + elapsed[0],
                                               cooldowns=self.durable(path))
            first, second = start(), start()
            first.bind_account('first-credential', 42)
            second.bind_account('second-credential', 42)
            first.observe('first-credential', 200, {'X-RateLimit-Resource': 'core',
                'X-RateLimit-Remaining': '1', 'X-RateLimit-Reset': '1800000120'})
            barrier = threading.Barrier(2)
            results = []
            def enter(governor, token):
                barrier.wait(timeout=5)
                try:
                    with governor.lease(token):
                        results.append('admitted')
                except GitHubApiRateWait:
                    results.append('deferred')
            workers = [threading.Thread(target=enter, args=pair) for pair in
                       ((first, 'first-credential'), (second, 'second-credential'))]
            for worker in workers:
                worker.start()
            for worker in workers:
                worker.join(timeout=5)
                self.assertFalse(worker.is_alive())
            self.assertCountEqual(['admitted', 'deferred'], results)
            restarted = start()
            with self.assertRaises(GitHubApiRateWait), restarted.lease('second-credential'):
                self.fail('A restart must retain reservations without response headers')
            elapsed[0] = 121
            restarted.observe('second-credential', 200, {'X-RateLimit-Resource': 'core',
                'X-RateLimit-Remaining': '4', 'X-RateLimit-Reset': '1800000240'})
            with restarted.lease('first-credential'):
                pass
            data = path.read_bytes()
            self.assertNotIn(b'first-credential', data)
            self.assertNotIn(b'second-credential', data)

    def test_verified_account_secondary_cooldown_covers_rotated_credentials_and_restart(self):
        with tempfile.TemporaryDirectory() as directory:
            for persistent in (False, True):
                with self.subTest(persistent=persistent):
                    elapsed = [0.0]
                    wall = lambda: 1_800_000_000 + elapsed[0]
                    path = Path(directory) / 'secondary.sqlite3'
                    start = lambda: GitHubApiGovernor(clock=lambda: elapsed[0], wall=wall,
                        cooldowns=self.durable(path) if persistent else None)
                    first = start()
                    first.bind_account('original-secondary-credential', 42)
                    first.bind_account('same-secondary-account', 42)
                    first.bind_account('independent-secondary-account', 99)
                    first.observe('original-secondary-credential', 403, {'Retry-After': '120',
                        'X-RateLimit-Resource': 'core', 'X-RateLimit-Remaining': '25', 'X-RateLimit-Reset': '1800000600'})
                    elapsed[0] = 30
                    after = start() if persistent else first
                    after.bind_account('rotated-secondary-credential', 42)
                    # A response from an already-running request cannot shorten
                    # the original shared deadline through a second credential.
                    after.observe('rotated-secondary-credential', 429, {'Retry-After': '15'})
                    for token in ('original-secondary-credential', 'same-secondary-account', 'rotated-secondary-credential'):
                        with self.assertRaises(GitHubApiRateWait) as caught, after.lease(token, resource='graphql'):
                            self.fail('An account-wide wait must fence every verified credential')
                        self.assertEqual('RATE_LIMIT_COOLDOWN', caught.exception.reason)
                        self.assertEqual('90', caught.exception.response.headers['Retry-After'])
                        self.assertFalse(caught.exception.dispatched)
                    with after.lease('independent-secondary-account', mutating=True):
                        pass
                    elapsed[0] = 120
                    with after.lease('rotated-secondary-credential', resource='graphql'):
                        pass

    def test_identity_binding_migrates_an_existing_secondary_wait_without_extending_it(self):
        with tempfile.TemporaryDirectory() as directory:
            for persistent in (False, True):
                with self.subTest(persistent=persistent):
                    elapsed = [0.0]
                    wall = lambda: 1_800_000_000 + elapsed[0]
                    store = self.durable(Path(directory) / 'unbound-secondary.sqlite3') if persistent else None
                    governor = GitHubApiGovernor(clock=lambda: elapsed[0], wall=wall, cooldowns=store)
                    governor.observe('not-yet-bound', 429, {'Retry-After': '120'})
                    elapsed[0] = 30
                    governor.bind_account('not-yet-bound', 42)
                    governor.bind_account('same-verified-account', 42)
                    with self.assertRaises(GitHubApiRateWait) as caught, governor.lease('same-verified-account'):
                        self.fail('Identity binding cannot discard a previously observed throttle')
                    self.assertEqual('90', caught.exception.response.headers['Retry-After'])
                    elapsed[0] = 120
                    with governor.lease('same-verified-account'):
                        pass

    def test_foreground_reserve_and_resource_cooldown_follow_verified_account_after_restart(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / 'primary.sqlite3'
            now = lambda: 1_800_000_000.0
            first = GitHubApiGovernor(clock=lambda: 10.0, wall=now, cooldowns=self.durable(path))
            first.bind_account('first-credential', 42)
            first.observe('first-credential', 200, {'X-RateLimit-Resource': 'core',
                'X-RateLimit-Remaining': '101', 'X-RateLimit-Reset': '1800000600'})
            with first.lease('first-credential', reserve=100):
                pass
            after = GitHubApiGovernor(clock=lambda: 0.0, wall=now, cooldowns=self.durable(path))
            after.bind_account('replacement-credential', 42)
            with self.assertRaises(GitHubApiRateWait) as caught, after.lease('replacement-credential', reserve=100):
                self.fail('The foreground reserve must survive credential and process replacement')
            self.assertEqual('FOREGROUND_RESERVE', caught.exception.reason)
            with after.lease('replacement-credential'):
                pass
            first.observe('first-credential', 403, {'X-RateLimit-Resource': 'search',
                'X-RateLimit-Remaining': '0', 'X-RateLimit-Reset': '1800000120'})
            with self.assertRaises(GitHubApiRateWait), after.lease('replacement-credential', resource='search'):
                self.fail('The exhausted primary resource is shared across verified credentials')
            with after.lease('replacement-credential', resource='graphql'):
                pass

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
