"""Assemble the pinned Orca desktop and the existing Dynamic Ontop distribution."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import platform
import shutil
import subprocess
import sys
from tempfile import TemporaryDirectory
from zipfile import ZipFile


HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent / "desktop"))
from package import CLI, DESKTOP_SOURCES, app_icon, make_runtime, native_platform, prepare_launcher

LINUX_DESKTOP_ID = "io.github.vkgisallyouneed.DyOntopStudio"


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
    upstream_launcher.symlink_to("dyontop-studio")
    desktop = package / "usr/share/applications" / f"{LINUX_DESKTOP_ID}.desktop"
    desktop.parent.mkdir(parents=True)
    desktop.write_text(
        "[Desktop Entry]\nName=Dynamic Ontop Studio\n"
        "Exec=/opt/dyontop-studio-orca/dyontop-studio\nIcon=dyontop-studio-orca\n"
        f"Terminal=false\nType=Application\nStartupWMClass={LINUX_DESKTOP_ID}\n"
        "Categories=Development;IDE;\n",
        encoding="utf-8"
    )
    icon = package / "usr/share/icons/hicolor/256x256/apps/dyontop-studio-orca.png"
    icon.parent.mkdir(parents=True)
    shutil.copy2(DESKTOP_SOURCES / "studio-icon.png", icon)

    dependencies = subprocess.check_output(["dpkg-deb", "-f", str(upstream_asset), "Depends"], text=True).strip()
    metadata = package / "DEBIAN"
    metadata.mkdir()
    (metadata / "control").write_text(
        f"Package: dyontop-studio-orca\nVersion: {version}\nArchitecture: amd64\n"
        f"Depends: {dependencies}\n"
        "Maintainer: Dynamic Ontop contributors\n"
        "Section: devel\nPriority: optional\n"
        "Homepage: https://github.com/VKG-Is-All-You-Need/dy-ontop\n"
        "Description: Dynamic Ontop Studio with the Orca desktop and Ontop knowledge graph engine\n",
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
    subprocess.run(["cargo", "build", "--locked", "--release", "--bin", "orca",
                    "--target", "x86_64-pc-windows-msvc", "--target-dir", str(cargo_target)],
                   cwd=crate, env={**os.environ, "PATH": str(msvc_bin) + os.pathsep + os.environ["PATH"],
                                   "ORCA_LAUNCHER_VERSION": version.replace("~", "-"),
                                   "ORCA_LAUNCHER_ICON": str(work / "studio.ico")}, check=True)
    shutil.copy2(cargo_target / "x86_64-pc-windows-msvc" / "release" / "orca.exe",
                 destination / "runtime/resources/bin/orca.exe")


def extract_desktop(work, asset, system, seven_zip):
    package = work / "package"
    if system == "Linux":
        upstream_files = work / "upstream"
        subprocess.run(["dpkg-deb", "-x", str(asset), str(upstream_files)], check=True)
        native_app = package / "opt/dyontop-studio-orca"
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
    parser.add_argument("--source", required=True, type=Path, help="Patched Orca source with built main and renderer")
    parser.add_argument("--distribution", required=True, type=Path)
    parser.add_argument("--jdk", required=True, type=Path)
    parser.add_argument("--version", required=True, help="Debian package version, e.g. 0.1.0~preview.16")
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()

    upstream = json.loads((HERE / "upstream.json").read_text())
    system = platform.system()
    target, _, _ = native_platform()
    if target not in upstream["assets"]:
        parser.error(f"The Orca desktop package has no pinned asset for {target}.")
    commit = subprocess.check_output(["git", "-C", str(args.source), "rev-parse", "HEAD"], text=True).strip()
    if commit != upstream["commit"]:
        parser.error("The source checkout must be at the pinned Orca commit.")
    subprocess.run(["git", "-C", str(args.source), "apply", "--reverse", "--check",
                    str(HERE / "orca-desktop.patch")], check=True)
    with args.orca_asset.open("rb") as archive:
        digest = hashlib.file_digest(archive, "sha256").hexdigest()
    if digest != upstream["assets"][target]["sha256"]:
        parser.error("The upstream Orca package does not match its pinned SHA-256.")

    args.output.resolve().parent.mkdir(parents=True, exist_ok=True)
    with TemporaryDirectory(prefix="dyontop-orca-desktop-") as directory:
        work = Path(directory)
        package, native_app = extract_desktop(work, args.orca_asset, system, args.seven_zip)
        resources = native_app / "resources"
        (resources / "app-update.yml").unlink()
        shutil.copy2(args.source / "LICENSE", native_app / "LICENSE.orca.txt")
        for dependency in ("@dagrejs/dagre", "@xyflow/react"):
            license_file = args.source / "node_modules" / dependency / "LICENSE"
            shutil.copy2(license_file, native_app / f"LICENSE.{dependency.split('/')[0][1:]}.txt")
        pack = ["node", str(HERE / "pack-app.mjs"), str(resources), str((args.source / "out").resolve()),
                upstream["tag"].removeprefix("v")]
        if system == "Linux":
            pack.append(f"{LINUX_DESKTOP_ID}.desktop")
        subprocess.run(pack, check=True)
        stage_engine(resources / "dyontop-engine", args.distribution, args.jdk, system)
        if system == "Linux":
            stage_desktop(package, args.orca_asset, native_app, args.version)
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
            shutil.make_archive(str(args.output.resolve().with_suffix("")), "zip", package, application.name)


if __name__ == "__main__":
    main()
