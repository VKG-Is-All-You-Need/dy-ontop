#!/usr/bin/env python3
"""Fixture for Studio's JSON stdio adapter. Uses no provider account or network."""

import json
import os
import sys


request = sys.stdin.read()
assert "jdbc:postgresql:" not in request and "jdbc.password" not in request
assert "DYONTOP_STUDIO_ACTION_TOKEN" not in os.environ
assert "STUDIO_TEST_REHEARSAL_PASSWORD" not in os.environ
context = json.loads(request.split("Schema context (JSON)\n", 1)[1])
namespace = "https://dyontop.org/studio/generated/app.bookings"

if "unknown ontology term" in request:
    reply = {"schemaVersion": 1, "name": "Invalid graph", "labels": [
        {"iri": "https://example.org/absent", "name": "Absent object"}
    ]}
elif "Create a Dynamic Ontop Studio VKG" in request:
    assert any(node["iri"] == namespace for node in context["entities"])
    assert any(node["kind"] == "LINK" and node["iri"].endswith("/scheduled_in") for node in context["entities"])
    reply = {
        "schemaVersion": 1,
        "name": "AI scheduling graph",
        "labels": [
            {"iri": namespace, "name": "Rehearsal booking", "description": "A request to reserve a rehearsal space."},
            {"iri": namespace + "/link/scheduled_in", "name": "scheduled in"}
        ]
    }
else:
    assert context["targetClass"] == namespace
    assert context["relation"]["table"] == "app.bookings"
    assert context["relation"]["primaryKey"] == ["tenant_id", "booking_id"]
    reply = {"schemaVersion": 1, "name": "confirmRehearsal", "label": "Confirm rehearsal",
             "role": "booking_editor", "fromStatus": "REQUESTED", "toStatus": "CONFIRMED"}
    for name, column in [("tenant", "tenant_id"), ("key", "booking_id"), ("version", "revision"), ("status", "status")]:
        reply[name + "Column"] = column
        reply[name + "Property"] = namespace + "/property/" + column
    if "mismatch the selected field" in request:
        reply["statusProperty"] = namespace + "/property/title"

print(json.dumps(reply))
