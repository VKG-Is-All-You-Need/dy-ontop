"""Test a separately deployed booking ontology and Action through the native Studio launcher."""

import argparse
import base64
from contextlib import contextmanager, ExitStack
import hashlib
from io import BytesIO
import json
import re
import os
from pathlib import Path
import secrets
import shutil
import socket
import subprocess
from tempfile import TemporaryDirectory
import time
from urllib.request import Request, urlopen
from zipfile import ZipFile

from dyontop_desktop_smoke import run, unpack

SOURCES = Path(__file__).with_name("dyontop_desktop")
FIXTURE = SOURCES / "booking"
VOCABULARY = "https://example.org/bookings/"


@contextmanager
def booking_data(launcher, folder, equipment=False, assistant=False, auditor_token=None, history_access=False, staged=False):
    folder.mkdir(parents=True, exist_ok=True)
    fixture = FIXTURE
    vocabulary = VOCABULARY
    ontology = "bookings"
    action = "confirmBooking"
    title = "Rehearsal scheduling"
    label = "Confirm booking"
    object_type = "Booking"
    if equipment:
        fixture = folder / "equipment-ontology"
        fixture.mkdir()
        vocabulary = "https://example.org/equipment/"
        ontology, action, title = "equipment", "reserveEquipment", "Equipment desk"
        label, object_type = "Reserve equipment", "EquipmentBooking"
        for file in FIXTURE.iterdir():
            source = (file.read_text()
                      .replace(VOCABULARY, vocabulary)
                      .replace("dataSource: bookings", "dataSource: equipment")
                      .replace("ontology: bookings", "ontology: equipment")
                      .replace("confirmBooking", action)
                      .replace("b:Booking", "b:EquipmentBooking")
                      .replace("objectType: Booking", "objectType: EquipmentBooking")
                      .replace("Room booking", "Equipment booking")
                      .replace("Panel rehearsal", "Camera kit")
                      .replace("Closed rehearsal", "Returned projector"))
            (fixture / file.name).write_text(source)
    bundle = launcher.parent.parent / "lib" / "app"
    postgres = bundle / "postgres"
    token = secrets.token_urlsafe(32)
    password = secrets.token_urlsafe(32)
    database = folder / "bookings-db"
    password_file = folder / "booking-password"
    password_file.write_text(password + "\n")
    pg_environment = {**os.environ, "LD_LIBRARY_PATH": str(postgres / "lib")}
    action_environment = {"DY_ACTION_JDBC_PASSWORD": password,
                          "DY_ACTION_HMAC_KEY": base64.b64encode(secrets.token_bytes(32)).decode("ascii"),
                          "STUDIO_BOOKING_MINUTES": "30" if equipment else "45"}
    try:
        subprocess.run([postgres / "bin/initdb", "-D", database, "-U", "postgres", "--auth=scram-sha-256",
                        "--encoding=UTF8", "--locale=C", "--pwfile=" + str(password_file)],
                       check=True, env=pg_environment, capture_output=True, text=True, timeout=30)
    finally:
        password_file.unlink()
    with socket.socket() as connection:
        connection.bind(("127.0.0.1", 0))
        port = connection.getsockname()[1]
    pg_ctl = postgres / "bin/pg_ctl"
    jdbc_url = f"jdbc:postgresql://127.0.0.1:{port}/postgres"
    properties = f"jdbc.url={jdbc_url}\njdbc.user=postgres\n"
    driver, = (bundle / "lib").glob("postgresql-*.jar")
    jdbc = ["java", "--class-path", driver, SOURCES / "BookingDatabase.java", jdbc_url]
    sql = bundle / "action/runtime/src/main/resources/it/unibz/inf/ontop/action/action-schema.sql"
    with ExitStack() as cleanup:
        cleanup.callback(subprocess.run, [pg_ctl, "-D", database, "-m", "fast", "-w", "-t", "10", "stop"],
                         env=pg_environment, capture_output=True, timeout=15)
        subprocess.run([pg_ctl, "-D", database, "-l", folder / "booking-postgres.log", "-w", "-t", "15",
                        "-o", f"-p {port} -h 127.0.0.1 -k ''", "start"],
                       check=True, env=pg_environment, timeout=20)
        database_environment = {**os.environ, **action_environment}
        subprocess.run([*jdbc, fixture / "bookings.sql", sql, sql.with_name("workflow-schema.sql")], env=database_environment, check=True, timeout=30)
        digest = hashlib.sha256(token.encode()).hexdigest()
        roles = "booking_editor,action_history" if history_access else "booking_editor"
        identities = f"{digest}=north|studio-smoke|{roles}\n"
        if auditor_token:
            audit_digest = hashlib.sha256(auditor_token.encode()).hexdigest()
            identities += f"{audit_digest}=north|studio-auditor|action_auditor\n"
        (folder / "booking-identities.properties").write_text(identities)
        settings = folder / "booking-service.properties"
        settings.write_text(properties + f"""listen.host=127.0.0.1
listen.port=0
jdbc.pool-size=3
data-source={ontology}
ontology.file={fixture / "bookings.ttl"}
obda.file={fixture / "bookings.obda"}
actions.file={fixture / "booking-actions.ttl"}
action-mappings.file={fixture / "booking-actions.yaml"}
workflows.file={fixture / "workflows.yaml"}
identities.file=booking-identities.properties
""")
        java = launcher.parent.parent / "lib/runtime/bin/java"
        with action_service(java, bundle / "action/server.jar", settings, action_environment) as endpoint:
            archive = folder / "booking project.zip"
            sentinel = "DO $$ BEGIN RAISE EXCEPTION 'Studio executed an imported JDBC init script'; END $$"
            with ZipFile(archive, "w") as workspace:
                workspace.write(fixture / "bookings.ttl", "orders.ttl")
                workspace.write(fixture / "bookings.obda", "orders.obda")
                workspace.writestr("orders.properties", properties + f"jdbc.driver=org.postgresql.Driver\n"
                                   f"jdbc.password={password}\njdbc.initScript={sentinel}\n")
                workspace.writestr("business.json", json.dumps({
                    "name": title, "classIri": vocabulary + object_type, "objectLabel": object_type,
                    "action": action, "actionLabel": label, "ontology": ontology,
                    "endpoint": endpoint, "titleProperty": vocabulary + "title",
                }))
            yield archive, endpoint.rsplit(":", 1)[-1], token, password
            if assistant:
                verify_assistant_export(folder, java, bundle / "action/server.jar", properties, token, jdbc, database_environment)
            else:
                verification = {**database_environment, "STUDIO_BOOKING_MODE": "staged"} if staged else database_environment
                subprocess.run(jdbc, env=verification, check=True, timeout=30)


