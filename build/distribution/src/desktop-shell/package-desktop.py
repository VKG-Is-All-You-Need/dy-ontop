"""Assemble the pinned desktop shell and the existing Dynamic Ontop distribution."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import platform
import re
import shutil
import subprocess
import sys
from tempfile import TemporaryDirectory
from zipfile import ZipFile


HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent / "desktop"))
from package import CLI, DESKTOP_SOURCES, app_icon, make_runtime, native_platform, prepare_launcher

LINUX_DESKTOP_ID = "io.github.vkgisallyouneed.DyOntopStudio"
FORBIDDEN_BASENAMES = frozenset({"orca", "orca-ide", "orca.exe", "orca.cmd", "app-update.yml", ".orca"})
FORBIDDEN_LITERAL_PATTERNS = (
    ("quoted-dot-orca", re.compile(r"""['"`]\.orca['"`/]|/\.orca/""")),
    ("com.stablyai.orca", re.compile(r"com\.stablyai\.orca")),
    ("orca-agents", re.compile(r"orca-agents")),
    ("tmp-orca-daemon", re.compile(r"/tmp/\.orca-daemon-")),
    ("linux-orca-cli-shim", re.compile(r"linux-orca-cli-shim")),
    ("orca-headless-secret-store", re.compile(r"orca-headless-secret-store")),
    ("opt-orca-dir", re.compile(r"""/opt/Orca(?:/|['"`])""")),
)


def is_forbidden_entry_name(name):
    lowered = name.lower()
    if lowered == "license.orca.txt":
        return False
    return lowered in FORBIDDEN_BASENAMES or lowered.startswith(".orca")


def remove_forbidden_entries(root):
    removed = []
    for current, dirs, files in os.walk(root, topdown=False):
        current_path = Path(current)
        for name in files:
            if is_forbidden_entry_name(name):
                target = current_path / name
                target.unlink(missing_ok=True)
                removed.append(str(target.relative_to(root)))
        for name in dirs:
            if is_forbidden_entry_name(name):
                target = current_path / name
                if target.is_symlink():
                    target.unlink()
                else:
                    shutil.rmtree(target)
                removed.append(str(target.relative_to(root)))
    if removed:
        print(f"[package] Removed {len(removed)} forbidden upstream entry/entries: {removed[:10]}")


def verify_isolated_package_and_bundles(package, native_app, out_dir):
    # Guardrail 1A: inspect every filesystem entry (including symlinks) in the staged package.
    violations = []
    file_count = 0
    for current, dirs, files in os.walk(package, followlinks=False):
        current_path = Path(current)
        for name in (*dirs, *files):
            file_count += 1
            if is_forbidden_entry_name(name):
                violations.append(f"package entry: {(current_path / name).relative_to(package)}")

    # Guardrail 1B: inspect entries inside resources/app.asar header.
    asar_path = native_app / "resources" / "app.asar"
    if asar_path.is_file():
        output = subprocess.check_output(
            [
                "node",
                "-e",
                (
                    "const asar = require('@electron/asar'); "
                    "for (const p of asar.listPackage(process.argv[1], {})) console.log(p);"
                ),
                str(asar_path),
            ],
            cwd=str(HERE),
            text=True,
        )
        for raw_entry in output.splitlines():
            entry = raw_entry.lstrip("/\\")
            if not entry:
                continue
            for part in Path(entry).parts:
                if is_forbidden_entry_name(part):
                    violations.append(f"app.asar entry: {entry}")
                    break

    # Guardrail 1C: scan compiled out/{main,preload,renderer,cli,shared} bundles for forbidden literals.
    cli_entry = out_dir / "cli" / "index.js"
    if not cli_entry.is_file() or cli_entry.stat().st_size == 0:
        raise RuntimeError(f"[guardrail-1] FAIL: missing or empty compiled CLI entry: {cli_entry}")
    scanned_files = 0
    code_suffixes = {".js", ".mjs", ".cjs", ".html", ".css"}
    for subdir in ("main", "preload", "renderer", "cli", "shared", "orcad", "web"):
        target_dir = out_dir / subdir
        if not target_dir.is_dir():
            continue
        for current, _, files in os.walk(target_dir):
            current_path = Path(current)
            for name in files:
                path = current_path / name
                if path.suffix not in code_suffixes:
                    continue
                scanned_files += 1
                text = path.read_text(encoding="utf-8", errors="ignore")
                for label, pattern in FORBIDDEN_LITERAL_PATTERNS:
                    match = pattern.search(text)
                    if match:
                        rel = path.relative_to(out_dir)
                        start = max(0, match.start() - 30)
                        end = min(len(text), match.end() + 30)
                        snippet = text[start:end].replace("\n", " ")
                        violations.append(f"bundle {rel} [{label}]: ...{snippet}...")

    if violations:
        details = "\n  - ".join(violations[:40])
        suffix = f"\n  ... and {len(violations) - 40} more" if len(violations) > 40 else ""
        raise RuntimeError(f"[guardrail-1] FAIL ({len(violations)} violation(s)):\n  - {details}{suffix}")
    print(
        f"[guardrail-1] PASS: checked {file_count} staged package entries, app.asar header, "
        f"and {scanned_files} compiled bundle files across out/{{main,preload,renderer,cli,shared,orcad,web}}."
    )


