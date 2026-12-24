"""Build a native Studio launcher, bundled Java runtime and offline examples."""

import argparse
import hashlib
import io
import os
from pathlib import Path
import platform
import re
import shutil
import struct
import subprocess
import tarfile
from tempfile import TemporaryDirectory
from urllib.request import urlopen
from zipfile import ZipFile


NAME = "Dy-Ontop Studio"
MAIN = "it.unibz.inf.ontop.studio.StudioDesktop"
CLI = "it.unibz.inf.ontop.studio.StudioAgentCli"
DESKTOP_SOURCES = Path(__file__).resolve().parent
PG_VERSION = "14.25.0"
RELEASE_TAG = "dyontop-studio-v0.1.0-preview.13"
CENTRAL = "https://repo.maven.apache.org/maven2/"
TARGETS = {
    ("Linux", "x64"): ("linux-x64", "linux-amd64",
                       "734a877438a5b50ef457e6bd628eb9ad5272a214c2b6050d9529fc2f2502a9fa"),
    ("Windows", "x64"): ("windows-x64", "windows-amd64",
                         "cfb75d9c3d02070ac435b6167e2fc8110fc11b9c63caa1187208b72ef8e1980b"),
    ("Darwin", "x64"): ("macos-x64", "darwin-amd64",
                        "15e88631a292a4578c30a8ec40812d1d716d73ac687fbe6a1f4b284745540787"),
    ("Darwin", "arm64"): ("macos-arm64", "darwin-arm64v8",
                         "936e4b3cc9f8a65ced1514d4c766a631f96163cffa9140a755888bfd26ea9e88"),
}


def native_platform():
    machine = platform.machine().lower()
    architecture = {"x86_64": "x64", "amd64": "x64", "arm64": "arm64", "aarch64": "arm64"}.get(machine)
    return TARGETS[(platform.system(), architecture)]


def install_postgres(destination, postgres, expected_sha256, supplied_archive):
    artifact = f"embedded-postgres-binaries-{postgres}"
    url = f"{CENTRAL}io/zonky/test/postgres/{artifact}/{PG_VERSION}/{artifact}-{PG_VERSION}.jar"
    if supplied_archive:
        archive = supplied_archive.read_bytes()
    else:
        print(f"Fetching PostgreSQL {PG_VERSION} for {postgres}", flush=True)
        with urlopen(url, timeout=60) as response:
            archive = response.read()
    if hashlib.sha256(archive).hexdigest() != expected_sha256:
        raise ValueError("The embedded PostgreSQL download did not pass its SHA-256 check")
    with ZipFile(io.BytesIO(archive)) as jar:
        binary = next(name for name in jar.namelist() if name.endswith(".txz"))
        with tarfile.open(fileobj=io.BytesIO(jar.read(binary)), mode="r:xz") as files:
            files.extractall(destination, filter="data")
    shutil.copy2(Path(__file__).with_name("PostgreSQL-COPYRIGHT.txt"), destination / "COPYRIGHT")


def manifest_line(key, value):
    raw = f"{key}: {value}".encode("ascii")
    lines = [raw[:70]]
    for index in range(70, len(raw), 69):
        lines.append(b" " + raw[index:index + 69])
    return b"\r\n".join(lines) + b"\r\n"


def prepare_launcher(app, entry_points=(("desktop.jar", MAIN), ("workspace-cli.jar", CLI))):
    jars = " ".join(path.relative_to(app).as_posix() for path in sorted((app / "lib").glob("*.jar")))
    for name, main in entry_points:
        manifest = manifest_line("Manifest-Version", "1.0") + manifest_line("Main-Class", main) + manifest_line("Class-Path", jars)
        with ZipFile(app / name, "w") as launcher:
            launcher.writestr("META-INF/MANIFEST.MF", manifest + b"\r\n")


def app_icon(directory, system):
    png = Path(__file__).with_name("studio-icon.png")
    data = png.read_bytes()
    if system == "Windows":
        file = directory / "studio.ico"
        file.write_bytes(struct.pack("<HHHBBBBHHII", 0, 1, 1, 0, 0, 0, 0, 1, 32, len(data), 22) + data)
    elif system == "Darwin":
        file = directory / "studio.icns"
        file.write_bytes(b"icns" + struct.pack(">I", len(data) + 16) + b"ic08" + struct.pack(">I", len(data) + 8) + data)
    else:
        file = png
    return file