def saved_catalogue(folder, secrets_to_check):
    profiles = {}
    with ZipFile(folder / "application-data/desktop-workspaces.zip") as catalogue:
        layout = json.loads(catalogue.read("studio-workspaces.json"))["layout"]
        for name in catalogue.namelist():
            if not name.startswith("projects/"):
                continue
            with ZipFile(BytesIO(catalogue.read(name))) as saved:
                profile = json.loads(saved.read("business.json"))
                assert profile["jdbcPasswordRequired"] is True
                jdbc_settings = saved.read("orders.properties").decode()
                assert "jdbc.password" not in jdbc_settings
                assert "jdbc.initScript" not in jdbc_settings
                for secret in secrets_to_check:
                    assert all(secret.encode() not in saved.read(entry) for entry in saved.namelist())
                profiles[profile["name"]] = (profile, saved.read("orders.obda").decode(), jdbc_settings)
    return layout, profiles


@contextmanager
def booking_workspace(launcher, folder):
    with booking_data(launcher, folder, history_access=True) as (archive, port, token, password):
        yield (["--workspace", archive, "--action-port", port], {"DYONTOP_STUDIO_ACTION_TOKEN": token}, "booking")
        _, profiles = saved_catalogue(folder, [token, password])
        profile, mapping, _ = profiles["Rehearsal scheduling"]
        assert profile["classIri"] == VOCABULARY + "Booking"
        assert profile["action"] == "confirmBooking"
        assert "StudioTable" in mapping


