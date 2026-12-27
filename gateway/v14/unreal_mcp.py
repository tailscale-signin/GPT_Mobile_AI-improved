"""Bounded, local-only Epic Unreal MCP adapter for the two Nexus Link functions."""
from __future__ import annotations

from contextlib import suppress
import http.client as http
import json
import re
import socket
import threading
import time

HOST, PATH = "127.0.0.1", "/mcp"
DEADLINE = 15.0
MAX_RESPONSE = 2 * 1024 * 1024
MAX_PAGES, MAX_TOOLS = 8, 1000
REVISIONS = ("2025-11-25", "2025-06-18", "2025-03-26")
TOOLSET = "NexusLink.NexusStudioToolset"
STATUS = "GetStudioStatus"
SUBMIT = "SubmitStudioJob"
UUID4 = r"[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}"
CLIENT = {"name": "nexus-link", "version": "1.0.0"}
METHODS = {"initialize", "notifications/initialized", "tools/list", "tools/call"}


class ProbeError(Exception):
    """Safe local diagnostic. Never print a remote error, description or session."""


def check(ok: bool, message: str) -> None:
    if not ok:
        raise ProbeError(message)


def _object(pairs):
    obj = dict(pairs)
    check(len(obj) == len(pairs), "Duplicate JSON field.")
    return obj


def _bad_number(_):
    raise ProbeError("Unsupported JSON number.")


def _decode(raw):
    try:
        return json.loads(raw.decode("utf-8-sig"), object_pairs_hook=_object,
                          parse_constant=_bad_number)
    except (ValueError, RecursionError):
        raise ProbeError("Malformed JSON response.") from None


def _result(message, request_id, *, stream=False):
    check(isinstance(message, dict) and message.get("jsonrpc") == "2.0",
          "Expected a JSON-RPC 2.0 object.")
    if stream and "id" not in message and "method" in message:
        check(isinstance(message["method"], str) and message["method"].startswith("notifications/")
              and "result" not in message and "error" not in message, "Unexpected notification.")
        return None
    check("method" not in message and type(message.get("id")) is int and message["id"] == request_id,
          "Unexpected RPC method or response ID.")
    check("error" not in message, "Server rejected discovery. Check the configured MCP revision.")
    check(isinstance(message.get("result"), dict), "Expected an object result.")
    return message["result"]


def _read_response(response, request_id):
    length = response.getheader("Content-Length")
    if length is not None:
        check(bool(re.fullmatch(r"[0-9]{1,10}", length)) and int(length) <= MAX_RESPONSE,
              "Invalid or excessive Content-Length.")
        check(response.getheader("Transfer-Encoding") is None, "Ambiguous response framing.")
    check(response.getheader("Content-Encoding", "identity").lower() == "identity",
          "Compressed responses are disabled.")
    mime = response.getheader("Content-Type", "").split(";")[0].strip().lower()
    if mime == "application/json":
        raw = response.read(MAX_RESPONSE + 1)
        check(len(raw) <= MAX_RESPONSE, "Response exceeds byte limit.")
        check(length is None or len(raw) == int(length), "Incomplete JSON response.")
        return _result(_decode(raw), request_id)

    check(mime == "text/event-stream", "Expected JSON or SSE.")
    # A Streamable HTTP POST may leave its stream open after the matching event.
    left, parts = MAX_RESPONSE, []
    while True:
        line = response.readline(left + 1)
        left -= len(line)
        check(left >= 0, "SSE response exceeds byte limit.")
        check(bool(line), "Stream ended before the expected event.")
        line = line.rstrip(b"\r\n")
        if line.startswith(b"data:"):
            parts.append(line[5:].removeprefix(b" "))
        elif not line and parts:
            raw = b"\n".join(parts)
            parts.clear()
            if raw.strip():
                result = _result(_decode(raw), request_id, stream=True)
                if result is not None:
                    return result


def _abort(sock):
    # Close a slow read even if the peer is sending one byte per timeout.
    with suppress(OSError):
        sock.shutdown(socket.SHUT_RDWR)


