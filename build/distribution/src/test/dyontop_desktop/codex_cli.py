#!/usr/bin/env python3
"""Stand-in for Codex exec that drives Studio's actual bundled MCP process without a model account."""

import json
import os
from pathlib import Path
import subprocess
import sys
import tomllib


def rpc(identifier, method, **parameters):
    return {"jsonrpc": "2.0", "id": identifier, "method": method, "params": parameters}


def bot(args):
    assert {"--ignore-user-config", "--ephemeral", "--output-schema", "--output-last-message",
            "model_provider=\"openai\"", "features.shell_tool=false"} <= set(args)
    assert not any(value.startswith(("features.unified_exec", "features.image_generation", "features.plugins")) for value in args)
    assert not {"--remote", "--trust", "app-server"} & set(args)
    assert args[-1] == "-" and "Panel rehearsal" in sys.stdin.read()
    assert not {"OPENAI_BASE_URL", "HTTPS_PROXY", "ALL_PROXY", "DYONTOP_JDBC_PASSWORD", "DYONTOP_ACTION_TOKEN",
                "DYONTOP_STUDIO_ACTION_TOKEN"} & set(os.environ)
    assert Path(".agents/skills/dyontop-bot/SKILL.md").is_file() and not Path(".codex/config.toml").exists()
    binding, = [arg for arg in args if arg.startswith("mcp_servers={dyontop=")]
    server = tomllib.loads(binding)["mcp_servers"]["dyontop"]
    messages = [
        rpc(1, "initialize", protocolVersion="2025-11-25"),
        rpc(2, "tools/list"),
        rpc(3, "tools/call", name="workspace_objects", arguments={"limit": 5}),
        rpc(4, "tools/call", name="workspace_preflight", arguments={
            "ontology": "bookings", "action": "confirmBooking", "parameters": {"booking": 75, "duration": 45}}),
        rpc(5, "tools/call", name="workspace_apply", arguments={}),
        rpc(6, "tools/call", name="workspace_graph", arguments={"workspace": "other-project.zip"}),
        rpc(7, "tools/call", name="workspace_import", arguments={}),
    ]
    process = subprocess.run([server["command"], *server["args"]],
                             input="".join(json.dumps(item) + "\n" for item in messages),
                             text=True, capture_output=True, check=True, timeout=45)
    replies = {value["id"]: value for value in map(json.loads, process.stdout.splitlines())}
    assert replies[1]["result"]["protocolVersion"] == "2025-11-25"
    names = {tool["name"] for tool in replies[2]["result"]["tools"]}
    assert {"workspace_objects", "workspace_graph", "workspace_preflight"} <= names
    assert not {"workspace_apply", "workspace_import", "workspace_agent_confirm", "workspace_edit_model"} & names
    assert not replies[3]["result"]["isError"] and "Panel rehearsal" in replies[3]["result"]["content"][0]["text"]
    assert not replies[4]["result"]["isError"] and "actionRevision" in replies[4]["result"]["content"][0]["text"]
    assert all(replies[i]["error"]["code"] == -32602 for i in (5, 6, 7))
    answer = {"state": "NEEDS_YOU", "next": "REVIEW", "summary": "Panel rehearsal passed its current booking rules."}
    Path(args[args.index("--output-last-message") + 1]).write_text(json.dumps(answer))
    print("Codex progress is separate from the final answer file.")


if __name__ == "__main__":
    options = sys.argv[1:]
    if options == ["--version"]:
        print("codex-cli 0.170.0")
    elif options == ["exec", "--help"]:
        print("  -s, --sandbox <MODE>\n      --skip-git-repo-check\n      --ignore-user-config\n      --ephemeral\n      --output-schema <FILE>")
        if Path(sys.argv[0]).name != "codex-old":
            print("  -o, --output-last-message <FILE>")
    elif options[-2:] == ["login", "status"]:
        print("Logged in using ChatGPT", file=sys.stderr)
    else:
        assert Path(sys.argv[0]).name != "codex-old", "An incompatible CLI must not receive the Bot request"
        bot(options)
