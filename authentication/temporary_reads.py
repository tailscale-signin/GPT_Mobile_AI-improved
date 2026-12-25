"""Fixed, read-only GitHub operations. Never pass through upstream JSON or URLs."""
from __future__ import annotations

import base64
import json
import re
from urllib.parse import quote, urlencode

from .credential_guard import require_public_path, require_safe_text
from .github_broker import AuthorizationError
from .installation_tokens import InstallationTokens

_PAGE = 20
_BASE = {"owner", "repo", "action", "visibility", "userToken", "accountId"}
_OPERATIONS = {
    "get_repository": ("metadata", "", set()),
    "list_commits": ("contents", "/commits", {"page", "ref"}),
    "list_issues": ("issues", "/issues", {"page"}),
    "list_pull_requests": ("pull_requests", "/pulls", {"page"}),
    "get_issue": ("issues", "/issues", {"number"}),
    "get_pull_request": ("pull_requests", "/pulls", {"number"}),
    "get_file_contents": ("contents", "/contents", {"ref", "path", "start_line", "end_line", "page"}),
}


def _require(ok):
    if not ok:
        raise AuthorizationError("The selected GitHub read could not be verified.")


def _number(value, maximum):
    _require(re.fullmatch(r"[1-9][0-9]{0,9}", value) and int(value) <= maximum)
    return int(value)


def _safe_path(value):
    _require(len(value) <= 1024 and value.isprintable() and not set(value).intersection("\\:%?#")
             and all(part.strip() and part not in (".", "..") for part in value.split("/")))


def _target(values):
    action = values.get("action")
    _require(action in _OPERATIONS)
    scope, suffix, optional = _OPERATIONS[action]
    _require(_BASE <= values.keys() <= _BASE | optional)
    _require(values["visibility"] in ("public", "private"))
    _require(re.fullmatch(r"[a-zA-Z0-9-]{1,39}", values["owner"])
             and re.fullmatch(r"[a-zA-Z0-9_.-]{1,100}", values["repo"]) and values["repo"] not in (".", ".."))
    for key in ("owner", "repo", "ref", "path"):
        if key in values:
            require_safe_text(values[key], (values["userToken"],))
    page = _number(values.get("page", "1"), 1000)
    params = {}
    if action.startswith("list_"):
        params = {"per_page": _PAGE, "page": page}
        if action != "list_commits":
            params["state"] = "all"
    if "number" in optional:
        suffix += "/" + str(_number(values.get("number", ""), 2147483647))
    if "ref" in values:
        _safe_path(values["ref"])
        params["sha" if action == "list_commits" else "ref"] = values["ref"]
    if action == "get_file_contents":
        _require("path" in values)
        if values["path"]:
            _safe_path(values["path"])
            require_public_path(values["path"])
            suffix += "/" + quote(values["path"], safe="/")
        start = _number(values.get("start_line", "1"), 1000000)
        end = _number(values.get("end_line", str(min(start + 199, 1000000))), 1000000)
        _require(start <= end < start + 200)
    return scope, suffix + ("?" + urlencode(params) if params else "")


def _repository(tokens, user, root, expected, visibility):
    status, item = tokens.request("GET", root, user)
    _require(status == 200 and isinstance(item, dict) and type(item.get("id")) is int and item["id"] > 0
             and str(item.get("full_name", "")).lower() == expected.lower()
             and item.get("visibility") == visibility and item.get("private") is (visibility == "private"))
    if visibility == "private":
        _require(isinstance(item.get("permissions"), dict) and item["permissions"].get("pull") is True)
    return item["id"]


def _fields(item, names, protected, limit=512):
    _require(isinstance(item, dict))
    return {name: require_safe_text(item[name], protected)[:limit] if isinstance(item[name], str) else item[name] for name in names
            if type(item.get(name)) in (int, bool, str)}