@contextmanager
def business_skill_workspace(launcher, folder):
    with booking_data(launcher, folder, history_access=True) as (archive, port, token, password):
        yield (["--workspace", archive, "--action-port", port], {
            "DYONTOP_STUDIO_ACTION_TOKEN": token,
            "STUDIO_TEST_REHEARSAL_PASSWORD": password,
        }, "business-skill")
        verify_skill_files(launcher, folder / "Rehearsal Playbooks", "Booking review playbook", "confirmBooking",
                           (token, password, "7319", "Panel rehearsal", "actionRevision"))


def verify_skill_files(launcher, project, title, action, excluded_values):
    executable = launcher.with_name("dyontop")
    result = subprocess.run([executable, "agent", "business-skills", "--project", project],
                            capture_output=True, text=True, check=True, timeout=25)
    skill, = json.loads(result.stdout)["skills"]
    assert skill["title"] == title and skill["action"] == action and skill["action-version"] == "1.0.0"
    source = (project / ".agents/skills" / skill["name"] / "SKILL.md").read_text(encoding="utf-8")
    assert source == (project / ".claude/skills" / skill["name"] / "SKILL.md").read_text(encoding="utf-8")
    assert all(value not in source for value in excluded_values)


@contextmanager
def multiple_workspaces(launcher, folder):
    with booking_data(launcher, folder / "rehearsals") as first, booking_data(launcher, folder / "equipment", True) as second:
        archive, port, token, password = first
        companion, _, second_token, second_password = second
        yield (["--workspace", archive, "--workspace", companion, "--action-port", port], {
            "DYONTOP_STUDIO_ACTION_TOKEN": token,
            "STUDIO_TEST_REHEARSAL_PASSWORD": password,
            "STUDIO_TEST_EQUIPMENT_PASSWORD": second_password,
            "STUDIO_TEST_EQUIPMENT_TOKEN": second_token,
        }, "workspaces")
        layout, profiles = saved_catalogue(folder, [token, password, second_token, second_password])
        assert set(profiles) == {"Rehearsal scheduling", "Equipment desk"}
        assert profiles["Rehearsal scheduling"][0]["action"] == "confirmBooking"
        assert profiles["Equipment desk"][0]["action"] == "reserveEquipment"
        assert profiles["Rehearsal scheduling"][2] != profiles["Equipment desk"][2]
        assert layout["tree"]["direction"] == "horizontal" and layout["tree"]["first"]["direction"] == "vertical"
        assert len(layout["groups"]) == 3


@contextmanager
def assistant_workspace(launcher, folder):
    executable = folder / "fixture AI"
    shutil.copyfile(SOURCES / "assistant_cli.py", executable)
    executable.chmod(0o700)
    with booking_data(launcher, folder, assistant=True) as (archive, port, token, password):
        yield (["--workspace", archive, "--action-port", port], {
            "DYONTOP_STUDIO_ACTION_TOKEN": token,
            "STUDIO_TEST_AI_CLI": str(executable),
            "STUDIO_TEST_REHEARSAL_PASSWORD": password,
        }, "assistant")
        verify_skill_files(launcher, folder / "Draft Playbooks", "Draft rehearsal skill", "confirmRehearsal",
                           (token, password, "jdbc:", "UPDATE app."))
        _, profiles = saved_catalogue(folder, [token, password])
        assert profiles["AI scheduling graph"][0]["readOnly"] is True
        assert profiles["Rehearsal scheduling"][0]["action"] == "confirmBooking"