def make_runtime(runtime, java_home, system):
    java_bin = Path(java_home) / "bin"
    jlink = java_bin / ("jlink.exe" if system == "Windows" else "jlink")
    modules = "java.se,jdk.httpserver,jdk.crypto.ec,jdk.unsupported,jdk.charsets,jdk.zipfs,jdk.management,jdk.localedata"
    subprocess.run([str(jlink), "--add-modules", modules, "--strip-debug", "--no-man-pages",
                    "--no-header-files", "--compress=2", "--output", str(runtime)], check=True)


def install_agent_runtime(destination, target):
    name = "node.exe" if platform.system() == "Windows" else "node"
    executable = shutil.which(name)
    if executable is None:
        raise ValueError("Node.js 22 or newer is required to assemble the bundled Agent runtime")
    node = Path(executable).resolve()
    architecture, version = subprocess.check_output([node, "-p", "process.arch + ' ' + process.version"],
                                                   text=True).split()
    match = re.fullmatch(r"v(\d+)\.\d+\.\d+", version)
    if match is None or int(match.group(1)) < 22 or architecture != target.rsplit("-", 1)[1]:
        raise ValueError(f"Use a native Node.js 22 or newer runtime for {target}")
    destination.mkdir(parents=True)
    shutil.copy2(node, destination / name)
    for license_file in (node.parent / "LICENSE", node.parent.parent / "LICENSE"):
        if license_file.is_file():
            shutil.copy2(license_file, destination / "LICENSE")
            break
    else:
        with urlopen(f"https://raw.githubusercontent.com/nodejs/node/{version}/LICENSE", timeout=30) as license_file:
            (destination / "LICENSE").write_bytes(license_file.read())


def build_uninstaller_actions(work):
    source = DESKTOP_SOURCES / "windows"
    build = work / "uninstaller"
    build.mkdir()
    for filename in ("uninstall.cpp", "uninstall.rc"):
        shutil.copy2(source / filename, build)
    catalog = DESKTOP_SOURCES.parents[3] / "studio/src/main/java/it/unibz/inf/ontop/studio/StudioDrivers.java"
    drivers = re.findall(r'"[^"\n]+/([a-zA-Z0-9_.-]+\.jar)",\s*"([0-9a-f]{64})",\s*(\d+)',
                         catalog.read_text(encoding="utf-8"))
    if not drivers:
        raise ValueError("Could not find the managed JDBC cache in the Studio driver catalog")
    entries = "\n".join(f'    {{L"{name}", "{digest}", {size}}},' for name, digest, size in drivers)
    (build / "driver-cache.inc").write_text(f"constexpr DriverCache driverCache[] = {{\n{entries}\n}};\n", encoding="ascii")
    vswhere = Path(os.environ["ProgramFiles(x86)"]) / "Microsoft Visual Studio/Installer/vswhere.exe"
    visual_studio = subprocess.check_output([str(vswhere), "-latest", "-products", "*", "-requires",
                                             "Microsoft.VisualStudio.Component.VC.Tools.x86.x64",
                                             "-property", "installationPath"], text=True).strip()
    if not visual_studio:
        raise ValueError("Install the Visual Studio C++ desktop build tools to build the Windows installer")
    vcvars = Path(visual_studio) / "VC/Auxiliary/Build/vcvars64.bat"
    (build / "compile.cmd").write_text(
        f'@echo off\ncall "{vcvars}" || exit /b 1\n'
        'rc.exe /nologo /fo uninstall.res uninstall.rc || exit /b 1\n'
        'cl.exe /nologo /O2 /MT /std:c++17 /utf-8 /LD uninstall.cpp uninstall.res /Fe:uninstall.dll '
        '/link msi.lib bcrypt.lib shell32.lib ole32.lib uuid.lib user32.lib advapi32.lib\n', encoding="utf-8")
    subprocess.run(["cmd.exe", "/d", "/c", "compile.cmd"], cwd=build, check=True)
    return build / "uninstall.dll"


def configure_uninstaller(installer, actions):
    script = DESKTOP_SOURCES / "windows/installer.ps1"
    subprocess.run(["powershell.exe", "-NoLogo", "-NoProfile", "-NonInteractive", "-File", str(script),
                    "-Installer", str(installer), "-Actions", str(actions)], check=True)