def stage_engine(engine, distribution, jdk, system):
    with ZipFile(distribution) as archive:
        archive.extractall(engine)
    make_runtime(engine / "runtime", jdk, system)
    prepare_launcher(engine, (("workspace-cli.jar", CLI),))
    (engine / "dyontop").chmod(0o755)

    sample = engine / "starter"
    sample.mkdir()
    with ZipFile(next((engine / "lib").glob("dy-ontop-studio-*.jar"))) as studio:
        prefix = "dyontop/studio/maintenance/"
        for filename in ("maintenance.ttl", "equipment.facts.ttl", "Site installation.pdf", "Service handover.docx"):
            (sample / filename).write_bytes(studio.read(prefix + filename))
    sources = {"ontology": "maintenance.ttl", "data": [
        "equipment.facts.ttl", "Site installation.pdf", "Service handover.docx"
    ]}
    java = engine / "runtime/bin" / ("java.exe" if system == "Windows" else "java")
    command = [
        str(java), f"-Ddyontop.home={engine}",
        f"-Dlogback.configurationFile={engine / 'log/logback.xml'}", "-jar",
        str(engine / "workspace-cli.jar"), "workspace",
    ]
    reviewed = "maintenance-relationships.ttl"
    shutil.copy2(HERE / reviewed, sample)
    for name, data in (("Maintenance.zip", sources["data"]),
                       ("Maintenance graph.zip", [*sources["data"], reviewed])):
        result = subprocess.run(command + [
            "import", "--import-dir", str(sample),
            "--sources", json.dumps({"ontology": sources["ontology"], "data": data}), "--save-as", name,
        ], encoding="utf-8", stdout=subprocess.PIPE)
        if result.returncode or not (sample / name).is_file():
            raise RuntimeError(f"The bundled workspace import did not create {name}.\n{result.stdout}")
    (sample / "maintenance.rq").write_text(
        "SELECT ?item ?type WHERE { ?item a ?type } LIMIT 25\n", encoding="utf-8")
    (sample / "dyontop.json").write_text(json.dumps({
        "schemaVersion": 1, "workspace": "Maintenance graph.zip", "files": {"query": "maintenance.rq"}
    }, indent=2) + "\n", encoding="utf-8")


