"""Loopback Chat Completions backend. No ambient proxies, redirects, file tools or retries."""
import argparse
import copy
import hashlib
import http.client
import json
import os
from pathlib import Path
import re
import time
import adapter as pilot
from protocol import Rejected, canonical, decode, PRIVATE_KEY

TOOLS = {"find_objects", "read_object", "related_objects", "stage_objects"}
MAX_BODY = 2 * 1024 * 1024


def digest(data):
    return hashlib.sha256(data).hexdigest()


def config():
    model = os.environ.get("SDD_DIRECT_MODEL", "")
    port = os.environ.get("SDD_DIRECT_PORT", "11434")
    weights = os.environ.get("SDD_DIRECT_SHA256", "")
    if (not re.fullmatch(r"[a-zA-Z0-9._:/-]{1,160}", model) or not re.fullmatch("[0-9]{4,5}", port)
            or not 1024 <= int(port) <= 65535 or not re.fullmatch("[a-f0-9]{64}", weights)):
        raise Rejected(400, "direct-config")
    return model, int(port), weights


def profile():
    return "direct-" + digest(canonical([*config(), digest(Path(__file__).read_bytes())]))


def post(port, path, payload, token, until):
    body = canonical(payload)
    if len(body) > MAX_BODY:
        raise Rejected(413, "direct-input-limit")
    remaining = until - time.monotonic()
    if remaining <= 0:
        raise Rejected(504, "direct-timeout")
    connection = http.client.HTTPConnection("127.0.0.1", port, timeout=remaining)
    headers = {"Content-Type": "application/json", "Accept": "application/json"}
    if token:
        if not re.fullmatch(r"[!-~]{1,1024}", token):
            raise Rejected(400, "direct-credential")
        headers["Authorization"] = "Bearer " + token
    try:
        connection.request("POST", path, body=body, headers=headers)
        response = connection.getresponse()
        if response.status != 200:
            raise Rejected(502, "direct-http-" + str(response.status))
        raw = response.read(MAX_BODY + 1)
        if len(raw) > MAX_BODY or time.monotonic() > until:
            raise Rejected(502, "direct-response-limit")
        return decode(raw)
    except TimeoutError:
        raise Rejected(504, "direct-timeout") from None
    except (OSError, http.client.HTTPException):
        raise Rejected(502, "direct-connection") from None
    finally:
        connection.close()


def ready():
    model, port, _ = config()
    conn = http.client.HTTPConnection("127.0.0.1", port, timeout=5)
    try:
        token = os.environ.get("SDD_DIRECT_TOKEN")
        conn.request("GET", "/v1/models", headers={"Authorization": "Bearer " + token} if token else {})
        response = conn.getresponse()
        if response.status != 200:
            return False
        data = decode(response.read(MAX_BODY)).get("data")
        return isinstance(data, list) and any(isinstance(x, dict) and x.get("id") == model for x in data)
    except (OSError, http.client.HTTPException, Rejected, ValueError):
        return False
    finally:
        conn.close()