def release_version(tag):
    match = re.fullmatch(r"dyontop-studio-v(\d+)\.(\d+)\.(\d+)-preview\.(\d+)", tag)
    if not match:
        raise ValueError("Expected a Dynamic Ontop Studio preview tag")
    major, minor, patch, preview = map(int, match.groups())
    return f"{major}.{minor}.{patch * 1000 + preview}"


def stamp_image(file, tag, target, kind):
    file.write_text(f"tag={tag}\nplatform={target}\nkind={kind}\n", encoding="ascii")


def package(args):
    system = platform.system()
    target, postgres, expected = native_platform()
    output = args.output.resolve()
    output.mkdir(parents=True, exist_ok=True)
    with TemporaryDirectory(prefix="studio-desktop-", dir=output.parent) as temp:
        work = Path(temp)
        uninstall_actions = build_uninstaller_actions(work) if system == "Windows" and args.installer else None
        app = work / "inputs"
        with ZipFile(args.archive) as distribution:
            distribution.extractall(app)
            if system != "Windows":
                for entry in distribution.infolist():
                    if entry.external_attr >> 16 & 0o111:
                        (app / entry.filename).chmod(0o755)
        install_postgres(app / "postgres", postgres, expected, args.postgres_archive)
        install_agent_runtime(app / "lib" / "agent-runtime", target)
        stamp_image(app / "studio-release.properties", args.release_tag, target, "portable")
        shutil.copy2(Path(__file__).with_name("studio-icon.png"), app / "studio-icon.png")
        prepare_launcher(app)
        console = work / "cli-launcher.properties"
        console.write_text("main-jar=workspace-cli.jar\nmain-class=" + CLI + "\n"
                           + ("win-console=true\n" if system == "Windows" else ""), encoding="ascii")
        runtime = work / "runtime"
        make_runtime(runtime, args.java_home, system)
        images = work / "images"
        images.mkdir()
        icon = app_icon(work, system)
        native_version = args.version or release_version(args.release_tag)
        version = native_version
        if system == "Darwin" and version.split(".", 1)[0] == "0":
            # macOS requires a positive first component in CFBundleVersion.
            version = "1" + version[1:]
        options = [args.jpackage, "--name", NAME, "--app-version", version, "--vendor", "Dy-Ontop",
                   "--description", "Dynamic ontology workbench", "--icon", str(icon)]
        subprocess.run(options + ["--type", "app-image", "--input", str(app), "--main-jar", "desktop.jar",
                                  "--add-launcher", "dyontop=" + str(console),
                                  "--runtime-image", str(runtime), "--dest", str(images),
                                  "--java-options", "-Xms64m", "--java-options", "-Xmx768m"], check=True)
        base = output / f"dyontop-studio-{target}"
        image = images / (NAME + ".app" if system == "Darwin" else NAME)
        if system == "Darwin":
            subprocess.run(["ditto", "-c", "-k", "--keepParent", str(image), str(base.with_suffix(".zip"))], check=True)
        elif system == "Windows":
            if uninstall_actions:
                setup = work / "setup"
                setup.mkdir()
                marker = image / "app" / "studio-release.properties"
                stamp_image(marker, args.release_tag, target, "msi")
                try:
                    subprocess.run([args.jpackage, "--name", NAME, "--app-version", native_version, "--vendor", "Dy-Ontop",
                                    "--type", "msi", "--app-image", str(image), "--dest", str(setup),
                                    "--win-per-user-install", "--win-dir-chooser", "--win-menu", "--win-shortcut",
                                    "--win-upgrade-uuid", "39bceb91-fd0a-4f50-b9cd-57bf86b119c0"], check=True)
                finally:
                    stamp_image(marker, args.release_tag, target, "portable")
                installer, = setup.glob("*.msi")
                configure_uninstaller(installer, uninstall_actions)
                shutil.move(installer, base.with_suffix(".msi"))
            shutil.make_archive(str(base), "zip", images, image.name)
        else:
            shutil.make_archive(str(base), "gztar", images, image.name)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("archive", type=Path)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--version")
    parser.add_argument("--release-tag", default=RELEASE_TAG)
    parser.add_argument("--java-home", default=os.environ.get("JAVA_HOME", ""))
    parser.add_argument("--jpackage", default="jpackage")
    parser.add_argument("--postgres-archive", type=Path)
    parser.add_argument("--installer", action="store_true")
    arguments = parser.parse_args()
    if not arguments.java_home:
        parser.error("Set JAVA_HOME to a JDK for desktop packaging")
    package(arguments)