@contextmanager
def codex_bot_workspace(launcher, folder):
    installation = folder / "Codex installation"
    installation.mkdir()
    executable = installation / "codex"
    shutil.copyfile(SOURCES / "codex_cli.py", executable)
    executable.chmod(0o700)
    older = installation / "codex-old"
    shutil.copyfile(executable, older)
    older.chmod(0o700)
    auth = folder / "existing Codex home"
    auth.mkdir()
    config = 'model_provider = "other-provider"\n[model_providers.other-provider]\nbase_url = "https://example.invalid/v1"\n'
    (auth / "config.toml").write_text(config)
    with booking_data(launcher, folder, history_access=True, staged=True) as (archive, port, token, password):
        environment = {"PATH": str(installation) + os.pathsep + os.environ["PATH"], "CODEX_HOME": str(auth),
                       "OPENAI_BASE_URL": "https://example.invalid/v1", "HTTPS_PROXY": "http://127.0.0.1:1",
                       "DYONTOP_STUDIO_ACTION_TOKEN": token, "DYONTOP_ACTION_TOKEN": token, "DYONTOP_JDBC_PASSWORD": password}
        yield (["--workspace", archive, "--action-port", port], environment, "codex-bot")
        cli = launcher.with_name("dyontop")
        env = {**os.environ, **environment, "JAVA_TOOL_OPTIONS": os.environ.get("JAVA_TOOL_OPTIONS", "")
               + f' "-Djava.io.tmpdir={folder}" "-Ddyontop.data={folder / "application-data"}"'}
        detection = subprocess.run([cli, "agent", "codex-status"], cwd=folder, env=env,
                                   capture_output=True, text=True, check=True, timeout=20)
        assert json.loads(detection.stdout)["state"] == "ready"
        result = subprocess.run([cli, "agent", "bot", "--workspace", archive, "--goal", "Can Panel rehearsal be confirmed?"],
                                cwd=folder, env=env, capture_output=True, text=True, check=True, timeout=55)
        assert json.loads(result.stdout)["next"] == "REVIEW"
        old_result = subprocess.run([cli, "agent", "bot", "--workspace", archive, "--codex", older,
                                     "--goal", "Can Panel rehearsal be confirmed?"],
                                    cwd=folder, env=env, capture_output=True, text=True, timeout=20)
        assert old_result.returncode == 1 and json.loads(old_result.stdout)["code"] == "upgrade", old_result.stdout
        assert (auth / "config.toml").read_text() == config and list(auth.iterdir()) == [auth / "config.toml"]
        assert not (folder / ".agents").exists() and not (folder / ".codex").exists()
        assert not list(folder.glob("dyontop-codex-bot-*"))