def run(value, stats, send=post):
    model, port, _ = config()
    pilot.prompt(value)
    hard, idle = pilot.time_limits(value, pilot.TIMEOUT)
    end = time.monotonic() + hard
    env = {}
    memory = pilot.memory_session(value, env)
    artifact = pilot.artifact_session(value)
    session = pilot.AuthorSession(value, artifact, profile(), stats, local=True)
    session.exchange(memory, env, "recall")
    request = {"model": model, "messages": copy.deepcopy(value["messages"]),
               "max_tokens": value.get("max_tokens", 1024), "stream": False}
    if session.memory:
        request["messages"][1:1] = [
            {"role": "user", "content": "Предыдущая порция для справки"},
            {"role": "assistant", "content": session.memory}]
    stats.update(promptBytes=len(canonical(request)), memory=bool(memory), tools={}, turns=0)
    seq = 0

    def rpc(method, params):
        nonlocal seq
        seq += 1
        response = send(memory, "/mcp", {"jsonrpc": "2.0", "id": seq, "method": method, "params": params},
                        env["SDD_MEMORY_SESSION"], end)
        if response.get("id") != seq or not isinstance(response.get("result"), dict):
            raise Rejected(502, "direct-memory")
        return response["result"]

    names = set()
    limit = 0
    if memory:
        rpc("initialize", {"protocolVersion": "2025-11-25", "clientInfo": {"name": "local", "version": "1"}, "capabilities": {}})
        definitions = rpc("tools/list", {})
        limit = definitions.get("_meta", {}).get("maxCalls", 8)
        if type(limit) is not int or not 1 <= limit <= 32:
            raise Rejected(502, "direct-memory-limit")
        tools = []
        if not isinstance(definitions.get("tools"), list):
            raise Rejected(502, "direct-tools")
        for tool in definitions["tools"]:
            name = tool["name"]
            if name not in TOOLS or name in names:
                raise Rejected(502, "direct-tool")
            names.add(name)
            tools.append({"type": "function", "function": {"name": name, "description": tool["description"],
                                                        "parameters": tool["inputSchema"]}})
        request["tools"] = tools
    usage = {"input_tokens": 0, "output_tokens": 0, "cached_input_tokens": 0}
    seen = set()
    while True:
        stats["turns"] += 1
        if stats["turns"] > limit + 1:
            raise Rejected(502, "direct-turn-limit")
        if len(seen) == limit:
            request.pop("tools", None)
        response = send(port, "/v1/chat/completions", request, os.environ.get("SDD_DIRECT_TOKEN"),
                        min(end, time.monotonic() + idle))
        if response.get("model") != model or not isinstance(response.get("choices"), list) or len(response["choices"]) != 1:
            raise Rejected(502, "direct-model-mismatch")
        choice = response["choices"][0]
        u = response.get("usage")
        if not isinstance(u, dict) or not isinstance(choice, dict):
            raise Rejected(502, "direct-invalid-usage")
        details = u.get("prompt_tokens_details") or {}
        cached = details.get("cached_tokens") if isinstance(details, dict) else None
        for key, n in [("input_tokens", u.get("prompt_tokens")), ("output_tokens", u.get("completion_tokens")),
                       ("cached_input_tokens", cached)]:
            if key == "cached_input_tokens" and n is None:
                usage.pop(key, None)
                continue
            if type(n) is not int or n < 0 or n > 10000000 or key == "cached_input_tokens" and n > u["prompt_tokens"]:
                raise Rejected(502, "direct-invalid-usage")
            if key in usage:
                usage[key] += n
        stats["usage"] = usage.copy()
        message = choice.get("message")
        if not isinstance(message, dict) or message.get("role") != "assistant" or message.get("refusal"):
            raise Rejected(502, "direct-message")
        calls = message.get("tool_calls")
        if not calls:
            answer = message.get("content")
            if choice.get("finish_reason") != "stop" or not isinstance(answer, str) or not answer.strip() or PRIVATE_KEY.search(answer):
                raise Rejected(502, "direct-incomplete")
            if len(answer.encode("utf-16-le")) // 2 > (pilot.MAX_ARTIFACT_REPLY if artifact else pilot.MAX_TEXT):
                raise Rejected(502, "codex-answer-too-long")
            session.complete(usage, answer.strip())
            return answer.strip(), usage
        if not memory or choice.get("finish_reason") != "tool_calls" or not isinstance(calls, list) or len(seen)+len(calls)>limit:
            raise Rejected(502, "direct-tool-limit")
        pending = []
        for call in calls:
            fn = call.get("function") if isinstance(call, dict) else None
            if not isinstance(fn, dict) or call.get("type") != "function" or not isinstance(fn.get("name"), str) or fn.get("name") not in names:
                raise Rejected(502, "direct-tool")
            key = call.get("id")
            args = fn.get("arguments")
            if not isinstance(key, str) or not re.fullmatch("[a-zA-Z0-9_-]{1,128}", key) or key in seen or not isinstance(args, str):
                raise Rejected(502, "direct-tool-id")
            seen.add(key)
            pending.append((key, fn["name"], decode(args.encode("utf-8"))))
        request["messages"].append({"role": "assistant", "content": None, "tool_calls": calls})
        for key, name, args in pending:
            result = rpc("tools/call", {"name": name, "arguments": args})
            stats["tools"][name] = stats["tools"].get(name, 0) + 1
            request["messages"].append({"role": "tool", "tool_call_id": key,
                                        "content": canonical(result).decode("utf-8")})


