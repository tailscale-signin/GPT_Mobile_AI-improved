"""Shared acquisition deadlines do not renew or delay evidence delivery."""
import unittest

from v14.web_crawl_policy import AcquisitionWindow, TURN_ACQUISITION_SECONDS, WebError, limits


class WebAcquisitionWindowTests(unittest.TestCase):
    def test_interactive_levels_match_android_without_rewriting_standalone_contracts(self):
        self.assertEqual({
            'instant': 3, 'fast': 6, 'medium': 20, 'high': 30,
            'extra_high': 60, 'pro': 120, 'ultra': 180,
        }, TURN_ACQUISITION_SECONDS)
        self.assertEqual(900, limits({'level': 'pro'}, 'web_crawl')['timeSeconds'])
        self.assertEqual(15, limits({'level': 'instant'}, 'web_crawl')['timeSeconds'])

    def test_ultra_defaults_to_180_seconds_and_explicit_limits_can_only_narrow_it(self):
        for operation in ('web_search', 'web_read', 'web_extract', 'web_crawl', 'web_research'):
            self.assertEqual(180, limits({'level': 'ultra'}, operation)['timeSeconds'])
            self.assertEqual(180, limits({'level': 'ultra', 'timeSeconds': 900}, operation)['timeSeconds'])
            self.assertEqual(7, limits({'level': 'ultra', 'timeSeconds': 7}, operation)['timeSeconds'])

    def test_preparation_does_not_start_clock_and_child_calls_do_not_renew_it(self):
        now = [0.0]
        window = AcquisitionWindow(180, lambda: now[0])
        now[0] = 900.0
        self.assertFalse(window.expired())
        self.assertEqual(180, window.remaining())
        now[0] += 61
        self.assertEqual(119, window.remaining())
        self.assertFalse(window.expired())
        now[0] += 118.5
        self.assertEqual(1, window.remaining())
        self.assertFalse(window.expired())
        now[0] += .5
        self.assertTrue(window.expired())
        with self.assertRaises(WebError) as failure:
            window.remaining()
        self.assertEqual('WEB_ACQUISITION_EXHAUSTED', failure.exception.code)
        now[0] += 500
        with self.assertRaises(WebError):
            window.remaining()

    def test_window_is_a_ceiling_and_can_return_immediately(self):
        now = [20.0]
        window = AcquisitionWindow(180, lambda: now[0])
        self.assertEqual(180, window.remaining())
        now[0] += .2
        self.assertFalse(window.expired())
        self.assertEqual(180, window.remaining())
        self.assertEqual(200.0, window.deadline)

    def test_invalid_allowances_do_not_create_unbounded_jobs(self):
        for invalid in (0, -1, 901, True, 180.5, '180', None):
            with self.subTest(allowance=invalid), self.assertRaises(ValueError):
                AcquisitionWindow(invalid)


if __name__ == '__main__':
    unittest.main()