def project_agent(package):
    with TemporaryDirectory(prefix="dyontop-agent-", dir=package.parent) as temporary:
        directory = Path(temporary)
        launcher = unpack(package, directory)
        executable = launcher.with_name("dyontop")
        project = directory / "Rehearsal project"
        auditor_token = secrets.token_urlsafe(32)
        with booking_data(launcher, project, auditor_token=auditor_token) as (archive, port, token, password):
            environment = {**os.environ, "JAVA_HOME": str(directory / "no-system-java"), "ONTOP_LOG_LEVEL": "WARN",
                           "DYONTOP_JDBC_PASSWORD": password, "DYONTOP_ACTION_TOKEN": token}
            endpoint = f"http://127.0.0.1:{port}"
            target = VOCABULARY + "instance/north/75"

            def cli(*args, ok=True, audit=False):
                env = {**environment, "DYONTOP_ACTION_TOKEN": auditor_token} if audit else environment
                result = subprocess.run([executable, *args], cwd=project, env=env, capture_output=True,
                                        text=True, timeout=45)
                assert (result.returncode == 0) == ok, (args, result.stdout, result.stderr)
                payload = json.loads(result.stdout)
                assert payload["ok"] == ok, (args, payload)
                return payload

            preview = cli("agent", "preview", "--provider", "both")
            assert preview["scope"] == "project" and not preview["conflicts"]
            assert not (project / ".dyontop").exists() and not (project / ".agents").exists()
            installed = cli("agent", "install", "--provider", "both", "--workspace", archive.name)
            assert installed["attached"] and installed["workspace"] == archive.name
            assert Path(installed["launcher"]) == executable
            assert len(installed["skills"]) == 2
            assert token not in (project / ".dyontop/agent.json").read_text()
            assert password not in (project / ".dyontop/agent.json").read_text()
            assert cli("workspace", "info")["name"] == "Rehearsal scheduling"
            assert any(entity["iri"] == VOCABULARY + "Booking" for entity in cli("workspace", "schema")["entities"])
            assert any(row["title"] == "Panel rehearsal" for row in cli("workspace", "objects")["rows"])
            assert cli("workspace", "object", "--iri", target)["title"] == "Panel rehearsal"
            assert cli("workspace", "validate")["ok"]
            assert "SELECT" in cli("workspace", "plan", "--query", f"SELECT ?s WHERE {{ ?s a <{VOCABULARY}Booking> }}")["plan"].upper()
            assert cli("workspace", "query", "--query", f"ASK {{ <{target}> <{VOCABULARY}status> 'REQUESTED' }}")["value"]

            jdbc_file = project / "database.properties"
            with ZipFile(archive) as source:
                connection = source.read("orders.properties").decode().splitlines()
            jdbc_file.write_text("\n".join(line for line in connection if line.startswith(("jdbc.url=", "jdbc.driver=", "jdbc.user="))))
            assert any(table["display"] == "app.bookings" for table in cli("workspace", "tables", "--jdbc-file", jdbc_file)["tables"])
            cli("workspace", "table", "--jdbc-file", jdbc_file, "--table", "app.bookings")
            graph_archive = project / "Linked graph.zip"
            graph = cli("workspace", "build-vkg", "--jdbc-file", jdbc_file, "--tables", "app.bookings,app.rooms", "--out", graph_archive)
            mapped = graph["classIri"]
            with ZipFile(graph_archive) as exported:
                assert password.encode() not in exported.read("orders.properties")
                assert b"jdbc.initScript" not in exported.read("orders.properties")
            graph_context = ["--workspace", graph_archive]
            assert cli("workspace", "graph", *graph_context)["edges"]
            mapped_object = cli("workspace", "objects", *graph_context)["rows"][0]["iri"]
            assert cli("workspace", "neighbors", *graph_context, "--iri", mapped_object)["edges"]
            cli("workspace", "edit-model", *graph_context, "--kind", "OBJECT", "--name", "Cancellation notice",
                "--out", project / "Model draft.zip")
            spec = {"schemaVersion": 1, "name": "confirmRehearsal", "label": "Confirm rehearsal",
                    "role": "booking_editor", "fromStatus": "REQUESTED", "toStatus": "CONFIRMED"}
            for field, column in (("tenant", "tenant_id"), ("key", "booking_id"), ("version", "revision"), ("status", "status")):
                spec[field + "Column"] = column
                spec[field + "Property"] = mapped + "/property/" + column
            spec_file = project / "proposal.json"
            spec_file.write_text(json.dumps(spec))
            action_archive = project / "Action draft.zip"
            cli("workspace", "draft-action", *graph_context, "--table", "app.bookings", "--spec", spec_file,
                "--out", action_archive)
            cli("workspace", "validate", "--workspace", action_archive)
            verify_mcp(executable, project, endpoint, environment)
            verify_import_mcp(executable, project, archive, endpoint, environment)

            service = ["--endpoint", endpoint]
            assert "confirmBooking" in json.dumps(cli("workspace", "catalog", *service)["response"])
            assert "confirmBooking" in json.dumps(cli("workspace", "suggest", *service, "--iri", target)["response"])
            params = project / "inputs.json"
            params.write_text(json.dumps({"booking": 75, "duration": 45}))
            review = project / "review.json"
            proposal = cli("workspace", "preflight", *service, "--ontology", "bookings", "--action", "confirmBooking",
                           "--inputs", params, "--out", review)
            assert "actionRevision" in proposal["review"] and proposal["review"]["reviewedVersion"] in (0, "0")
            second_review = project / "second-review.json"
            cli("workspace", "preflight", *service, "--ontology", "bookings", "--action", "confirmBooking",
                "--inputs", params, "--out", second_review)
            assert token not in review.read_text()
            assert cli("workspace", "query", "--query", f"ASK {{ <{target}> <{VOCABULARY}status> 'REQUESTED' }}")["value"]
            cli("workspace", "apply", *service, "--review", review, ok=False)
            committed = cli("workspace", "apply", *service, "--review", review, "--confirm")
            repeated = cli("workspace", "apply", *service, "--review", review, "--confirm")
            receipt = committed["executionId"]
            assert receipt and repeated["executionId"] == receipt
            cli("workspace", "apply", *service, "--review", second_review, "--confirm", ok=False)
            assert cli("workspace", "receipt", *service, "--id", receipt, ok=False)["status"] == 403
            assert receipt in json.dumps(cli("workspace", "receipt", *service, "--id", receipt, audit=True)["response"])
            assert receipt in json.dumps(cli("workspace", "history", *service, audit=True)["response"])
            assert isinstance(cli("workspace", "automation-runs", *service, audit=True)["response"], list)
            assert cli("workspace", "query", "--query", f"ASK {{ <{target}> <{VOCABULARY}status> 'CONFIRMED' }}")["value"]
            managed = directory / "Studio versioned project"
            cli("agent", "create", "--project", managed)
            shutil.copyfile(archive, managed / "booking.zip")
            saved = cli("agent", "save-version", "--project", managed, "--workspace", "booking.zip")
            version = cli("agent", "version", "--project", managed)
            assert version["revision"] == saved["revision"] and version["changes"]["business"] == "added"
            assert cli("workspace", "object", "--project", managed, "--iri", target)["title"] == "Panel rehearsal"
            cli("agent", "restore-version", "--project", managed, "--confirm")
            assert len(cli("agent", "versions", "--project", managed)["versions"]) == 3
            cli("agent", "detach")
            assert not (project / ".dyontop/agent.json").exists() and archive.is_file()
            assert not (project / ".agents/skills/dyontop-workspace/SKILL.md").exists()
            assert not (project / ".claude/skills/dyontop-workspace/SKILL.md").exists()


