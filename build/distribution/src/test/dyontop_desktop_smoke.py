"""Launch the shipped application and run its database examples through the Studio API."""

import json
import os
from pathlib import Path
import platform
import shutil
import socket
import subprocess
import sys
import tarfile
from tempfile import TemporaryDirectory
import time
from urllib.error import URLError
from urllib.request import Request, urlopen
from uuid import uuid4
from zipfile import ZipFile


NAME = "Dy-Ontop Studio"


def unpack(archive, folder):
    system = platform.system()
    if system == "Darwin":
        subprocess.run(["ditto", "-x", "-k", str(archive), str(folder)], check=True)
        return folder / (NAME + ".app") / "Contents" / "MacOS" / NAME
    if system == "Windows":
        with ZipFile(archive) as package:
            package.extractall(folder)
        return folder / NAME / (NAME + ".exe")
    with tarfile.open(archive) as package:
        package.extractall(folder, filter="data")
    return folder / NAME / "bin" / NAME


def events(base, endpoint, payload, timeout=75):
    request = Request(base + endpoint, data=json.dumps(payload).encode(), headers={"Content-Type": "application/json"})
    with urlopen(request, timeout=timeout) as response:
        assert response.headers.get_content_type() == "application/x-ndjson"
        return [json.loads(line) for line in response]


def request(base, endpoint):
    with urlopen(base + endpoint, timeout=5) as response:
        return json.load(response)


def completed(base, endpoint, payload):
    result = events(base, endpoint, payload)[-1]
    assert result["ok"], result
    return result


def verify(base, workspace, test_drivers):
    assert workspace["localExamples"], workspace.keys()
    rows = completed(base, "/api/run", {**workspace, "mode": "query"})["rows"]
    assert len(rows) == 3
    catalog = request(base, "/api/drivers")["drivers"]
    assert all(next(driver for driver in catalog if driver["id"] == name)["installed"] for name in ["duckdb", "postgresql"])

    inventory = completed(base, "/api/examples", {"id": "inventory"})
    low_stock = completed(base, "/api/run", {**inventory, "mode": "query"})["rows"]
    assert [row[0]["value"] for row in low_stock] == ["USB-C Cable", "Adapter"], low_stock

    orders = completed(base, "/api/examples", {"id": "approval"})
    assert orders["localExample"] and "jdbc.password" not in orders["documents"]["jdbc"]
    order_iri = "https://example.org/orders/instance/north/42"
    suggest = completed(base, "/api/action", {"suggestTarget": order_iri, "localExample": True})
    approve = next(item for item in suggest["response"]["suggestions"] if item["actionType"]["apiName"] == "approveOrder")
    assert approve["status"] == "READY" and approve["parameters"]["order"] == "42", approve
    executed = completed(base, "/api/action", {"localExample": True, "ontology": "orders", "action": "approveOrder",
                          "execute": True, "parameters": approve["parameters"], "key": uuid4().hex,
                          "actionRevision": approve["actionRevision"], "reviewedVersion": approve["reviewedVersion"]})
    assert executed["executionId"]
    rows = completed(base, "/api/run", {**orders, "mode": "query"})["rows"]
    assert any(row[-1]["value"] == order_iri and row[2]["value"] == "APPROVED" for row in rows), rows

    automation = completed(base, "/api/action", {"automationExample": True, "localExample": True})
    assert automation["run"]["status"] == "SUCCEEDED", automation
    assert automation["run"]["sourceExecutionId"] != automation["run"]["effectExecutionId"], automation
    replay = completed(base, "/api/action", {"automationExample": True, "localExample": True})
    assert replay["run"]["effectExecutionId"] == automation["run"]["effectExecutionId"], replay

    if test_drivers:
        assert not next(driver for driver in catalog if driver["id"] == "h2")["installed"]
        installed = completed(base, "/api/drivers", {"id": "h2"})["drivers"]
        assert next(driver for driver in installed if driver["id"] == "h2")["installed"]
        jdbc = """jdbc.url=jdbc:h2:mem:driver_smoke;DB_CLOSE_DELAY=-1
jdbc.driver=org.h2.Driver
jdbc.user=sa
jdbc.initScript=CREATE SCHEMA IF NOT EXISTS app; CREATE TABLE IF NOT EXISTS app.orders (tenant_id varchar, order_id bigint, row_version bigint, status varchar, primary key(tenant_id, order_id)); MERGE INTO app.orders KEY(tenant_id,order_id) VALUES ('north',42,3,'PENDING')
"""
        h2 = {**workspace, "documents": {**workspace["documents"], "jdbc": jdbc}, "mode": "query"}
        rows = completed(base, "/api/run", h2)["rows"]
        assert len(rows) == 1 and rows[0][1]["value"] == "42", rows


def run(package, test_drivers):
    installed = platform.system() == "Windows" and package.suffix == ".exe"
    temp_root = os.environ.get("RUNNER_TEMP", package.parent) if installed else package.parent
    with TemporaryDirectory(prefix="dyontop-desktop-", dir=temp_root) as temp:
        folder = Path(temp)
        launcher = package if installed else unpack(package, folder)
        with socket.socket() as listener:
            listener.bind(("127.0.0.1", 0))
            port = listener.getsockname()[1]
        base = f"http://127.0.0.1:{port}"
        data = Path(os.environ["LOCALAPPDATA"]) / f"dyontop-studio-test-{uuid4().hex}" if installed else folder / "application-data"
        # The launcher must use its own Java even with JAVA_HOME pointed to a nonexistent installation.
        java_options = os.environ.get("JAVA_TOOL_OPTIONS", "")
        env = {**os.environ, "JAVA_HOME": str(folder / "no-system-java"),
               "JAVA_TOOL_OPTIONS": f'{java_options} -Ddyontop.data="{data}" -Djava.io.tmpdir="{folder}"',
               "ONTOP_LOG_LEVEL": "WARN"}
        log = folder / "launcher.log"
        with log.open("w") as stream:
            app = subprocess.Popen([launcher, "--no-browser", "--port", str(port)], cwd=folder,
                                   env=env, stdout=stream, stderr=subprocess.STDOUT)
            try:
                for _ in range(200):
                    if app.poll() is not None:
                        break
                    try:
                        workspace = request(base, "/api/workspace")
                    except (OSError, URLError):
                        time.sleep(0.15)
                    else:
                        verify(base, workspace, test_drivers)
                        return
                raise RuntimeError("The native launcher did not start Studio")
            except Exception:
                print(log.read_text(errors="replace"), file=sys.stderr)
                raise
            finally:
                if app.poll() is None:
                    if platform.system() == "Windows":
                        pg = launcher.parent / "app" / "postgres" / "bin"
                        for pid_file in (data / "examples").glob("dyontop-orders-*/db/postmaster.pid"):
                            subprocess.run([pg / "pg_ctl.exe", "-D", pid_file.parent, "-w", "-t", "5", "-m", "fast", "stop"],
                                           capture_output=True, timeout=10)
                        subprocess.run(["taskkill", "/PID", str(app.pid), "/T", "/F"], capture_output=True)
                    else:
                        app.terminate()
                    try:
                        app.wait(timeout=20)
                    except subprocess.TimeoutExpired:
                        app.kill()
                        app.wait(timeout=5)
                if installed and data.exists():
                    shutil.rmtree(data)


if __name__ == "__main__":
    archive = Path(sys.argv[1]).resolve()
    run(archive, "--test-drivers" in sys.argv[2:])
    print("Native launcher, bundled runtime, DuckDB inventory, PostgreSQL approval and automation passed.")
