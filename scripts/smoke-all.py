#!/usr/bin/env python3
"""Install and smoke-test every JAR in gradle/targets.properties.

The test installs the real loader, puts the mod JAR and its declared Fabric API
dependency in mods/, starts a dedicated server, waits for the mod's readiness
line, sends stop, and requires a clean exit.

Readiness is the mod's own line, ``Loaded offline-utils``. If a row does not
print it, the script still recognises the vanilla ``Done (`` line as the
fallback signal to send ``stop``; the run only passes when the mod line was
seen, the server stopped, and the world was saved.
"""

import argparse
import json
import os
import re
import select
import shutil
import subprocess
import sys
import time
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
DEFAULT_JAVA = {
    21: "/usr/lib/jvm/java-21-openjdk",
    25: "/usr/lib/jvm/java-25-openjdk",
}
# The mod's readiness line, logged by OfflineUtils on both loaders.
STARTUP = "Loaded offline-utils"
# Fallback readiness when the mod line is not printed.
VANILLA_READY = "Done ("
FABRIC_INSTALLER_URL = "https://meta.fabricmc.net/v2/versions/installer"


def load_properties(path):
    values = {}
    with open(path) as handle:
        for raw in handle:
            line = raw.strip()
            if not line or line.startswith("#"):
                continue
            key, _, value = line.partition("=")
            values[key] = value
    return values


def load_targets():
    values = load_properties(ROOT / "gradle/targets.properties")
    targets = []
    for target_id in values["targets"].split(","):
        target_id = target_id.strip()
        if not target_id:
            continue
        target = {"id": target_id}
        for field in ("loader", "minecraft", "java", "loaderVersion", "apiVersion", "neoVersion"):
            target[field] = values.get(f"{target_id}.{field}")
        targets.append(target)
    return targets


def java_env(java_home):
    env = os.environ.copy()
    env["JAVA_HOME"] = java_home
    env["PATH"] = os.path.join(java_home, "bin") + os.pathsep + env["PATH"]
    return env


def download(url, destination):
    destination = Path(destination)
    if destination.exists():
        return destination
    destination.parent.mkdir(parents=True, exist_ok=True)
    print(f"  downloading {url}", flush=True)
    with urllib.request.urlopen(url, timeout=120) as response, open(destination, "wb") as handle:
        shutil.copyfileobj(response, handle)
    return destination


def run_install(command, env, log):
    log = Path(log)
    with open(log, "ab") as handle:
        return subprocess.run(
            command, env=env, cwd=log.parent,
            stdout=handle, stderr=subprocess.STDOUT, timeout=900,
        ).returncode


def fabric_installer(cache):
    if not (cache / "fabric-installer.jar").exists():
        with urllib.request.urlopen(FABRIC_INSTALLER_URL, timeout=60) as response:
            versions = json.load(response)
        url = next(item["url"] for item in versions if item.get("stable"))
        download(url, cache / "fabric-installer.jar")
    return cache / "fabric-installer.jar"


def fabric_api_jar(cache, version):
    filename = f"fabric-api-{version}.jar"
    return download(
        f"https://maven.fabricmc.net/net/fabricmc/fabric-api/fabric-api/{version}/{filename}",
        cache / filename,
    )


def install_fabric(target, directory, env, cache):
    launch = directory / "fabric-server-launch.jar"
    if not launch.exists():
        log = cache / f"{target['id']}-install.log"
        command = [
            "java", "-jar", str(fabric_installer(cache)), "server",
            "-dir", str(directory),
            "-mcversion", target["minecraft"],
            "-loader", target["loaderVersion"],
            "-downloadMinecraft",
        ]
        code = run_install(command, env, log)
        if code != 0:
            raise RuntimeError(f"Fabric installer failed with {code}; see {log}")
    mods = directory / "mods"
    mods.mkdir(exist_ok=True)
    for old in mods.glob("*.jar"):
        old.unlink()
    shutil.copy(jar_path(target), mods)
    shutil.copy(fabric_api_jar(cache, target["apiVersion"]), mods)
    return [
        "java", "-Xmx2G", "-Doffline-utils.verify-mixins=true",
        "-jar", "fabric-server-launch.jar", "nogui",
    ]


def install_neoforge(target, directory, env, cache):
    installer = directory / "installer.jar"
    if not installer.exists():
        url = (
            "https://maven.neoforged.net/releases/net/neoforged/neoforge/"
            f"{target['neoVersion']}/neoforge-{target['neoVersion']}-installer.jar"
        )
        download(url, installer)
    if not (directory / "run.sh").exists():
        log = cache / f"{target['id']}-install.log"
        code = run_install(["java", "-jar", str(installer), "--installServer", str(directory)], env, log)
        if code != 0:
            raise RuntimeError(f"NeoForge installer failed with {code}; see {log}")
    mods = directory / "mods"
    mods.mkdir(exist_ok=True)
    for old in mods.glob("*.jar"):
        old.unlink()
    shutil.copy(jar_path(target), mods)
    (directory / "user_jvm_args.txt").write_text(
        "-Xmx2G\n-Doffline-utils.verify-mixins=true\n"
    )
    return ["sh", "run.sh", "nogui"]