def verify_mcp(executable, project, endpoint, environment):
    def request(identifier, method, **parameters):
        return {"jsonrpc": "2.0", "id": identifier, "method": method, "params": parameters}

    messages = [
        request(1, "initialize", protocolVersion="2025-11-25"),
        request(2, "tools/list"),
        request(3, "tools/call", name="workspace_objects", arguments={"limit": 5}),
        request(4, "tools/call", name="workspace_objects", arguments={"workspace": "other.zip"}),
        request(5, "tools/call", name="workspace_query", arguments={"file": "another-project.rq"}),
        request(6, "tools/call", name="workspace_apply", arguments={}),
        request(7, "tools/call", name="workspace_query",
                arguments={"query": "SELECT * WHERE { SERVICE <http://127.0.0.1:1/> { ?s ?p ?o } }"}),
        request(8, "tools/call", name="workspace_preflight",
                arguments={"ontology": "bookings", "action": "confirmBooking", "parameters": {"booking": 75, "duration": 45}}),
    ]
    result = subprocess.run([executable, "agent", "mcp", "--project", ".", "--endpoint", endpoint], cwd=project,
                            env=environment, input="".join(json.dumps(message) + "\n" for message in messages),
                            capture_output=True, text=True, timeout=60, check=True)
    replies = {item["id"]: item for item in map(json.loads, result.stdout.splitlines())}
    assert replies[1]["result"]["protocolVersion"] == "2025-11-25"
    names = {tool["name"] for tool in replies[2]["result"]["tools"]}
    assert {"workspace_objects", "workspace_graph", "workspace_preflight"} <= names
    assert not {"workspace_apply", "workspace_agent_confirm", "workspace_edit_model"} & names
    assert "Panel rehearsal" in replies[3]["result"]["content"][0]["text"] and not replies[3]["result"]["isError"]
    assert all(replies[i]["error"]["code"] == -32602 for i in (4, 5, 6))
    assert replies[7]["result"]["isError"]
    assert not replies[8]["result"]["isError"]


