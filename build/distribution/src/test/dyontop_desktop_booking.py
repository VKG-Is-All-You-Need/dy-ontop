"""Test a separately deployed booking ontology and Action through the native Studio launcher."""

import argparse
import base64
from contextlib import contextmanager, ExitStack
import hashlib
import json
import re
import os
from pathlib import Path
import secrets
import socket
import subprocess
import time
from zipfile import ZipFile

from dyontop_desktop_smoke import run

SOURCES = Path(__file__).with_name("dyontop_desktop")
FIXTURE = SOURCES / "booking"
VOCABULARY = "https://example.org/bookings/"


@contextmanager
def booking_workspace(launcher, folder):
    bundle = launcher.parent.parent / "lib" / "app"
    postgres = bundle / "postgres"
    token = secrets.token_urlsafe(32)
    password = secrets.token_urlsafe(32)
    database = folder / "bookings-db"
    password_file = folder / "booking-password"
    password_file.write_text(password + "\n")
    pg_environment = {**os.environ, "LD_LIBRARY_PATH": str(postgres / "lib")}
    action_environment = {"DY_ACTION_JDBC_PASSWORD": password,
                          "DY_ACTION_HMAC_KEY": base64.b64encode(secrets.token_bytes(32)).decode("ascii")}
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
        subprocess.run([*jdbc, FIXTURE / "bookings.sql", sql, sql.with_name("workflow-schema.sql")], env=database_environment, check=True, timeout=30)
        digest = hashlib.sha256(token.encode()).hexdigest()
        (folder / "booking-identities.properties").write_text(f"{digest}=north|studio-smoke|booking_editor\n")
        settings = folder / "booking-service.properties"
        settings.write_text(properties + f"""listen.host=127.0.0.1
listen.port=0
jdbc.pool-size=3
data-source=bookings
ontology.file={FIXTURE / "bookings.ttl"}
obda.file={FIXTURE / "bookings.obda"}
actions.file={FIXTURE / "booking-actions.ttl"}
action-mappings.file={FIXTURE / "booking-actions.yaml"}
workflows.file={FIXTURE / "workflows.yaml"}
identities.file=booking-identities.properties
""")
        java = launcher.parent.parent / "lib/runtime/bin/java"
        with action_service(java, bundle / "action/server.jar", settings, action_environment) as endpoint:
            archive = folder / "booking project.zip"
            sentinel = "DO $$ BEGIN RAISE EXCEPTION 'Studio executed an imported JDBC init script'; END $$"
            with ZipFile(archive, "w") as workspace:
                workspace.write(FIXTURE / "bookings.ttl", "orders.ttl")
                workspace.write(FIXTURE / "bookings.obda", "orders.obda")
                workspace.writestr("orders.properties", properties + f"jdbc.driver=org.postgresql.Driver\n"
                                   f"jdbc.password={password}\njdbc.initScript={sentinel}\n")
                workspace.writestr("business.json", json.dumps({
                    "name": "Rehearsal scheduling", "classIri": VOCABULARY + "Booking", "objectLabel": "Booking",
                    "action": "confirmBooking", "actionLabel": "Confirm booking", "ontology": "bookings",
                    "endpoint": endpoint, "titleProperty": VOCABULARY + "title",
                }))
            yield (["--workspace", archive, "--action-port", endpoint.rsplit(":", 1)[-1]], {"DYONTOP_STUDIO_ACTION_TOKEN": token}, "booking")
            subprocess.run(jdbc, env=database_environment, check=True, timeout=30)
            with ZipFile(folder / "application-data/business-workspace.zip") as saved:
                profile = json.loads(saved.read("business.json"))
                assert profile["name"] == "Rehearsal scheduling"
                assert profile["classIri"] == VOCABULARY + "Booking"
                assert profile["action"] == "confirmBooking"
                assert profile["jdbcPasswordRequired"] is True
                jdbc_settings = saved.read("orders.properties").decode()
                assert "jdbc.password" not in jdbc_settings
                assert "jdbc.initScript" not in jdbc_settings
                assert "StudioTable" in saved.read("orders.obda").decode()
                assert all(token.encode() not in saved.read(entry) for entry in saved.namelist())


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
    args = parser.parse_args()
    run(args.package.resolve(), False, booking_workspace)
    print("The native launcher ran the booking Action and verified the committed booking and audit.")
