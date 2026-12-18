"""Build a native Studio launcher, bundled Java runtime and offline examples."""

import argparse
import hashlib
import io
import os
from pathlib import Path
import platform
import shutil
import struct
import subprocess
import tarfile
from tempfile import TemporaryDirectory
from urllib.request import urlopen
from zipfile import ZipFile


NAME = "Dy-Ontop Studio"
MAIN = "it.unibz.inf.ontop.studio.StudioDesktop"
PG_VERSION = "14.25.0"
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


def prepare_launcher(app):
    jars = " ".join(path.relative_to(app).as_posix() for path in sorted((app / "lib").glob("*.jar")))
    manifest = manifest_line("Manifest-Version", "1.0") + manifest_line("Main-Class", MAIN) + manifest_line("Class-Path", jars)
    with ZipFile(app / "desktop.jar", "w") as launcher:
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


def package(args):
    system = platform.system()
    target, postgres, expected = native_platform()
    output = args.output.resolve()
    output.mkdir(parents=True, exist_ok=True)
    with TemporaryDirectory(prefix="studio-desktop-", dir=output.parent) as temp:
        work = Path(temp)
        app = work / "inputs"
        with ZipFile(args.archive) as distribution:
            distribution.extractall(app)
            if system != "Windows":
                for entry in distribution.infolist():
                    if entry.external_attr >> 16 & 0o111:
                        (app / entry.filename).chmod(0o755)
        install_postgres(app / "postgres", postgres, expected, args.postgres_archive)
        shutil.copy2(Path(__file__).with_name("studio-icon.png"), app / "studio-icon.png")
        prepare_launcher(app)
        runtime = work / "runtime"
        make_runtime(runtime, args.java_home, system)
        images = work / "images"
        images.mkdir()
        icon = app_icon(work, system)
        version = args.version
        if system == "Darwin" and version.split(".", 1)[0] == "0":
            # macOS requires a positive first component in CFBundleVersion.
            version = "1" + version[1:]
        options = [args.jpackage, "--name", NAME, "--app-version", version, "--vendor", "Dy-Ontop",
                   "--description", "Dynamic ontology workbench", "--icon", str(icon)]
        subprocess.run(options + ["--type", "app-image", "--input", str(app), "--main-jar", "desktop.jar",
                                  "--runtime-image", str(runtime), "--dest", str(images),
                                  "--java-options", "-Xms64m", "--java-options", "-Xmx768m"], check=True)
        base = output / f"dyontop-studio-{target}"
        image = images / (NAME + ".app" if system == "Darwin" else NAME)
        if system == "Darwin":
            subprocess.run(["ditto", "-c", "-k", "--keepParent", str(image), str(base.with_suffix(".zip"))], check=True)
        elif system == "Windows":
            shutil.make_archive(str(base), "zip", images, image.name)
            if args.installer:
                setup = work / "setup"
                setup.mkdir()
                subprocess.run([args.jpackage, "--name", NAME, "--app-version", args.version, "--vendor", "Dy-Ontop",
                                "--type", "msi", "--app-image", str(image), "--dest", str(setup),
                                          "--win-per-user-install", "--win-dir-chooser", "--win-menu", "--win-shortcut",
                                          "--win-upgrade-uuid", "39bceb91-fd0a-4f50-b9cd-57bf86b119c0"], check=True)
                installer, = setup.glob("*.msi")
                shutil.move(installer, base.with_suffix(".msi"))
        else:
            shutil.make_archive(str(base), "gztar", images, image.name)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("archive", type=Path)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--version", default="0.1.5")
    parser.add_argument("--java-home", default=os.environ.get("JAVA_HOME", ""))
    parser.add_argument("--jpackage", default="jpackage")
    parser.add_argument("--postgres-archive", type=Path)
    parser.add_argument("--installer", action="store_true")
    arguments = parser.parse_args()
    if not arguments.java_home:
        parser.error("Set JAVA_HOME to a JDK for desktop packaging")
    package(arguments)
