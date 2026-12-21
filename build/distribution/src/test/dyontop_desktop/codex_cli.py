#!/usr/bin/env python3
"""Stand-in for Codex exec that drives Studio's actual bundled MCP process without a model account."""

import json
import os
from pathlib import Path
import struct
import subprocess
import sys
import tomllib


def rpc(identifier, method, **parameters):
    return {"jsonrpc": "2.0", "id": identifier, "method": method, "params": parameters}


def bot(args):
    assert {"--ignore-user-config", "--ephemeral", "--output-schema", "--json",
            "model_provider=\"openai\"", "features.shell_tool=false"} <= set(args)
    assert not any(value.startswith(("features.unified_exec", "features.image_generation", "features.plugins")) for value in args)
    assert not {"--remote", "--trust", "app-server"} & set(args)
    prompt = sys.stdin.read()
    assert args[-1] == "-" and "Panel rehearsal" in prompt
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
    visual = "[[Room policy]]" in prompt
    if visual:
        attachment = Path(args[args.index("--image") + 1])
        image = attachment.read_bytes()
        assert attachment.parent == Path.cwd().parent
        assert image[:8] == b"\x89PNG\r\n\x1a\n"
        assert 200 <= struct.unpack_from(">I", image, 16)[0] <= 1400
        messages += [
            rpc(8, "tools/call", name="wiki_read", arguments={"title": "Room policy"}),
            rpc(9, "tools/call", name="studio_commands"),
            rpc(10, "tools/call", name="wiki_save", arguments={}),
        ]

    def exchange(requests):
        process = subprocess.run([server["command"], *server["args"]],
                                 input="".join(json.dumps(item) + "\n" for item in requests),
                                 text=True, capture_output=True, check=True, timeout=45)
        return {value["id"]: value for value in map(json.loads, process.stdout.splitlines())}

    def response(replies, identifier):
        return json.loads(replies[identifier]["result"]["content"][0]["text"])

    replies = exchange(messages)
    assert replies[1]["result"]["protocolVersion"] == "2025-11-25"
    names = {tool["name"] for tool in replies[2]["result"]["tools"]}
    assert {"workspace_objects", "workspace_graph", "workspace_preflight"} <= names
    assert not {"workspace_apply", "workspace_import", "workspace_agent_confirm", "workspace_edit_model"} & names
    assert not replies[3]["result"]["isError"] and "Panel rehearsal" in replies[3]["result"]["content"][0]["text"]
    assert not replies[4]["result"]["isError"] and "actionRevision" in replies[4]["result"]["content"][0]["text"]
    assert all(replies[i]["error"]["code"] == -32602 for i in (5, 6, 7))
    answer = {"state": "NEEDS_YOU", "next": "REVIEW", "summary": "Panel rehearsal passed its current booking rules."}
    if visual:
        assert {"studio_commands", "studio_invoke", "wiki_list", "wiki_read"} <= names
        assert "wiki_save" not in names and replies[10]["error"]["code"] == -32602
        note = response(replies, 8)
        assert note["markdown"] == "Room services open at eight." and note["backlinks"] == ["Booking policy"]
        catalog = response(replies, 9)
        commands = {command["id"]: command for command in catalog["commands"]}
        assert catalog["view"] == "assistant" and "global.nav.ontology" in commands
        identifier = "view.studio.assistant.wiki"
        assert commands[identifier]["review"]
        actions = exchange([
            rpc(11, "tools/call", name="studio_invoke", arguments={"id": identifier, "catalog": "expired"}),
            rpc(12, "tools/call", name="studio_invoke", arguments={"id": identifier, "catalog": catalog["catalog"]}),
        ])
        assert not response(actions, 11)["ok"] and response(actions, 12)["state"] == "awaitingReview"
        answer["summary"] += "\n\nSee [[Room policy]] for context."
    print(json.dumps({"type": "thread.started", "thread_id": "test-thread"}))
    print(json.dumps({"type": "item.completed", "item": {"type": "agent_message", "text": json.dumps(answer)}}))
    print(json.dumps({"type": "turn.completed", "usage": {"output_tokens": 1}}))


if __name__ == "__main__":
    options = sys.argv[1:]
    if options == ["--version"]:
        print("codex-cli 0.170.0")
    elif options == ["exec", "--help"]:
        print("  -s, --sandbox <MODE>\n      --skip-git-repo-check\n      --ignore-user-config\n      --ephemeral\n      --output-schema <FILE>")
        if Path(sys.argv[0]).name != "codex-old":
            print("      --json\n  -i, --image <FILE>...")
    elif options[-2:] == ["login", "status"]:
        print("Logged in using ChatGPT", file=sys.stderr)
    else:
        assert Path(sys.argv[0]).name != "codex-old", "An incompatible CLI must not receive the Bot request"
        bot(options)