class LocalEditor:
    """Fixed loopback destination. No URL, method, header or payload from a user."""
    def __init__(self, port):
        check(type(port) is int and 1024 <= port <= 65535, "Expected TCP port 1024 through 65535.")
        self.port = port
        self.expires = time.monotonic() + DEADLINE
        self.session = None
        self.revision = None
        self.request_id = 0
        self.tools = {}
        self.search = False
        self.job_key = "jobId"
        self.bound_session = None

    def __enter__(self):
        return self

    def __exit__(self, *_):
        self.bound_session = None
        if self.session and self.revision in REVISIONS:
            # Streamable HTTP session termination. Older servers may return 405.
            # Never retry a tool call or mask its outcome on a teardown error.
            conn = http.HTTPConnection(HOST, self.port, timeout=1)
            watchdog = None
            try:
                conn.connect()
                watchdog = threading.Timer(1, _abort, (conn.sock,))
                watchdog.daemon = True
                watchdog.start()
                conn.request("DELETE", PATH, headers={"Mcp-Session-Id": self.session,
                             "MCP-Protocol-Version": self.revision, "Connection": "close"})
                conn.getresponse().close()
            except (OSError, http.HTTPException, ValueError, OverflowError):
                pass
            finally:
                if watchdog is not None:
                    watchdog.cancel()
                conn.close()
                self.session = None

    def _remaining(self):
        seconds = self.expires - time.monotonic()
        check(seconds > 0, "Probe deadline expired.")
        return seconds

    def _exchange(self, method, params):
        check(method in METHODS, "Unsupported MCP method.")
        if method == "tools/call":
            _check_invocation(params)
        body = {"jsonrpc": "2.0", "method": method, "params": params}
        notification = method == "notifications/initialized"
        if not notification:
            self.request_id += 1
            body["id"] = self.request_id
        headers = {"Content-Type": "application/json", "Connection": "close",
                   "Accept": "application/json, text/event-stream", "Accept-Encoding": "identity"}
        if self.revision:
            headers["MCP-Protocol-Version"] = self.revision
        if self.session:
            headers["Mcp-Session-Id"] = self.session

        conn = http.HTTPConnection(HOST, self.port, timeout=self._remaining())
        watchdog = None
        try:
            conn.connect()
            watchdog = threading.Timer(self._remaining(), _abort, (conn.sock,))
            watchdog.daemon = True
            watchdog.start()
            conn.request("POST", PATH, json.dumps(body, allow_nan=False).encode(), headers)
            with conn.getresponse() as response:
                check(response.status in ((200, 202, 204) if notification else (200,)),
                      f"Unexpected HTTP status {response.status}. No redirects or retries.")
                sid = response.getheader("Mcp-Session-Id")
                if sid is not None:
                    check(len(response.headers.get_all("Mcp-Session-Id")) == 1
                          and bool(re.fullmatch(r"[!-~]{1,256}", sid)), "Invalid session header.")
                    if method == "initialize":
                        self.session = sid
                    else:
                        check(sid == self.session, "Session changed during discovery.")
                result = {} if notification else _read_response(response, self.request_id)
            self._remaining()
            return result
        except (OSError, http.HTTPException, ValueError, OverflowError):
            self._remaining()
            raise ProbeError("Local MCP unavailable or invalid HTTP. Check the editor and its port.") from None
        finally:
            if watchdog is not None:
                watchdog.cancel()
            conn.close()

    def _discover(self):
        hello = self._exchange("initialize", {"protocolVersion": REVISIONS[0],
                                              "clientInfo": CLIENT, "capabilities": {}})
        server = hello.get("serverInfo")
        check(isinstance(server, dict) and server.get("name") == "unreal-mcp", "Expected Epic Unreal MCP.")
        self.revision = hello.get("protocolVersion")
        check(self.revision in REVISIONS, "Unsupported negotiated MCP revision.")
        capabilities = hello.get("capabilities")
        check(isinstance(capabilities, dict) and isinstance(capabilities.get("tools"), dict),
              "No editor tools capability.")
        self._exchange("notifications/initialized", {})
        cursor, cursors = None, set()
        for _ in range(MAX_PAGES):
            listing = self._exchange("tools/list", {"cursor": cursor} if cursor else {})
            tools = listing.get("tools")
            check(isinstance(tools, list) and len(tools) + len(self.tools) <= MAX_TOOLS,
                  "Missing or excessive tool list.")
            for item in tools:
                check(isinstance(item, dict) and isinstance(item.get("inputSchema"), dict),
                      "Invalid tool definition.")
                name = item.get("name")
                check(isinstance(name, str) and 1 <= len(name) <= 256 and name not in self.tools,
                      "Invalid or duplicate tool name.")
                self.tools[name] = item["inputSchema"]
            cursor = listing.get("nextCursor")
            if cursor is None or cursor == "":
                break
            check(isinstance(cursor, str) and len(cursor) <= 2048 and cursor not in cursors,
                  "Invalid or repeated pagination cursor.")
            cursors.add(cursor)
        else:
            raise ProbeError("Tool listing exceeded the page limit.")

        # Tool Search advertises a dispatcher instead of the domain tools. The
        # dispatcher is never exposed to the phone. Discover only our JobId key.
        submit = TOOLSET + "." + SUBMIT
        self.search = {"list_toolsets", "call_tool"} <= self.tools.keys()
        if self.search:
            check("describe_toolset" in self.tools or "describe_tools" in self.tools,
                  "Unsupported Unreal Tool Search configuration.")
            schemas = None
            if "describe_tools" in self.tools:
                fields = self.tools["describe_tools"].get("properties", {})
                if isinstance(fields, dict):
                    for key in ("tool_names", "names"):
                        if key in fields:
                            schemas = self._call("describe_tools", {key: [submit]})
                            break
            elif "describe_toolset" in self.tools:
                fields = self.tools["describe_toolset"].get("properties", {})
                if isinstance(fields, dict) and "toolset_name" in fields:
                    schemas = self._call("describe_toolset", {"toolset_name": TOOLSET})
            check(schemas is not None, "Unable to confirm the Nexus Link submit tool.")
            self.job_key = _job_key(schemas)
        else:
            check(submit in self.tools and TOOLSET + "." + STATUS in self.tools,
                  "Nexus Link toolset unavailable.")
            self.job_key = _job_key(self.tools[submit])

    def _call(self, name, arguments):
        response = self._exchange("tools/call", {"name": name, "arguments": arguments})
        check(response.get("isError", False) is False, "Editor rejected the Nexus Link request.")
        value = response.get("structuredContent")
        if not value:
            content = response.get("content")
            check(isinstance(content, list) and len(content) == 1 and isinstance(content[0], dict)
                  and content[0].get("type") == "text", "Expected one editor result.")
            value = content[0].get("text")
        # FString may be nested as an escaped JSON string inside a return wrapper.
        for _ in range(5):
            if isinstance(value, str):
                value = _decode(value.encode("utf-8"))
            elif isinstance(value, dict) and len(value) == 1 and next(iter(value)) in (
                    "returnValue", "ReturnValue", "result"):
                value = next(iter(value.values()))
            else:
                break
        check(isinstance(value, (dict, list)), "Unsupported editor result.")
        return value

    def _invoke(self, function, args):
        if self.search:
            return self._call("call_tool", {"toolset_name": TOOLSET, "tool_name": function, "arguments": args})
        return self._call(TOOLSET + "." + function, args)

    def status(self):
        self._discover()
        info = self._invoke(STATUS, {})
        check(isinstance(info, dict) and info.get("online") is True, "Open a level outside Play mode.")
        check(isinstance(info.get("session"), str) and re.fullmatch("[0-9a-f]{32}", info["session"]),
              "Missing editor session.")
        result = {"online": True, "session": info["session"]}
        for key in ("project", "level", "engine", "selection"):
            label = info.get(key)
            check(isinstance(label, str) and (label or key == "selection")
                  and len(label) <= (32 if key == "engine" else 128)
                  and all(c.isprintable() and c not in "/\\" for c in label), "Invalid editor label.")
            result[key] = label
        check(re.fullmatch(r"5[.]9(?:[.][0-9]{1,3})?", result["engine"]), "Expected Unreal Editor 5.9.")
        self.bound_session = result["session"]
        return result

    def submit(self, uid, session):
        check(self.bound_session and session == self.bound_session, "Session changed.")
        self.bound_session = None  # never retry an uncertain mutation
        result = self._invoke(SUBMIT, {self.job_key: uid})
        check(isinstance(result, dict) and type(result.get("accepted")) is bool,
              "Missing admission receipt.")
        return result["accepted"]


