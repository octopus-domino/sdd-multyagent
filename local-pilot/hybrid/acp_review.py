"""Run a trusted local ACP reviewer on an exported task. No workspace tools granted."""
import argparse
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import threading
from bridge import require, ticket


def review(command, task, timeout=120, *, session_dir=None, container_client=False):
    require(command and Path(command[0]).is_absolute(), "use absolute executable path")
    require(0 < timeout <= 600, "invalid deadline")
    clean = {k: os.environ[k] for k in ("PATH", "SystemRoot", "LANG") if k in os.environ}
    with tempfile.TemporaryDirectory() as root:
        clean.update(HOME=root, USERPROFILE=root, TMPDIR=root, TEMP=root, TMP=root)
        if container_client:
            # The host Podman client must see the same rootless store as the preflight.
            # None of these variables are forwarded to the reviewer by the run command.
            for key in ("HOME","XDG_RUNTIME_DIR","XDG_CONFIG_HOME","XDG_DATA_HOME"):
                if key in os.environ:
                    clean[key]=os.environ[key]
        with subprocess.Popen(command, cwd=root, env=clean, stdin=subprocess.PIPE,
                              stdout=subprocess.PIPE, stderr=subprocess.DEVNULL) as child:
            timer = threading.Timer(timeout, child.kill)
            text = []
            remaining = 1 << 20

            def write(data):
                child.stdin.write((json.dumps(dict(data, jsonrpc="2.0")) + "\n").encode())
                child.stdin.flush()

            def request(number, method, params):
                nonlocal remaining
                write(dict(id=number, method=method, params=params))
                while True:
                    line = child.stdout.readline(remaining + 1)
                    remaining -= len(line)
                    require(line and remaining >= 0, "ACP stopped, timed out or exceeded budget")
                    reply = json.loads(line)
                    require(reply.get("jsonrpc") == "2.0", "bad RPC")
                    if "method" not in reply:
                        require(reply.get("id") == number and "result" in reply, "ACP refused request")
                        return reply["result"]
                    if "id" in reply:
                        if reply["method"] == "session/request_permission":
                            write(dict(id=reply["id"], result={"outcome":{"outcome":"cancelled"}}))
                        else:
                            write(dict(id=reply["id"], error={"code":-32601,"message":"disabled"}))
                    elif reply["method"] == "session/update" and number == 3:
                        value = reply["params"]
                        require(value["sessionId"] == params["sessionId"], "foreign session")
                        event = value["update"]
                        if event["sessionUpdate"] == "agent_message_chunk" and event["content"]["type"] == "text":
                            text.append(event["content"]["text"])
            timer.start()
            try:
                init = request(1, "initialize", {"protocolVersion":1, "clientCapabilities":{}})
                require(init["protocolVersion"] == 1, "unsupported ACP")
                session = request(2, "session/new", {"cwd":session_dir or root, "mcpServers":[]})["sessionId"]
                prompt = "Review this document for unresolved engineering decisions. Return comments only.\n"
                result = request(3, "session/prompt", {"sessionId":session,
                                 "prompt":[{"type":"text", "text":prompt + task["artifact"]}]})
                require(result["stopReason"] == "end_turn" and text, "incomplete review")
                return dict(challenge=task["challenge"], comments="".join(text))
            finally:
                timer.cancel()
                if child.poll() is None:
                    child.kill()


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("ticket")
    parser.add_argument("command", nargs=argparse.REMAINDER)
    args = parser.parse_args()
    print(json.dumps(review(args.command, ticket(args.ticket))))