def benchmark(cases, engines):
    """Same input and exact expected JSON. No model answer or request text in the report."""
    report = []
    for case in cases:
        packet = case["request"]
        pilot.prompt(packet)
        if any(m["content"].startswith(("SDD-MCP/", "SDD-TIME/", "SDD-ARTIFACT/")) for m in packet["messages"]):
            raise Rejected(400, "benchmark-control-marker")
        stage = case["stage"]
        if not re.fullmatch("[a-z-]{1,48}", stage) or not isinstance(case["expected"], dict):
            raise Rejected(400, "benchmark-case")
        for backend, invoke in engines.items():
            row = {"stage": stage, "backend": backend, "inputSha256": digest(canonical(packet)), "valid": False}
            start = time.monotonic()
            try:
                answer, usage = invoke(copy.deepcopy(packet))
                row["usage"] = usage
                row["valid"] = canonical(decode(answer.encode())) == canonical(case["expected"])
            except Rejected as error:
                row["error"] = error.code
            row["ms"] = round((time.monotonic() - start) * 1000)
            report.append(row)
    return report


STAGES = ("requirements", "implementation-plan", "architecture", "architecture-model", "api", "test-plan",
          "contract-tests", "code", "automated-tests", "quality-review", "developer-review", "architecture-review",
          "pr-review", "deployment", "runbook", "release-review")


def fixtures():
    # Fixed public fixtures. The expected object is never included in the input.
    tasks = [
        ("List missing requirements for the given acceptance criteria.", {"required": ["ADD","DIV","SUB"],"criteria":[{"covers":["ADD","SUB"]}]}, {"missing":["DIV"]}),
        ("List tasks that can start now.", {"done":["A"],"depends":{"B":["A"],"C":["B"],"D":["A"]}}, {"ready":["B","D"]}),
        ("Select the component that satisfies both constraints.", {"must":["offline","sql"],"A":["sql"],"B":["sql","offline"]}, {"component":"B"}),
        ("List dangling target IDs.", {"nodes":["UI","API"],"edges":[["UI","API"],["API","DB"]]}, {"missing":["DB"]}),
        ("Return the status for a JSON number when only string operands are allowed.", {"mapping":{"badType":400,"badValue":422},"first":1}, {"status":400}),
        ("Add the first integer outside each end of the inclusive range.", {"range":[-10,10]}, {"values":[-11,11]}),
        ("Identify missing response tests, in numeric order.", {"responses":[200,400,422,500],"tested":[422,200]}, {"missing":[400,500]}),
        ("Return quotient with decimal half-up rounding to two places as a string.", {"a":"1","b":"8"}, {"result":"0.13"}),
        ("List uncovered production methods.", {"methods":["add","subtract","divide"],"tested":["add","divide"]}, {"missing":["subtract"]}),
        ("Check if all required results are PASS.", {"unit":"PASS","browser":"SKIP","contract":"PASS"}, {"pass":False}),
        ("List zero divisors in the order received, by case ID.", {"cases":{"A":"0","B":"0.01","C":"-0.00"}}, {"ids":["A","C"]}),
        ("Report the forbidden direct edge.", {"edges":["web>api","api>db","web>db"],"allowed":["web>api","api>db"]}, {"forbidden":["web>db"]}),
        ("Check whether test evidence applies to this PR head.", {"tested":"abc123","head":"abc124"}, {"matches":False}),
        ("Return service start order respecting prerequisites.", {"api":["db"],"web":["api"],"db":[]}, {"order":["db","api","web"]}),
        ("Select the action for this failure threshold.", {"failures":3,"rollbackAt":3}, {"action":"rollback"}),
        ("List required gates preventing release.", {"required":["pr","qa","ops"],"passed":["qa","ops"]}, {"blocked":["pr"]}),
    ]
    for stage, (task, state, expected) in zip(STAGES, tasks, strict=True):
        shape = {k: "array" if isinstance(v, list) else type(v).__name__ for k, v in expected.items()}
        yield {"stage": stage, "expected": expected,
               "request": {"model": pilot.PROFILE, "max_tokens": 512, "stream": False, "messages": [
                   {"role": "system", "content": "Return one JSON object only. " + task + " Fields: " + canonical(shape).decode()},
                   {"role": "user", "content": canonical(state).decode()}]}}