def jar_path(target):
    properties = load_properties(ROOT / "gradle.properties")
    artifact = properties["mod_artifact"]
    version = properties["mod_version"]
    loader = target["loader"]
    path = (
        ROOT / loader / "targets" / target["id"] / "build" / "libs"
        / f"{artifact}-{loader}-{version}+mc{target['minecraft']}.jar"
    )
    if not path.exists():
        raise RuntimeError(f"missing {path}; run ./gradlew clean build first")
    return path


def run_server(target, directory, command, env, port, timeout):
    process = subprocess.Popen(
        command, cwd=directory, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
        stdin=subprocess.PIPE, text=True, bufsize=1, env=env,
    )
    started = time.time()
    loaded = done = stopping = saved = False
    attempts = 0
    next_stop = None
    lines = []
    while time.time() - started < timeout:
        readable, _, _ = select.select([process.stdout], [], [], 0.5)
        if readable:
            line = process.stdout.readline()
            if not line:
                break
            clean = re.sub(r"\x1b\[[0-9;]*m", "", line)
            lines.append(clean)
            if STARTUP in clean:
                loaded = True
            if VANILLA_READY in clean:
                done = True
            if "Stopping the server" in clean:
                stopping = True
            if "Saving worlds" in clean or "Saving players" in clean:
                saved = True
            # The mod line is the readiness signal; the vanilla line is the fallback.
            # The console dispatcher drops a command that arrives in the same instant
            # as "Done (", so wait a moment before the first stop and retry.
            if (loaded or done) and next_stop is None:
                next_stop = time.time() + 2.0
        now = time.time()
        if next_stop is not None and not stopping and attempts < 3 and now >= next_stop:
            process.stdin.write("stop\n")
            process.stdin.flush()
            attempts += 1
            next_stop = now + 20.0
        if process.poll() is not None:
            break
    if process.poll() is None:
        process.terminate()
    try:
        process.wait(timeout=60)
    except subprocess.TimeoutExpired:
        process.kill()
        process.wait()
    return loaded and stopping and saved and process.returncode == 0, lines, process.returncode


def write_server_files(directory, port):
    (directory / "eula.txt").write_text("eula=true\n")
    (directory / "server.properties").write_text(
        "online-mode=false\n"
        f"server-port={port}\n"
        "server-ip=127.0.0.1\n"
        "white-list=false\n"
        "max-players=2\n"
        "motd=offline-utils smoke test\n"
        "level-type=flat\n"
        "level-name=world\n"
        "view-distance=4\n"
        "simulation-distance=4\n"
        "sync-chunk-writes=false\n"
        "enable-command-block=false\n"
        "spawn-protection=0\n"
        "network-compression-threshold=-1\n"
    )


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("only", nargs="*", help="target ids to test; default is every row")
    parser.add_argument("--work-dir", default="/tmp/offline-utils-smoke")
    parser.add_argument("--java-21", default=DEFAULT_JAVA[21])
    parser.add_argument("--java-25", default=DEFAULT_JAVA[25])
    parser.add_argument("--port", type=int, default=25600)
    parser.add_argument("--timeout", type=int, default=300)
    args = parser.parse_args()

    java_homes = {21: args.java_21, 25: args.java_25}
    for version, home in java_homes.items():
        if not Path(home, "bin", "java").exists():
            parser.error(f"Java {version} not found at {home}")

    work = Path(args.work_dir)
    cache = work / "_cache"
    cache.mkdir(parents=True, exist_ok=True)

    selected = set(args.only)
    failures = 0
    for target in load_targets():
        if selected and target["id"] not in selected:
            continue
        directory = work / target["id"]
        directory.mkdir(parents=True, exist_ok=True)
        env = java_env(java_homes[int(target["java"])])
        print(f"=== {target['id']} ({target['loader']} {target['minecraft']})", flush=True)
        if target["loader"] == "fabric":
            command = install_fabric(target, directory, env, cache)
        else:
            command = install_neoforge(target, directory, env, cache)
        write_server_files(directory, args.port)
        ok, lines, code = run_server(
            target, directory, command, env, args.port, args.timeout
        )
        log = cache / f"{target['id']}-run.log"
        log.write_text("".join(lines))
        print(f"=== {target['id']}: {'PASS' if ok else 'FAIL'} exit={code} log={log}", flush=True)
        if not ok:
            failures += 1
            for line in lines[-40:]:
                print(line, end="")
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())
