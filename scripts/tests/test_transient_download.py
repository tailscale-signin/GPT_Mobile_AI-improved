import http.client
import sys
import unittest
from pathlib import Path
from urllib.error import HTTPError, URLError

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import transient_download as transfer


def http_error(code):
    return HTTPError('https://example.test/model', code, 'status', {}, None)


class TransientDownloadTest(unittest.TestCase):
    def run_with(self, outcomes, **options):
        remaining, waits = list(outcomes), []

        def download():
            outcome = remaining.pop(0)
            if isinstance(outcome, BaseException):
                raise outcome
            return outcome
        try:
            return transfer.retry_transient(download, 'model.bin', sleep=waits.append, **options), waits, remaining
        except Exception as error:
            return error, waits, remaining

    def test_interrupted_transport_restarts_and_returns_the_complete_download(self):
        for failure in (TimeoutError('The read operation timed out'), ConnectionResetError(), http.client.IncompleteRead(b''),
                        http.client.RemoteDisconnected(), URLError(TimeoutError()), http_error(503), http_error(429)):
            with self.subTest(failure=repr(failure)):
                self.assertEqual(('model', [3], []), self.run_with([failure, 'model']))

    def test_allowance_is_bounded_and_keeps_the_original_failure(self):
        failures = [TimeoutError(str(index)) for index in range(6)]
        error, waits, remaining = self.run_with(failures)
        self.assertIs(failures[3], error)
        self.assertEqual([3, 10, 30], waits)
        self.assertEqual(2, len(remaining))

    def test_refusals_and_failed_verification_are_never_repeated(self):
        for failure in (http_error(401), http_error(403), http_error(404), ValueError('Asset SHA256 mismatch'), OSError('disk full')):
            with self.subTest(failure=repr(failure)):
                error, waits, remaining = self.run_with([failure, 'unreached'])
                self.assertIs(failure, error)
                self.assertEqual(([], ['unreached']), (waits, remaining))


if __name__ == '__main__':
    unittest.main()