def summarize(report):
    result = {}
    paired = {}
    for sample in report:
        name = sample["backend"]
        row = result.setdefault(name, {"calls": 0, "valid": 0, "ms": 0, "tokens": 0, "measured": 0})
        row["calls"] += 1
        row["ms"] += sample["ms"]
        row["valid"] += int(sample["valid"])
        usage = sample.get("usage", {})
        if all(type(usage.get(k)) is int for k in ("input_tokens", "output_tokens")):
            row["measured"] += 1
            total = usage["input_tokens"] + usage["output_tokens"]
            row["tokens"] += total
            if sample["valid"]:
                paired.setdefault((sample["inputSha256"],sample["stage"]), {})[name] = total
    common = [group for group in paired.values() if len(group) == len(result) and len(group) > 1]
    for name, row in result.items():
        row["pairedValid"] = len(common)
        row["pairedTokens"] = sum(group[name] for group in common) if common else None
    return result


def verify_binding(manifest, root):
    """Match the Windows gateway's byte-exact pin before any service is stopped."""
    data = decode(Path(manifest).read_bytes().removeprefix(b"\xef\xbb\xbf"))
    pins = data.get("modelPins", {})
    allowed = decode((root / "platform/orchestrator/src/main/resources/practice/snapshot-transport.json").read_bytes())
    model = os.environ.get("SDD_CODEX_MODEL", "")
    values = []
    for path in ["local-pilot/codex-adapter/adapter.py", "local-pilot/codex-adapter/gateway.yml", "platform/execution/protocol.py"]:
        values.append(digest((root / path).read_bytes()).upper())
    index = allowed["adapter"].index(values[0])
    suffix = [*values[1:], "codex-cli-0.170.0-pilot1", model]
    accepted = {digest("|".join([allowed[name][index], *suffix]).encode())
                for name in ("adapter", "beforeRecallAdapter", "beforeSessionAdapter", "beforeBoundedAdapter", "beforeDiagnosticsAdapter",
                             "beforeArtifactAdapter", "beforeRecoveryAdapter", "timingAdapter", "previousAdapter")}
    roles = {"analyst", "architect", "lead", "developer", "qa", "sdet", "devops", "operations"}
    if (set(pins) != roles or len({p.get("sha256") for p in pins.values()}) != 1
            or any(p.get("revision") != suffix[2] or p.get("profile") != "reasoning"
                   or p.get("sha256") not in accepted for p in pins.values())):
        raise Rejected(400, "incompatible-active-profile")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("command", choices=["profile", "check", "compare", "binding"])
    parser.add_argument("--manifest", type=Path)
    parser.add_argument("--cases", type=Path)
    parser.add_argument("--stage", choices=STAGES)
    parser.add_argument("--include-cloud-synthetic", action="store_true")
    args = parser.parse_args()
    if args.command == "binding":
        if not args.manifest:
            raise SystemExit("Missing manifest")
        try:
            verify_binding(args.manifest, Path(__file__).resolve().parents[2])
        except (ValueError, KeyError, OSError, Rejected, TypeError):
            raise SystemExit("Manifest and adapter do not share an admitted profile. No services stopped.") from None
        return
    if args.command == "profile":
        print(profile())
        return
    if not ready():
        raise SystemExit("Local model not ready")
    if args.command == "check":
        if profile() != os.environ.get("SDD_CODEX_MODEL"):
            raise SystemExit("Local backend pin mismatch")
        return
    cases = list(fixtures()) if args.cases is None else decode(args.cases.read_bytes())["cases"]
    if args.stage:
        cases = [c for c in cases if c["stage"] == args.stage]
    if not cases or len(cases) > 128:
        raise SystemExit("Expected 1..128 cases")
    engines = {profile(): lambda packet: run(packet, {})}
    if args.include_cloud_synthetic:
        if args.cases or os.environ.get("SDD_CODEX_PILOT_CONFIRM") != "PUBLIC_SYNTHETIC_ONLY":
            raise SystemExit("CLI comparison only admits the bundled public synthetic suite with explicit consent")
        cli = pilot.cli_command()
        if not pilot.readiness(cli)["available"]:
            raise SystemExit("CLI unavailable")
        engines["codex-cli"] = lambda packet: pilot.run(cli, packet)
    report = benchmark(cases, engines)
    print(json.dumps({"schema": 1, "paired": len(engines) == 2, "summary": summarize(report), "samples": report}, ensure_ascii=False))
    if not all(row["valid"] for row in report):
        raise SystemExit(1)


if __name__ == "__main__":
    main()
