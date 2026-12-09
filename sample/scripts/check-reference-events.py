#!/usr/bin/env python3
"""Run the sample controller + real SDK against both local verified-TLS server modes."""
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

with tempfile.TemporaryDirectory(prefix="sample-check-", dir=local) as temporary:
    temporary = Path(temporary)
    truststore = temporary / "trust.p12"
    subprocess.run([str(Path(java_home) / "bin/keytool"), "-importcert", "-noprompt",
                    "-alias", "rvsdk-local", "-file", str(ca), "-keystore", str(truststore),
                    "-storetype", "PKCS12", "-storepass", "changeit"], check=True)
    context = ssl.create_default_context(cafile=str(ca))
    for mode in ("ECHO", "REFERENCE"):
        with socket.socket() as reserved:
            reserved.bind(("127.0.0.1", 0))
            port = reserved.getsockname()[1]
        expected = temporary / "expected.pcm"
        expected.write_bytes(bytes(640) if mode == "ECHO" else (repo / "reference-server/fixtures/hello.pcm").read_bytes())
        env = dict(os.environ, RVSDK_MODE=mode, RVSDK_PORT=str(port), RVSDK_CAPTURE_MS="20",
                   RVSDK_HOST="127.0.0.1", RVSDK_KEYSTORE=str(local / "server.p12"),
                   RVSDK_DELAY_MS="0", RVSDK_DISCONNECT_AFTER_FRAMES="0")
        with (temporary / (mode + ".log")).open("w+") as log:
            process = subprocess.Popen([str(server)], cwd=repo / "reference-server", env=env,
                                       stdout=log, stderr=subprocess.STDOUT)
            try:
                deadline = time.monotonic() + 15
                while True:
                    if process.poll() is not None:
                        log.seek(0)
                        raise RuntimeError("Server exited: " + log.read())
                    try:
                        with urllib.request.urlopen(f"https://localhost:{port}/health", context=context, timeout=1) as response:
                            assert json.load(response)["mode"] == mode
                        break
                    except (urllib.error.URLError, TimeoutError):
                        if time.monotonic() >= deadline:
                            raise
                        time.sleep(0.1)
                subprocess.run([str(repo / "gradlew"), ":sample:verifyReferenceServer", "--console=plain",
                                "--max-workers=2", f"-PrvsdkSmokeEndpoint=wss://localhost:{port}/voice",
                                f"-PrvsdkSmokePcm={expected}", f"-PrvsdkSmokeTrustStore={truststore}"],
                               cwd=repo, check=True, timeout=180)
                print(f"{mode}: verified sample events and PCM; TLS/hostname checks enabled", flush=True)
            finally:
                process.terminate()
                try:
                    process.wait(timeout=8)
                except subprocess.TimeoutExpired:
                    process.kill()
                    process.wait(timeout=3)
