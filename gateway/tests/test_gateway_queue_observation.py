"""Exercise positions against the actual admission owners and durable eligibility rules."""
import threading
import time
import unittest
from types import SimpleNamespace
from unittest.mock import patch

import test_gateway_v14_engineering as engineering_fixtures
from v14.inference_scheduler import FairInferenceScheduler, Ticket
from v14.service import ServiceState
from v14.job_catalog import catalog


class InferenceQueueObservationTests(unittest.TestCase):
    def test_lane_positions_follow_cancel_and_admit_without_inventing_global_fifo(self):
        scheduler = FairInferenceScheduler(1)
        active = scheduler.acquire('interactive')
        cancelled = {name: threading.Event() for name in ('a', 'b', 'c')}
        queued = {name: threading.Event() for name in cancelled}
        errors, threads = [], []

        def work(name, lane):
            try:
                ticket = scheduler.acquire(lane, job_id=name, job_kind='engineering' if name == 'b' else 'generation',
                    cancelled=cancelled[name].is_set, progress=lambda event: queued[name].set(), timeout=5)
                scheduler.release(ticket)
            except InterruptedError:
                pass
            except BaseException as error:
                errors.append(error)

        try:
            for name, lane in [('a', 'interactive'), ('b', 'background'), ('c', 'interactive')]:
                thread = threading.Thread(target=work, args=(name, lane))
                threads.append(thread)
                thread.start()
                self.assertTrue(queued[name].wait(2))
            first = scheduler.queue_observations(100.0)
            self.assertEqual([1, 2], [first['generation', name]['position'] for name in ('a', 'c')])
            self.assertEqual(1, first['engineering', 'b']['position'])
            self.assertEqual('background', first['engineering', 'b']['lane'])
            self.assertEqual({'inference_lane'}, {value['scope'] for value in first.values()})
            cancelled['a'].set()
            threads[0].join(2)
            second = scheduler.queue_observations(101.0)
            self.assertNotIn(('generation', 'a'), second)
            self.assertEqual(1, second['generation', 'c']['position'])
            self.assertNotEqual(first['generation', 'c']['revision'], second['generation', 'c']['revision'])
        finally:
            scheduler.release(active)
            for signal in cancelled.values():
                signal.set()
            for thread in threads:
                thread.join(2)
        self.assertEqual([], errors)
        self.assertEqual({}, scheduler.queue_observations(102.0))
        self.assertEqual(0, scheduler.snapshot()['active'])

    def test_generation_projection_uses_the_same_pending_order_as_worker_admission(self):
        service = ServiceState(1)
        # This is the physical worker registration, not job catalog timestamps.
        with service.capacity:
            service.pending.update(c=(3, 'c'), a=(1, 'a'), b=(2, 'b'))
        first = service.queue_observations(100.0)
        self.assertEqual({'a': 1, 'b': 2, 'c': 3}, {key: value['position'] for key, value in first.items()})
        with service.capacity:
            service.pending.pop('a')
        second = service.queue_observations(101.0)
        self.assertEqual(1, second['b']['position'])
        self.assertNotEqual(first['b']['revision'], second['b']['revision'])
        service.draining = True
        self.assertEqual({}, service.queue_observations(102.0))

    def test_parallel_tickets_do_not_fabricate_one_task_rank_or_hide_active_execution(self):
        scheduler = FairInferenceScheduler(2)
        first = Ticket('first', 'interactive', 0, 0, 0, 0, job_id='same-job', job_kind='engineering')
        second = Ticket('second', 'background', 1, 0, 0, 0, job_id='same-job', job_kind='engineering')
        with scheduler.condition:
            scheduler.queues['interactive'].append(first)
            scheduler.queues['background'].append(second)
        observation = scheduler.queue_observations(100.0)['engineering', 'same-job']
        self.assertIsNone(observation['position'])
        self.assertIsNone(observation['lane'])
        with scheduler.condition:
            scheduler.queues['interactive'].remove(first)
            scheduler.active[first.id] = first
        self.assertEqual({}, scheduler.queue_observations(101.0))


