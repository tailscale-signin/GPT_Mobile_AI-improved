import io
import json
import os
import socket
from contextlib import closing
import sqlite3
import subprocess
import sys
import tempfile
import threading
import time
import unittest
from pathlib import Path
from http.server import ThreadingHTTPServer
import requests
from test_gateway_v14_http import Backend
from test_gateway_exclusive_contract import payload


class ReviewBackend(Backend):
    def do_POST(self):
        raw = self.rfile.read(int(self.headers.get("Content-Length", 0)))
        body = json.loads(raw or b"{}")
        if self.path == "/v1/chat/completions" and "Review the draft against" in str(
            body.get("messages")
        ):
            type(self).model_requests += 1
            return self.respond(
                {
                    "model": "fixture",
                    "choices": [
                        {
                            "message": {
                                "role": "assistant",
                                "content": json.dumps(
                                    {"verdict": "accept", "reason": "Verified"}
                                ),
                            },
                            "finish_reason": "stop",
                        }
                    ],
                    "usage": {"prompt_tokens": 3, "completion_tokens": 3},
                }
            )
        self.rfile = io.BytesIO(raw)
        return super().do_POST()


class ReasoningCheckpointRestartTest(unittest.TestCase):
    def test_resume_after_draft_without_regenerating(self):
        ReviewBackend.model_requests = 0
        with tempfile.TemporaryDirectory() as td:
            t = Path(td)
            server = ThreadingHTTPServer(("127.0.0.1", 0), ReviewBackend)
            threading.Thread(target=server.serve_forever, daemon=True).start()
            with socket.socket() as s:
                s.bind(("127.0.0.1", 0))
                port = s.getsockname()[1]
            base = f"http://127.0.0.1:{port}"
            root = Path(__file__).resolve().parents[1]
            (t / "mcp.json").write_text('{"mcpServers":{}}')
            env = dict(
                os.environ,
                GATEWAY_HOST="127.0.0.1",
                GATEWAY_PORT=str(port),
                LLAMA_BASE=f"http://127.0.0.1:{server.server_port}",
                GATEWAY_AUTH_MODE="loopback",
                GATEWAY_DURABLE_JOBS="true",
                GATEWAY_JOB_DB=str(t / "jobs.sqlite3"),
                GATEWAY_AUTH_DB=str(t / "auth.sqlite3"),
                GATEWAY_DEBUG_LOG=str(t / "debug.jsonl"),
                GATEWAY_ACTIVITY_STATE=str(t / "activity.json"),
                MCP_CONFIG_PATH=str(t / "mcp.json"),
                PYTHONPATH=str(root),
                NO_PROXY="127.0.0.1,localhost",
                no_proxy="127.0.0.1,localhost",
                MARKER=str(t / "saved"),
            )
            for key in (
                "GATEWAY_ALLOWED_HOSTS",
                "GATEWAY_ALLOWED_ORIGINS",
                "GATEWAY_TRUSTED_USERS",
            ):
                env.pop(key, None)
            code = """
import os, time
from pathlib import Path
import gateway_v14
import v14.exclusive_contract as contract
original = contract.save_text_checkpoint
def pause(*args, **kwargs):
    original(*args, **kwargs)
    Path(os.environ['MARKER']).write_text('saved')
    time.sleep(120)
contract.save_text_checkpoint = pause
gateway_v14.main()
"""
            log = (t / "server.log").open("w+")
            proc = None

            def wait(pred):
                end = time.monotonic() + 25
                while time.monotonic() < end:
                    if proc.poll() is not None:
                        break
                    try:
                        if pred():
                            return
                    except requests.RequestException:
                        pass
                    time.sleep(0.05)
                log.flush()
                raise RuntimeError((t / "server.log").read_text()[-4000:])

            try:
                proc = subprocess.Popen(
                    [sys.executable, "-c", code], env=env, stdout=log, stderr=log
                )
                wait(
                    lambda: requests.get(
                        base + "/gateway/live", timeout=0.5
                    ).status_code
                    == 200
                )
                body = payload()
                body["model"] = "fixture"
                body["messages"][0]["content"] = "Investigate and verify the result"

                def submit():
                    try:
                        requests.post(
                            base + "/v1/chat/completions", json=body, timeout=30
                        )
                    except requests.RequestException:
                        pass

                th = threading.Thread(target=submit, daemon=True)
                th.start()
                wait(lambda: (t / "saved").exists())
                with closing(sqlite3.connect(t / "jobs.sqlite3")) as db, db:
                    job = db.execute(
                        "select job_id from gateway_reasoning_checkpoints"
                    ).fetchone()[0]
                proc.kill()
                proc.wait()
                th.join(3)
                proc = subprocess.Popen(
                    [sys.executable, str(root / "gateway.py")],
                    env=env,
                    stdout=log,
                    stderr=log,
                )
                wait(
                    lambda: requests.get(
                        base + "/gateway/live", timeout=0.5
                    ).status_code
                    == 200
                )
                result = {}

                def done():
                    r = requests.get(
                        base + "/gateway/jobs/" + job + "/result", timeout=1
                    )
                    if r.status_code == 200:
                        result.update(r.json())
                    return result.get("job", {}).get("status") in (
                        "completed",
                        "failed",
                    )

                wait(done)
                assert result["job"]["status"] == "completed", result
                assert ReviewBackend.model_requests == 2, ReviewBackend.model_requests
                with closing(sqlite3.connect(t / "jobs.sqlite3")) as db, db:
                    assert (
                        db.execute(
                            "select count(*) from gateway_reasoning_checkpoints"
                        ).fetchone()[0]
                        == 0
                    )
            finally:
                if proc and proc.poll() is None:
                    proc.kill()
                    proc.wait()
                server.shutdown()
                server.server_close()
                log.close()