def _job_key(schemas):
    """Read only the known reflected string argument. Never follow schema URLs."""
    candidates = set()
    pending = [schemas]
    while pending:
        item = pending.pop()
        if isinstance(item, dict):
            # Some Tool Search versions describe the whole toolset. Do not
            # mistake another tool's inputs or a result schema for SubmitStudioJob.
            if "inputSchema" in item:
                if item.get("name", SUBMIT) in (SUBMIT, TOOLSET + "." + SUBMIT):
                    pending.append(item["inputSchema"])
                continue
            fields = item.get("properties")
            if isinstance(fields, dict):
                for name in {"JobId", "jobId"} & fields.keys():
                    field = fields[name]
                    required = item.get("required", [])
                    check(isinstance(field, dict) and field.get("type", "string") == "string"
                          and isinstance(required, list) and all(key == name for key in required),
                          "Incompatible Studio submission schema.")
                    candidates.add(name)
                continue
            pending.extend(value for key, value in item.items() if key != "outputSchema")
        elif isinstance(item, list):
            pending.extend(item)
    # A toolset may still be loading or may have been filtered to read-only.
    # Never offer a transfer on the assumption that SubmitStudioJob is present.
    check(len(candidates) == 1, "Missing or ambiguous JobId argument.")
    return next(iter(candidates))


def _check_invocation(params):
    """Validate the exact wire payload, including the inner Epic dispatcher call."""
    check(set(params) == {"name", "arguments"} and isinstance(params["arguments"], dict),
          "Invalid tool call.")
    name, args = params["name"], params["arguments"]
    if name == "describe_tools":
        check(args in ({"tool_names": [TOOLSET + "." + SUBMIT]}, {"names": [TOOLSET + "." + SUBMIT]}),
              "Unsupported description request.")
        return
    if name == "describe_toolset":
        check(args == {"toolset_name": TOOLSET}, "Unsupported toolset.")
        return
    if name == "call_tool":
        check(set(args) == {"toolset_name", "tool_name", "arguments"} and args["toolset_name"] == TOOLSET
              and args["tool_name"] in (STATUS, SUBMIT)
              and isinstance(args["arguments"], dict), "Unsupported toolset.")
        name, args = TOOLSET + "." + args["tool_name"], args["arguments"]
    if name == TOOLSET + "." + STATUS and not args:
        return
    check(name == TOOLSET + "." + SUBMIT and set(args) in ({"jobId"}, {"JobId"})
          and isinstance(next(iter(args.values())), str) and re.fullmatch(UUID4, next(iter(args.values()))),
          "Only a Nexus Link request ID is accepted.")