def stage_desktop(package, upstream_asset, native_app, version):
    upstream_launcher = native_app / "orca-ide"
    upstream_launcher.rename(native_app / "dyontop-studio")
    desktop = package / "usr/share/applications" / f"{LINUX_DESKTOP_ID}.desktop"
    desktop.parent.mkdir(parents=True)
    desktop.write_text(
        "[Desktop Entry]\nName=Dynamic Ontop Studio\n"
        "Exec=/opt/dyontop-studio/dyontop-studio\nIcon=dyontop-studio\n"
        f"Terminal=false\nType=Application\nStartupWMClass={LINUX_DESKTOP_ID}\n"
        "Categories=Development;IDE;\n",
        encoding="utf-8"
    )
    icon = package / "usr/share/icons/hicolor/256x256/apps/dyontop-studio.png"
    icon.parent.mkdir(parents=True)
    shutil.copy2(DESKTOP_SOURCES / "studio-icon.png", icon)

    dependencies = subprocess.check_output(["dpkg-deb", "-f", str(upstream_asset), "Depends"], text=True).strip()
    metadata = package / "DEBIAN"
    metadata.mkdir()
    (metadata / "control").write_text(
        f"Package: dyontop-studio\nVersion: {version}\nArchitecture: amd64\n"
        f"Depends: {dependencies}\n"
        "Replaces: dyontop-studio-orca\n"
        "Conflicts: dyontop-studio-orca\n"
        "Maintainer: Dynamic Ontop contributors\n"
        "Section: devel\nPriority: optional\n"
        "Homepage: https://github.com/VKG-Is-All-You-Need/dy-ontop\n"
        "Description: Dynamic Ontop Studio desktop workbench and Ontop virtual knowledge graph engine\n",
        encoding="utf-8"
    )
    # Installed files can be read by every account, including Electron's sandbox.
    for root, _, files in os.walk(package):
        os.chmod(root, 0o755)
        for name in files:
            path = Path(root) / name
            if path.is_symlink():
                continue
            mode = path.stat().st_mode
            path.chmod(0o755 if mode & 0o111 else 0o644)
    (native_app / "chrome-sandbox").chmod(0o4755)


def build_windows_launchers(work, destination, source, version):
    app_icon(work, "Windows")
    compiler = shutil.which("cl.exe")
    if not compiler:
        raise RuntimeError("Start Windows packaging in the MSVC developer environment.")
    msvc_bin = Path(compiler).parent
    subprocess.run(["rc.exe", "/nologo", "/fo", "launcher.res", str(HERE / "windows-launcher.rc")],
                   cwd=work, check=True)
    subprocess.run([compiler, "/nologo", "/O2", "/MT", str(HERE / "windows-launcher.c"),
                    "launcher.res", "/link", "/SUBSYSTEM:WINDOWS", "user32.lib",
                    f"/OUT:{destination / 'Dynamic Ontop Studio.exe'}"], cwd=work, check=True)
    crate = source / "native/windows-cli-launcher"
    cargo_target = work / "cargo"
    subprocess.run(["cargo", "build", "--locked", "--release", "--bin", "dyontop-studio-cli",
                    "--target", "x86_64-pc-windows-msvc", "--target-dir", str(cargo_target)],
                   cwd=crate, env={**os.environ, "PATH": str(msvc_bin) + os.pathsep + os.environ["PATH"],
                                   "ORCA_LAUNCHER_VERSION": version.replace("~", "-"),
                                   "ORCA_LAUNCHER_ICON": str(work / "studio.ico")}, check=True)
    bin_dir = destination / "runtime/resources/bin"
    bin_dir.mkdir(parents=True, exist_ok=True)
    for stale in ("orca.exe", "orca.cmd"):
        (bin_dir / stale).unlink(missing_ok=True)
    shutil.copy2(cargo_target / "x86_64-pc-windows-msvc" / "release" / "dyontop-studio-cli.exe",
                 bin_dir / "dyontop-studio-cli.exe")


