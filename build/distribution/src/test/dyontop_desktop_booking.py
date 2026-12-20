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
import time
from urllib.request import Request, urlopen
from zipfile import ZipFile

from dyontop_desktop_smoke import run

SOURCES = Path(__file__).with_name("dyontop_desktop")
FIXTURE = SOURCES / "booking"
VOCABULARY = "https://example.org/bookings/"


@contextmanager
def booking_data(launcher, folder, equipment=False, assistant=False):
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
        (folder / "booking-identities.properties").write_text(f"{digest}=north|studio-smoke|booking_editor\n")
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
                subprocess.run(jdbc, env=database_environment, check=True, timeout=30)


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
    with booking_data(launcher, folder) as (archive, port, token, password):
        yield (["--workspace", archive, "--action-port", port], {"DYONTOP_STUDIO_ACTION_TOKEN": token}, "booking")
        _, profiles = saved_catalogue(folder, [token, password])
        profile, mapping, _ = profiles["Rehearsal scheduling"]
        assert profile["classIri"] == VOCABULARY + "Booking"
        assert profile["action"] == "confirmBooking"
        assert "StudioTable" in mapping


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
        _, profiles = saved_catalogue(folder, [token, password])
        assert profiles["AI scheduling graph"][0]["readOnly"] is True
        assert profiles["Rehearsal scheduling"][0]["action"] == "confirmBooking"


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
    args = parser.parse_args()
    fixture = multiple_workspaces if args.multi else assistant_workspace if args.assistant else booking_workspace
    run(args.package.resolve(), False, fixture, restart=args.multi)
    if args.multi:
        print("The native launcher restored dragged split tabs and verified separate PostgreSQL Action commits and audits.")
    elif args.assistant:
        print("The native assistant built a live VKG and exported a validated Action. A separate deployment verified the commit and audit.")
    else:
        print("The native launcher ran the booking Action and verified the committed booking and audit.")
