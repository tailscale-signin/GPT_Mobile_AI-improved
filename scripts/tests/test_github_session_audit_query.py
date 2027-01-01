"""Exercise the production session-audit projection against SQLite."""
from pathlib import Path
import sqlite3
import unittest


class SessionAuditQueryTest(unittest.TestCase):
    def test_only_selected_runs_and_complete_measured_usage_are_counted(self):
        source = (Path(__file__).resolve().parents[2] / "app/src/main/kotlin/dev/chungjungsoo/gptmobile/data/database/dao/AgentPersistenceDao.kt").read_text()
        query = source.split("SELECT kind, COUNT(*) AS count,", 1)[1].split('"""', 1)[0]
        query = "SELECT kind, COUNT(*) AS count," + query.replace(":runIds", "?, ?")
        db = sqlite3.connect(":memory:")
        self.addCleanup(db.close)
        db.execute("CREATE TABLE model_invocations (parentRunId TEXT, kind TEXT, estimated INTEGER, status TEXT, inputTokenSource TEXT, outputTokenSource TEXT, inputTokens INTEGER, outputTokens INTEGER, finishReason TEXT)")
        db.executemany("INSERT INTO model_invocations VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)", [
            ("a", "github-claim-extraction", 0, "COMPLETED", "provider_reported", "runtime_reported", 10, 5, "MAX_TOKENS"),
            ("a", "github-claim-extraction", 1, "COMPLETED", "estimated", "estimated", 100, 50, None),
            ("b", "github-claim-extraction", 0, "CANCELED", "provider_reported", "provider_reported", 100, 50, None),
            ("b", "github-output-continuation", 0, "COMPLETED", "estimated", "provider_reported", 100, 50, "tool_calls"),
            ("b", "github-evidence-resume", 0, "COMPLETED", "gateway_reported", "gateway_reported", 20, 5, "tool_use"),
            ("a", "github-execution-continuation", 0, "COMPLETED", "provider_reported", "provider_reported", 20, 9, "stop"),
            ("a", "github-visible-output-continuation", 0, "COMPLETED", "provider_reported", "provider_reported", 12, 7, "length"),
            ("other", "github-claim-extraction", 0, "COMPLETED", "provider_reported", "provider_reported", 100, 50, None),
            ("a", "private-kind", 0, "COMPLETED", "provider_reported", "provider_reported", 100, 50, None),
        ])
        result = {row[0]: row[1:] for row in db.execute(query, ("a", "b"))}
        self.assertEqual(result, {
            "github-claim-extraction": (3, 1, 15, 0, 1),
            "github-output-continuation": (1, 0, None, 1, 0),
            "github-evidence-resume": (1, 1, 25, 1, 0),
            "github-execution-continuation": (1, 1, 29, 0, 0),
            "github-visible-output-continuation": (1, 1, 19, 0, 1),
        })


if __name__ == "__main__":
    unittest.main()