def verify_import_mcp(executable, project, archive, endpoint, environment):
    sources = project / "Incoming ontology"
    sources.mkdir()
    with ZipFile(archive) as source:
        for name in ("orders.ttl", "orders.obda", "orders.properties", "business.json"):
            (sources / name).write_bytes(source.read(name))
    def request(identifier, method, **parameters):
        return {"jsonrpc": "2.0", "id": identifier, "method": method, "params": parameters}

    messages = [
        request(1, "initialize", protocolVersion="2025-11-25"),
        request(2, "tools/list"),
        request(3, "tools/call", name="workspace_import_preview", arguments={}),
        request(4, "tools/call", name="workspace_import", arguments={"save-as": "../escaped.zip"}),
        request(5, "tools/call", name="workspace_import", arguments={"save-as": "Agent imported.zip"}),
        request(6, "tools/call", name="workspace_objects", arguments={"limit": 5}),
        request(7, "tools/call", name="workspace_edit_model", arguments={
            "kind": "OBJECT", "name": "Cancellation notice", "save-as": "Agent edited.zip"}),
        request(8, "tools/call", name="workspace_schema", arguments={}),
    ]
    result = subprocess.run([executable, "agent", "mcp", "--import-dir", sources, "--endpoint", endpoint], cwd=project,
                            env=environment, input="".join(json.dumps(message) + "\n" for message in messages),
                            capture_output=True, text=True, timeout=65, check=True)
    replies = {item["id"]: item for item in map(json.loads, result.stdout.splitlines())}
    tools = {tool["name"] for tool in replies[2]["result"]["tools"]}
    assert {"workspace_import", "workspace_import_preview", "workspace_build_vkg", "workspace_edit_model"} <= tools
    assert "workspace_apply" not in tools and not (project / "escaped.zip").exists()
    assert json.loads(replies[3]["result"]["content"][0]["text"])["mode"] == "mapped"
    assert replies[4]["result"]["isError"]
    assert not any(replies[i]["result"]["isError"] for i in (5, 6, 7, 8)), replies
    assert "Panel rehearsal" in replies[6]["result"]["content"][0]["text"]
    assert "Cancellation notice" in replies[8]["result"]["content"][0]["text"]
    with ZipFile(sources / "Agent imported.zip") as destination:
        assert b"jdbc.password" not in destination.read("orders.properties")
    assert not (sources / ".agents").exists()

    facts = project / "External data"
    facts.mkdir()
    (facts / "equipment.json").write_text('{"name": "Cooling unit", "temperature": 42}', encoding="utf-8")
    (facts / "partner.trig").write_text(
        '<urn:partner:graph> { <urn:partner:unit> a <urn:partner:Equipment> }', encoding="utf-8")
    messages = [
        request(1, "initialize", protocolVersion="2025-11-25"),
        request(2, "tools/call", name="workspace_import_preview", arguments={}),
        request(3, "tools/call", name="workspace_import", arguments={"save-as": "Mixed sources.zip"}),
        request(4, "tools/call", name="workspace_query", arguments={"query":
            'ASK { ?source <http://www.w3.org/2000/01/rdf-schema#label> "Cooling unit" . '
            'GRAPH <urn:partner:graph> { <urn:partner:unit> a <urn:partner:Equipment> } }'}),
    ]
    result = subprocess.run([executable, "agent", "mcp", "--import-dir", facts], cwd=project,
                            env=environment, input="".join(json.dumps(message) + "\n" for message in messages),
                            capture_output=True, text=True, timeout=65, check=True)
    replies = {item["id"]: item["result"] for item in map(json.loads, result.stdout.splitlines())}
    assert all(not replies[i]["isError"] for i in (2, 3, 4)), replies
    assert json.loads(replies[2]["content"][0]["text"])["selected"]["data"] == ["equipment.json", "partner.trig"]
    assert json.loads(replies[4]["content"][0]["text"])["value"] is True
    with ZipFile(facts / "Mixed sources.zip") as destination:
        assert b"<urn:partner:graph>" in destination.read("facts.nq")


