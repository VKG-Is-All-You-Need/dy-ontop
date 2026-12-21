"""Drive the Swing controls through the shipped native launcher and its runtime."""

import argparse
from contextlib import nullcontext
import json
import os
from pathlib import Path
import platform
import shlex
import shutil
import subprocess
import sys
import tarfile
from tempfile import TemporaryDirectory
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


def compile_agent(folder):
    classes = folder / "classes"
    classes.mkdir()
    source = Path(__file__).with_name("dyontop_desktop") / "DesktopSmokeAgent.java"
    subprocess.run(["javac", "--release", "11", "-d", classes, source], check=True)
    jar = folder / "smoke-agent.jar"
    with ZipFile(jar, "w") as archive:
        archive.writestr("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\r\nPremain-Class: DesktopSmokeAgent\r\n\r\n")
        for path in classes.glob("*.class"):
            archive.write(path, path.name)
    return jar


def app_bundle(launcher):
    target = platform.system()
    if target == 'Darwin':
        return launcher.parent.parent / 'app'
    if target == 'Windows':
        return launcher.parent / 'app'
    return launcher.parent.parent / 'lib/app'


def verify_release_stamp(launcher, installed):
    release = dict(line.split('=', 1) for line in (app_bundle(launcher) / 'studio-release.properties').read_text().splitlines())
    assert release['tag'] == os.environ['DYONTOP_TEST_RELEASE_TAG'], release
    assert release['kind'] == ('msi' if installed else 'portable'), release


def agent_workspace(_launcher, folder):
    fixture = folder / "Configuration fixture.zip"
    with ZipFile(fixture, "w") as archive:
        archive.writestr("orders.ttl", "@prefix owl: <http://www.w3.org/2002/07/owl#> .\n"
                        "<https://example.org/booking/Room> a owl:Class .\n")
        archive.writestr("orders.properties", "jdbc.url=jdbc:duckdb:\njdbc.driver=org.duckdb.DuckDBDriver\n"
                        "jdbc.password=fixture-password\n")
    return nullcontext((["--workspace", fixture], {}, "project-agent"))


def terminal_workspace(_launcher, folder):
    tools = folder / "CLI fixtures"
    tools.mkdir()
    (folder / "Owner's project").mkdir()
    for name in ("claude", "codex", "agy", "gemini", "opencode", "local-agent"):
        record = shlex.quote(str(folder / f"{name}.record"))
        scratch = shlex.quote(str(folder / f"{name}.pending"))
        tool = tools / name
        if name == "claude":
            session = shlex.quote(str(folder / "claude-session"))
            catalog = shlex.quote(str(folder / "claude-catalog"))
            bridge = (f'test -f "$DYONTOP_STUDIO_UI_SESSION"\nprintf "%s" "$DYONTOP_STUDIO_UI_SESSION" > {session}\n'
                      f'"$studio_cli" agent ui-commands > {catalog}\n')
        else:
            bridge = ""
        tool.write_text("#!/bin/sh\nset -eu\ntest -t 0 && test -t 1 || exit 7\n"
                        "studio_cli=$(command -v dyontop)\n"
                        f"{bridge}"
                        "printf '%s\\n' \"$PWD\" \"${HTTPS_PROXY-unset}\" \"${OPENAI_BASE_URL-unset}\" "
                        "\"${DYONTOP_STUDIO_ACTION_TOKEN-unset}\" \"${OPENAI_API_KEY-unset}\" \"${ANTHROPIC_API_KEY-unset}\" "
                        f"\"$studio_cli\" \"$@\" > {scratch}\nmv {scratch} {record}\n")
        tool.chmod(0o700)
    # Use separate desktop configuration directories for the terminal and pass dummy app variables to Studio.
    return nullcontext(([], {"PATH": str(tools) + os.pathsep + os.environ["PATH"],
                             "DYONTOP_TERMINAL_TEST_FOLDER": str(folder),
                             "DYONTOP_STUDIO_ACTION_TOKEN": "fixture-session-token",
                             "OPENAI_BASE_URL": "https://fixture.invalid",
                             "OPENAI_API_KEY": "fixture-openai-key",
                             "ANTHROPIC_API_KEY": "fixture-claude-key",
                             "HTTPS_PROXY": "http://fixture.invalid:1",
                             "XDG_CONFIG_HOME": str(folder / "terminal-config"),
                             "XDG_CACHE_HOME": str(folder / "terminal-cache")}, "agent-launcher"))


def agent_recovery_workspace(launcher, folder):
    tools = folder / "CLI fixtures"
    tools.mkdir()
    source = Path(__file__).with_name("dyontop_desktop") / "codex_recovery.cjs"
    if platform.system() == "Windows":
        npm = tools / "node_modules" / "@openai" / "codex"
        npm.mkdir(parents=True)
        (npm / "package.json").write_text('{"bin":{"codex":"codex.cjs"}}', encoding="utf-8")
        shutil.copyfile(source, npm / "codex.cjs")
    else:
        shutil.copyfile(source, tools / "codex")
        (tools / "codex").chmod(0o700)
    home = folder / "isolated Codex home"
    home.mkdir()
    (home / "fixture-state").write_text("signed-out", encoding="utf-8")
    runtime = app_bundle(launcher) / "lib" / "agent-runtime"
    return nullcontext(([], {"PATH": os.pathsep.join([str(tools), str(runtime), os.environ["PATH"]]),
                             "CODEX_HOME": str(home), "OPENAI_API_KEY": "",
                             "OPENAI_BASE_URL": "https://fixture.invalid/v1",
                             "HTTPS_PROXY": "http://fixture.invalid:1"}, "agent-recovery"))