class EngineeringQueueObservationTests(unittest.TestCase):
    setUp = engineering_fixtures.DurableEngineeringTests.setUp
    tearDown = engineering_fixtures.DurableEngineeringTests.tearDown

    def test_real_worker_rank_excludes_occupied_branches_decisions_and_future_retries(self):
        entries = []
        for index, branch in enumerate(('active', 'waiting', 'active', 'future', 'decision')):
            job = self.store.create('owner', dict(self.request, request_id='queue-' + str(index), chat_id=20 + index, branch='feature/' + branch))
            self.store.tx(lambda db, index=index, job=job: db.execute('UPDATE engineering_jobs SET next_at=? WHERE id=?', (self.time - 10 + index, job['id'])))
            entries.append(job)
        self.store.tx(lambda db: db.execute('UPDATE engineering_jobs SET next_at=? WHERE id=?', (self.time + 50, entries[3]['id'])))
        decision, lease, _ = self.store.claim(entries[4]['id'])
        self.store.complete(decision, lease, 'NEEDS_INPUT', {})
        entered, release = threading.Event(), threading.Event()

        def tick(job_id):
            self.assertEqual(entries[0]['id'], job_id)
            self.assertIsNotNone(self.store.claim(job_id))
            entered.set()
            release.wait(5)

        self.service.tick = tick
        with patch.dict('os.environ', {'GATEWAY_ENGINEERING_WORKERS': '1'}):
            self.service.start()
            try:
                self.assertTrue(entered.wait(2))
                until = time.monotonic() + 2
                while not self.service.scheduling_snapshot[1] and time.monotonic() < until:
                    time.sleep(.01)
                ranks = self.service.queue_observations(self.time)
                self.assertEqual({entries[1]['id']}, set(ranks))
                self.assertEqual(1, ranks[entries[1]['id']]['position'])
                self.assertEqual('engineering_workers', ranks[entries[1]['id']]['scope'])
                principal = SimpleNamespace(id='owner', local_admin=True, scopes={'engineering'})
                ownership = SimpleNamespace(owned_job_ids=lambda ids, owner: set())
                page = catalog(self.store.conversations, self.service, principal, ownership)
                waiting = next(row for row in page['items'] if row['job_id'] == entries[1]['id'])
                future = next(row for row in page['items'] if row['job_id'] == entries[3]['id'])
                self.assertEqual(ranks[entries[1]['id']], waiting['queue_observation'])
                self.assertIsNone(future['queue_position'])
                self.assertNotIn('queue_observation', future)
                current = self.store.get(entries[1]['id'])
                self.store.control(current['id'], 'owner', 'cancel', current['revision'])
                self.assertEqual({}, self.service.queue_observations(self.time))
                self.time += 51
                self.assertEqual({entries[3]['id']}, set(self.service.queue_observations(self.time)))
            finally:
                self.service.stop.set()
                self.service.wake.set()
                release.set()
                self.service.thread.join(4)
        self.assertFalse(self.service.thread.is_alive())
        self.assertEqual({}, self.service.queue_observations(self.time))

    def test_model_lane_wait_changes_engineering_catalog_state_and_counts_together(self):
        job = self.store.create('owner', self.request)
        self.assertIsNotNone(self.store.claim(job['id']))
        scheduler = self.service.scheduler
        active = scheduler.acquire('interactive')
        waiting, cancel = threading.Event(), threading.Event()

        def work():
            try:
                ticket = scheduler.acquire('background', job_id=job['id'], job_kind='engineering',
                    cancelled=cancel.is_set, progress=lambda event: waiting.set(), timeout=5)
                scheduler.release(ticket)
            except InterruptedError:
                pass

        worker = threading.Thread(target=work)
        worker.start()
        try:
            self.assertTrue(waiting.wait(2))
            principal = SimpleNamespace(id='owner', local_admin=True, scopes={'engineering'})
            page = catalog(self.store.conversations, self.service, principal, SimpleNamespace(owned_job_ids=lambda ids, owner: set()), state='queued')
            self.assertEqual(1, page['counts']['queued'])
            self.assertEqual(0, page['counts']['running'])
            self.assertEqual(job['id'], page['items'][0]['job_id'])
            self.assertEqual('queued', page['items'][0]['state'])
            self.assertEqual('inference_lane', page['items'][0]['queue_observation']['scope'])
            self.assertEqual('background', page['items'][0]['queue_observation']['lane'])
        finally:
            cancel.set()
            scheduler.release(active)
            worker.join(2)
        self.assertFalse(worker.is_alive())


if __name__ == '__main__':
    unittest.main()