def verify_assistant_export(folder, java, server, properties, token, jdbc, environment):
    subprocess.run(jdbc, env={**environment, "STUDIO_BOOKING_MODE": "staged"}, check=True, timeout=30)
    exported = folder / "published-fixture"
    exported.mkdir()
    with ZipFile(folder / "AI review.zip") as archive:
        assert json.loads(archive.read("business.json"))["readOnly"] is True
        assert "jdbc.password" not in archive.read("orders.properties").decode()
        for filename in ("orders.ttl", "orders.obda", "order-actions.ttl", "order-actions.yaml", "workflows.yaml"):
            (exported / filename).write_bytes(archive.read(filename))
    settings = exported / "service.properties"
    settings.write_text(properties + f"""listen.host=127.0.0.1
listen.port=0
jdbc.pool-size=3
data-source=orders
ontology.file=orders.ttl
obda.file=orders.obda
actions.file=order-actions.ttl
action-mappings.file=order-actions.yaml
workflows.file=workflows.yaml
identities.file={folder / "booking-identities.properties"}
""")
    with action_service(java, server, settings, environment) as endpoint:
        url = endpoint + "/api/v2/ontologies/orders/actions/confirmRehearsal/apply"
        headers = {"Authorization": "Bearer " + token, "Content-Type": "application/json"}
        parameters = {"object": 75}
        payload = {"parameters": parameters, "options": {"mode": "VALIDATE_ONLY"}}
        with urlopen(Request(url, json.dumps(payload).encode(), headers), timeout=20) as response:
            assert json.load(response)["validation"]["result"] == "VALID"
            headers["X-Dy-Action-Revision"] = response.headers["X-Dy-Action-Revision"]
            headers["X-Dy-Reviewed-Version"] = response.headers["X-Dy-Reviewed-Version"]
        headers["Idempotency-Key"] = "assistant-reviewed-fixture"
        payload["options"]["mode"] = "VALIDATE_AND_EXECUTE"
        with urlopen(Request(url, json.dumps(payload).encode(), headers), timeout=20) as response:
            assert json.load(response)["validation"]["result"] == "VALID"
            assert response.headers["X-Dy-Execution-Id"]
    subprocess.run(jdbc, env={**environment, "STUDIO_BOOKING_MODE": "assistant"}, check=True, timeout=30)


@contextmanager
def action_service(java, server, settings, environment):
    # The standalone server takes its settings path as its only argument.
    log = settings.with_suffix(".log")
    with log.open("w") as output:
        with subprocess.Popen([java, "-jar", server, settings], env={**os.environ, **environment},
                              stdout=output, stderr=subprocess.STDOUT) as process:
            try:
                deadline = time.monotonic() + 45
                while time.monotonic() < deadline and process.poll() is None:
                    listening = re.search(r"listening on /127\.0\.0\.1:(\d+)", log.read_text())
                    if listening:
                        yield f"http://127.0.0.1:{listening[1]}"
                        return
                    time.sleep(0.1)
                raise RuntimeError(f"Booking Action server failed to start\n{log.read_text()}")
            finally:
                if process.poll() is None:
                    process.terminate()
                    try:
                        process.wait(timeout=10)
                    except subprocess.TimeoutExpired:
                        process.kill()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("package", type=Path)
    scenario = parser.add_mutually_exclusive_group()
    scenario.add_argument("--multi", action="store_true")
    scenario.add_argument("--assistant", action="store_true")
    scenario.add_argument("--codex-bot", action="store_true")
    scenario.add_argument("--project-agent", action="store_true")
    scenario.add_argument("--business-skill", action="store_true")
    args = parser.parse_args()
    if args.project_agent:
        project_agent(args.package.resolve())
        print("The bundled CLI and MCP explored a PostgreSQL ontology and verified project attachment, review, commit and audit.")
    else:
        fixture = (multiple_workspaces if args.multi else assistant_workspace if args.assistant else codex_bot_workspace
                   if args.codex_bot else business_skill_workspace if args.business_skill else booking_workspace)
        run(args.package.resolve(), False, fixture, restart=args.multi or args.business_skill)
        if args.multi:
            print("The native launcher restored dragged split tabs and verified separate PostgreSQL Action commits and audits.")
        elif args.assistant:
            print("The native assistant built a live VKG and exported a validated Action. A separate deployment verified the commit and audit.")
        elif args.codex_bot:
            print("The native Codex Bot discovered the CLI, read PostgreSQL over scoped stdio, and handed off review without a database write.")
        elif args.business_skill:
            print("The desktop saved a business Skill, reopened it after restart, and verified a new PostgreSQL Action and audit.")
        else:
            print("The native launcher ran the booking Action and verified the committed booking and audit.")