def run(package, test_drivers, workspace=None, restart=False, scenario="sample"):
    installed = platform.system() == "Windows" and package.suffix == ".exe"
    temp_root = os.environ.get("RUNNER_TEMP", package.parent) if installed else package.parent
    with TemporaryDirectory(prefix="dyontop-desktop-", dir=temp_root) as temp:
        folder = Path(temp)
        launcher = package if installed else unpack(package, folder)
        if os.environ.get('DYONTOP_TEST_RELEASE_TAG'):
            verify_release_stamp(launcher, installed)
        executable = launcher.with_name("dyontop.exe" if platform.system() == "Windows" else "dyontop")
        cli = subprocess.run([executable, "workspace", "capabilities"], cwd=folder,
                             env={**os.environ, "JAVA_HOME": str(folder / "no-system-java")},
                             check=True, capture_output=True, text=True, timeout=25)
        assert {"graph", "preflight", "apply"} <= {command["name"] for command in json.loads(cli.stdout)["commands"]}
        agent = compile_agent(folder)
        report = folder / "result.log"
        data = Path(os.environ["LOCALAPPDATA"]) / f"dyontop-studio-test-{uuid4().hex}" if installed else folder / "application-data"
        # The launcher must use its bundled Java even when JAVA_HOME is invalid.
        java_options = os.environ.get("JAVA_TOOL_OPTIONS", "")
        java_options += (f' "-javaagent:{agent}" "-Ddyontop.data={data}" "-Djava.io.tmpdir={folder}"'
                         f' "-Ddesktop.smoke.report={report}" "-Ddesktop.smoke.drivers={str(test_drivers).lower()}"'
                         ' "-Ddyontop.updates.offline=true"')
        env = {**os.environ, "JAVA_HOME": str(folder / "no-system-java"),
               "JAVA_TOOL_OPTIONS": java_options, "ONTOP_LOG_LEVEL": "WARN"}
        log = folder / "launcher.log"
        configuration = workspace(launcher, folder) if workspace else nullcontext(([], {}, scenario))
        with configuration as (arguments, additions, scenario), log.open("w") as stream:
            env.update(additions)
            try:
                launch(launcher, folder, env, arguments, scenario, report, stream, data)
                if restart:
                    saved_connection = []
                    if "--action-port" in arguments:
                        saved_connection = ["--action-port", arguments[arguments.index("--action-port") + 1]]
                    launch(launcher, folder, env, saved_connection, scenario + "-restart", report, stream, data)
            except Exception:
                print(log.read_text(errors="replace"), file=sys.stderr)
                raise
            finally:
                if installed and data.exists():
                    shutil.rmtree(data)


def launch(launcher, folder, env, arguments, scenario, report, stream, data):
    options = env["JAVA_TOOL_OPTIONS"] + f' "-Ddesktop.smoke.scenario={scenario}"'
    report.unlink(missing_ok=True)
    language = "zh" if scenario == "agent-recovery" else "en"
    app = subprocess.Popen([launcher, "--language", language, *arguments], cwd=folder,
                           env={**env, "JAVA_TOOL_OPTIONS": options}, stdout=stream, stderr=subprocess.STDOUT)
    try:
        app.wait(timeout=240)
        result = report.read_text(errors="replace") if report.exists() else "The smoke agent wrote no result"
        if app.returncode != 0 or result.strip() != "OK":
            raise RuntimeError(f"Native launcher exited with {app.returncode} ({scenario}).\n{result}")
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


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("package", type=Path)
    parser.add_argument("--test-drivers", action="store_true")
    scenario = parser.add_mutually_exclusive_group()
    scenario.add_argument("--ontology", action="store_true")
    scenario.add_argument("--knowledge", action="store_true")
    scenario.add_argument("--agent", action="store_true")
    scenario.add_argument("--agent-launcher", action="store_true")
    scenario.add_argument("--agent-recovery", action="store_true")
    args = parser.parse_args()
    if args.agent_launcher and platform.system() != "Linux":
        parser.error("The interactive terminal fixture uses Linux shell programs.")
    selected = "ontology" if args.ontology else "knowledge" if args.knowledge else "project-agent" if args.agent else "sample"
    workspace = (agent_workspace if args.agent else terminal_workspace if args.agent_launcher
                 else agent_recovery_workspace if args.agent_recovery else None)
    run(args.package.resolve(), args.test_drivers, workspace=workspace,
        restart=args.agent, scenario=selected)
    if args.ontology:
        print("The native launcher verified ontology links, Action impact, and form-based modeling.")
    elif args.knowledge:
        print("The native launcher extracted PDF and Word evidence, reviewed suggestions, and graphed only the accepted facts.")
    elif args.agent:
        print("The native launcher verified Agent import, guided help, local versions, restart and project skills.")
    elif args.agent_launcher:
        print("The desktop opened all advertised Agent CLIs and a chosen binary in real terminals using local fixtures.")
    elif args.agent_recovery:
        print("The native desktop greeted locally, recovered from sign-out and provider errors, and read an Orca Bot reply.")
    else:
        print("The native launcher passed the Swing approval, inventory and automation checks.")
