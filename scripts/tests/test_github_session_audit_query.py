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
        db.execute("CREATE TABLE model_invocations (parentRunId TEXT, kind TEXT, estimated INTEGER, status TEXT, inputTokenSource TEXT, outputTokenSource TEXT, inputTokens INTEGER, outputTokens INTEGER)")
        db.executemany("INSERT INTO model_invocations VALUES (?, ?, ?, ?, ?, ?, ?, ?)", [
            ("a", "github-claim-extraction", 0, "COMPLETED", "provider_reported", "runtime_reported", 10, 5),
            ("a", "github-claim-extraction", 1, "COMPLETED", "estimated", "estimated", 100, 50),
            ("b", "github-claim-extraction", 0, "CANCELED", "provider_reported", "provider_reported", 100, 50),
            ("b", "github-output-continuation", 0, "COMPLETED", "estimated", "provider_reported", 100, 50),
            ("other", "github-claim-extraction", 0, "COMPLETED", "provider_reported", "provider_reported", 100, 50),
            ("a", "private-kind", 0, "COMPLETED", "provider_reported", "provider_reported", 100, 50),
        ])
        result = {row[0]: row[1:] for row in db.execute(query, ("a", "b"))}
        self.assertEqual(result, {
            "github-claim-extraction": (3, 1, 15),
            "github-output-continuation": (1, 0, None),
        })


if __name__ == "__main__":
    unittest.main()
