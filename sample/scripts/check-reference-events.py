#!/usr/bin/env python3
"""Run the sample smoke tests or an opt-in client soak against both local TLS servers."""
import argparse
from contextlib import contextmanager, ExitStack
import json
import os
import socket
import ssl
import subprocess
import tempfile
import time
import urllib.error
import urllib.request
from pathlib import Path

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--soak-seconds", type=int, help="alternate ECHO and REFERENCE for at least this long")
seconds = parser.parse_args().soak_seconds
if seconds is not None and seconds < 1:
    parser.error("--soak-seconds must be positive")

repo = Path(__file__).resolve().parents[2]
local = repo / "reference-server/.local"
ca = local / "ca.pem"
if not ca.is_file():
    raise SystemExit("Run sh reference-server/scripts/setup-local-tls.sh first")
java_home = os.environ.get("JAVA_HOME")
if not java_home:
    raise SystemExit("Set JAVA_HOME to the documented JDK 17 installation")
server = repo / "reference-server/build/install/rvsdk-reference-server/bin/rvsdk-reference-server"
if not server.is_file():
    raise SystemExit("Run ./gradlew -p reference-server installDist first")

@contextmanager
def start_server(mode, temporary, capture_ms):
    with socket.socket() as reserved:
        reserved.bind(("127.0.0.1", 0))
        port = reserved.getsockname()[1]
    env = dict(os.environ, RVSDK_MODE=mode, RVSDK_PORT=str(port), RVSDK_CAPTURE_MS=str(capture_ms),
               RVSDK_HOST="127.0.0.1", RVSDK_KEYSTORE=str(local / "server.p12"),
               RVSDK_DELAY_MS="0", RVSDK_DISCONNECT_AFTER_FRAMES="0")
    if seconds is not None:
        env["JAVA_OPTS"] = "-Xmx128m -XX:ActiveProcessorCount=2"
    context = ssl.create_default_context(cafile=str(ca))

    def health():
        with urllib.request.urlopen(f"https://localhost:{port}/health", context=context, timeout=3) as response:
            return json.load(response)

    with (temporary / (mode + ".log")).open("w+") as log:
        process = subprocess.Popen([str(server)], cwd=repo / "reference-server", env=env,
                                   stdout=log, stderr=subprocess.STDOUT)
        try:
            deadline = time.monotonic() + 20
            while True:
                if process.poll() is not None:
                    log.seek(0)
                    raise RuntimeError("Server exited: " + log.read())
                try:
                    if health()["mode"] != mode:
                        raise RuntimeError("Unexpected reference server mode")
                    break
                except (urllib.error.URLError, TimeoutError):
                    if time.monotonic() >= deadline:
                        raise
                    time.sleep(0.1)
            yield f"wss://localhost:{port}/voice", health
        finally:
            process.terminate()
            try:
                process.wait(timeout=8)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait(timeout=3)


def run_soak(servers, classpath, fixture, truststore):
    command = [str(Path(java_home) / "bin/java"), "-Xmx128m", "-cp", classpath,
               "ir.hfathi.realtime_voice_sdk.ReferenceSoak", servers[0][0], servers[1][0],
               str(fixture), str(truststore), str(seconds)]
    start = time.monotonic()
    with subprocess.Popen(command, cwd=repo) as client:
        try:
            while True:
                remaining = seconds + 120 - (time.monotonic() - start)
                if remaining <= 0:
                    raise TimeoutError("Soak exceeded its deadline")
                try:
                    client.wait(timeout=min(60, remaining))
                except subprocess.TimeoutExpired:
                    for _, health in servers:
                        print(f"health seconds={int(time.monotonic() - start)} {json.dumps(health())}", flush=True)
                else:
                    break
        finally:
            if client.poll() is None:
                client.kill()
    for _, health in servers:
        result = health()
        print(json.dumps(result), flush=True)
        if result["active"] or result["errors"] or not result["sentFrames"]:
            raise RuntimeError("Unclean reference server after soak")
        segments, partial = divmod(result["receivedFrames"], 100)
        pcm_size = 64_000 if result["mode"] == "ECHO" else fixture.stat().st_size
        if partial or result["sentFrames"] != segments * ((pcm_size + 639) // 640 + 1):
            raise RuntimeError("Incomplete input or output segment on the reference server")
    if client.returncode:
        raise RuntimeError(f"Soak exited with status {client.returncode}")


with tempfile.TemporaryDirectory(prefix="sample-check-", dir=local) as temporary:
    temporary = Path(temporary)
    truststore = temporary / "trust.p12"
    subprocess.run([str(Path(java_home) / "bin/keytool"), "-importcert", "-noprompt",
                    "-alias", "rvsdk-local", "-file", str(ca), "-keystore", str(truststore),
                    "-storetype", "PKCS12", "-storepass", "changeit"], check=True)
    fixture = repo / "reference-server/fixtures/hello.pcm"
    gradle = [str(repo / "gradlew"), "--console=plain", "--max-workers=2", f"-PrvsdkSmokeTrustStore={truststore}"]
    if seconds is None:
        for mode in ("ECHO", "REFERENCE"):
            expected = temporary / "expected.pcm"
            expected.write_bytes(bytes(640) if mode == "ECHO" else fixture.read_bytes())
            with start_server(mode, temporary, 20) as (endpoint, _):
                subprocess.run(gradle + [":sample:verifyReferenceServer", f"-PrvsdkSmokeEndpoint={endpoint}",
                                         f"-PrvsdkSmokePcm={expected}"], cwd=repo, check=True, timeout=180)
                print(f"{mode}: verified sample events and PCM; TLS/hostname checks enabled", flush=True)
    else:
        subprocess.run(gradle + [":sample:prepareReferenceSoak", "--quiet"], cwd=repo, check=True, timeout=600)
        classpath = (repo / "sample/build/soak/classpath.txt").read_text()
        with ExitStack() as stack:
            servers = [stack.enter_context(start_server(mode, temporary, 2000)) for mode in ("ECHO", "REFERENCE")]
            run_soak(servers, classpath, fixture, truststore)
