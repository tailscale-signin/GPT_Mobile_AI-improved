#!/usr/bin/env python3
"""Optional live extraction probe for a loopback OpenAI-compatible model. No tools or remote API keys."""
import http.client
import json
import os
import sys


def run(trial):
    connection = http.client.HTTPConnection("127.0.0.1", int(os.environ["ENGINE16_MODEL_PORT"]), timeout=90)
    body = dict(model=os.environ["ENGINE16_MODEL"], seed=16, temperature=0, stream=False,
                max_tokens=min(32, trial["allocation"]["answer_ceiling"]),
                messages=[dict(role="user", content="\n".join((trial["packet"], trial["question"], trial["instruction"])))])
    try:
        connection.request("POST", "/v1/chat/completions", json.dumps(body), {"Content-Type": "application/json"})
        response = connection.getresponse()
        if response.status != 200:
            return dict(completed=False, cause="quota" if response.status == 429 else "provider")
        result = json.loads(response.read(1024 * 1024))
        choice = result["choices"][0]
        text = choice["message"]["content"]
        complete = choice["finish_reason"] == "stop" and bool(text.strip())
        return dict(completed=complete, answer=text, tokens=result.get("usage", {}).get("total_tokens"),
                    tools=0, successful_tools=0, cause=None if complete else "provider")
    except TimeoutError:
        return dict(completed=False, cause="timeout")
    except (OSError, http.client.HTTPException, KeyError, ValueError, IndexError, TypeError):
        return dict(completed=False, cause="provider")
    finally:
        connection.close()


if __name__ == "__main__":
    print(json.dumps(run(json.load(sys.stdin))))