def extract_desktop(work, asset, system, seven_zip):
    package = work / "package"
    if system == "Linux":
        upstream_files = work / "upstream"
        subprocess.run(["dpkg-deb", "-x", str(asset), str(upstream_files)], check=True)
        native_app = package / "opt/dyontop-studio"
        native_app.parent.mkdir(parents=True)
        shutil.move(upstream_files / "opt/Orca", native_app)
    else:
        executable = str(seven_zip or shutil.which("7z") or shutil.which("7zz")
                         or r"C:\Program Files\7-Zip\7z.exe")
        payload = "$PLUGINSDIR/app-64.7z"
        subprocess.run([executable, "e", str(asset), payload, f"-o{work}", "-y"], check=True)
        native_app = package / "Dynamic Ontop Studio" / "runtime"
        subprocess.run([executable, "x", str(work / "app-64.7z"), f"-o{native_app}", "-y"], check=True)
    return package, native_app


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--orca-asset", "--orca-deb", dest="orca_asset", required=True, type=Path)
    parser.add_argument("--seven-zip", type=Path, help="7-Zip executable to unpack the upstream Windows installer")
    parser.add_argument("--source", required=True, type=Path, help="Patched desktop shell source with built main, preload, renderer, and cli")
    parser.add_argument("--distribution", required=True, type=Path)
    parser.add_argument("--jdk", required=True, type=Path)
    parser.add_argument("--version", required=True, help="Debian package version, e.g. 0.1.0~preview.17")
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()

    upstream = json.loads((HERE / "upstream.json").read_text())
    system = platform.system()
    target, _, _ = native_platform()
    if target not in upstream["assets"]:
        parser.error(f"The desktop package has no pinned asset for {target}.")
    commit = subprocess.check_output(["git", "-C", str(args.source), "rev-parse", "HEAD"], text=True).strip()
    if commit != upstream["commit"]:
        parser.error("The source checkout must be at the pinned upstream commit.")
    subprocess.run(["git", "-C", str(args.source), "apply", "--reverse", "--check",
                    str(HERE / "upstream-orca.patch")], check=True)
    hasher = hashlib.sha256()
    with args.orca_asset.open("rb") as archive:
        for chunk in iter(lambda: archive.read(1024 * 1024), b""):
            hasher.update(chunk)
    digest = hasher.hexdigest()
    if digest != upstream["assets"][target]["sha256"]:
        parser.error("The upstream desktop package does not match its pinned SHA-256.")

    args.output.resolve().parent.mkdir(parents=True, exist_ok=True)
    with TemporaryDirectory(prefix="dyontop-desktop-") as directory:
        work = Path(directory)
        package, native_app = extract_desktop(work, args.orca_asset, system, args.seven_zip)
        resources = native_app / "resources"
        (resources / "app-update.yml").unlink(missing_ok=True)
        shutil.copy2(args.source / "LICENSE", native_app / "LICENSE.orca.txt")
        for dependency in ("@dagrejs/dagre", "@tanstack/react-table", "@xyflow/react"):
            dep_dir = args.source / "node_modules" / dependency
            license_file = next((dep_dir / name for name in ("LICENSE", "LICENSE.md") if (dep_dir / name).is_file()), None)
            if license_file is None:
                raise FileNotFoundError(f"Missing LICENSE or LICENSE.md in {dep_dir}")
            slug = dependency.lstrip("@").replace("/", "-")
            shutil.copy2(license_file, native_app / f"LICENSE.{slug}.txt")
        pack = ["node", str(HERE / "pack-app.mjs"), str(resources), str((args.source / "out").resolve()),
                upstream["tag"].removeprefix("v")]
        if system == "Linux":
            pack.append(f"{LINUX_DESKTOP_ID}.desktop")
        subprocess.run(pack, check=True)
        stage_engine(resources / "dyontop-engine", args.distribution, args.jdk, system)
        if system == "Linux":
            stage_desktop(package, args.orca_asset, native_app, args.version)
            remove_forbidden_entries(native_app)
            verify_isolated_package_and_bundles(package, native_app, (args.source / "out").resolve())
            subprocess.run(["dpkg-deb", "--root-owner-group", "-Zgzip", "-z1", "--build",
                            str(package), str(args.output.resolve())], check=True)
        else:
            if args.output.suffix != ".zip":
                parser.error("Use a .zip output for the Windows portable package.")
            application = native_app.parent
            build_windows_launchers(work, application, args.source.resolve(), args.version)
            runtime = native_app / "Dynamic Ontop Studio.exe"
            subprocess.run(["node", str(HERE / "brand-windows.mjs"),
                            str(native_app / "Orca.exe"), str(application / runtime.name), str(runtime)], check=True)
            (native_app / "Orca.exe").unlink()
            remove_forbidden_entries(native_app)
            verify_isolated_package_and_bundles(package, native_app, (args.source / "out").resolve())
            shutil.make_archive(str(args.output.resolve().with_suffix("")), "zip", package, application.name)


if __name__ == "__main__":
    main()