def _record(item, action, protected, detail=False):
    if action == "list_commits":
        return {**_fields(item, ("sha",), protected), **_fields(item.get("commit"), ("message",), protected, 1024)}
    record = _fields(item, ("number", "title", "state", "updated_at", "created_at", "draft", "merged"), protected)
    if detail and isinstance(item.get("body"), str):
        record.update(body=require_safe_text(item["body"], protected)[:12000], truncated=len(item["body"]) > 12000)
    if "pull" in action:
        for kind in ("head", "base"):
            record[kind] = _fields(item.get(kind), ("sha", "ref"), protected)
    return record


def _contents(item, values, page, protected):
    if isinstance(item, list):
        _require("start_line" not in values and "end_line" not in values)
        entries = [_fields(entry, ("path", "type", "sha", "size"), protected, 1024)
                   for entry in item[(page - 1) * _PAGE:page * _PAGE]]
        return {"entries": entries, "page": page, "has_more": len(item) > page * _PAGE,
                "possibly_truncated": len(item) >= 1000}
    _require(page == 1 and isinstance(item, dict) and item.get("type") == "file"
             and item.get("encoding") == "base64" and isinstance(item.get("content"), str)
             and item.get("path") == values["path"] and "submodule_git_url" not in item)
    raw = base64.b64decode("".join(item["content"].split()), validate=True)
    _require(b"\x00" not in raw and len(raw) <= 1024 * 1024 and item.get("size") == len(raw))
    start = int(values.get("start_line", 1))
    end = int(values.get("end_line", start + 199))
    lines = require_safe_text(raw.decode("utf-8"), protected).splitlines()
    _require(start <= max(1, len(lines)))
    text = "\n".join(lines[start - 1:end])
    _require(len(text.encode()) <= 60 * 1024)
    return {**_fields(item, ("path", "sha", "size"), protected, 1024), "text": text, "start_line": start,
            "end_line": min(end, len(lines)), "total_lines": len(lines), "has_more": end < len(lines)}


def _project(item, values, repo_id, protected):
    action = values["action"]
    page = int(values.get("page", 1))
    if action == "get_repository":
        _require(isinstance(item, dict) and type(item.get("id")) is int and item["id"] == repo_id
                 and str(item.get("full_name", "")).lower() == (values["owner"] + "/" + values["repo"]).lower()
                 and item.get("visibility") == values["visibility"]
                 and item.get("private") is (values["visibility"] == "private"))
        return _fields(item, ("id", "full_name", "default_branch", "description", "visibility", "archived",
                              "open_issues_count", "stargazers_count", "pushed_at"), protected)
    if action == "get_file_contents":
        return _contents(item, values, page, protected)
    if action.startswith("list_"):
        _require(isinstance(item, list) and len(item) <= _PAGE and all(isinstance(row, dict) for row in item))
        rows = [_record(row, action, protected) for row in item if action != "list_issues" or "pull_request" not in row]
        return {action.removeprefix("list_"): rows, "page": page, "may_have_more": len(item) == _PAGE}
    _require(isinstance(item, dict) and type(item.get("number")) is int and item["number"] == int(values["number"])
             and not (action == "get_issue" and "pull_request" in item))
    return _record(item, action, protected, detail=True)


def temporary_read(tokens: InstallationTokens, values: dict) -> dict:
    """Recheck the user's access and visibility after cleanup, before releasing any result."""
    try:
        scope, suffix = _target(values)
        full_name = values["owner"] + "/" + values["repo"]
        root = "/repos/" + full_name
        user = values["userToken"]
        visibility = values["visibility"]
        tokens.verify_user(user, values["accountId"])
        repo_id = _repository(tokens, user, root, full_name, visibility)
        with tokens.scoped(values["owner"], values["repo"], repo_id, {scope: "read"}) as temporary:
            status, payload = tokens.request("GET", root + suffix, temporary)
            _require(status == 200)
        result = _project(payload, values, repo_id, (user, temporary))
        result.update(repository=full_name, action=values["action"])
        encoded = json.dumps(result, ensure_ascii=False)
        _require(len(encoded.encode()) <= 120 * 1024 and user not in encoded and temporary not in encoded)
        _require(repo_id == _repository(tokens, user, root, full_name, visibility))
        return {"revoked": True, "visibility": visibility, "result": result}
    except AuthorizationError:
        raise
    except Exception:
        raise AuthorizationError("No verified GitHub result is available.") from None
