#!/usr/bin/env python3
"""Exercise the SDK transport against the real local Netty engine with verified TLS."""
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
server = repo / "reference-server/build/install/rvsdk-reference-server/bin/rvsdk-reference-server"
java_home = os.environ.get("JAVA_HOME")
if not java_home or not server.is_file() or not (local / "ca.pem").is_file():
    raise SystemExit("Set JAVA_HOME, build reference-server installDist, and run its local TLS setup first")

with tempfile.TemporaryDirectory(prefix="reconnect-check-", dir=local) as temporary:
    temporary = Path(temporary)
    truststore = temporary / "trust.p12"
    subprocess.run([str(Path(java_home) / "bin/keytool"), "-importcert", "-noprompt",
                    "-alias", "rvsdk-local", "-file", str(local / "ca.pem"),
                    "-keystore", str(truststore), "-storetype", "PKCS12", "-storepass", "changeit"], check=True)
    context = ssl.create_default_context(cafile=str(local / "ca.pem"))
    with socket.socket() as reserved:
        reserved.bind(("127.0.0.1", 0))
        port = reserved.getsockname()[1]
    env = dict(os.environ, RVSDK_MODE="ECHO", RVSDK_PORT=str(port), RVSDK_HOST="127.0.0.1",
               RVSDK_CAPTURE_MS="20", RVSDK_DELAY_MS="0", RVSDK_DISCONNECT_AFTER_FRAMES="2",
               RVSDK_KEYSTORE=str(local / "server.p12"))
    with (temporary / "server.log").open("w+") as log:
        process = subprocess.Popen([str(server)], cwd=repo / "reference-server", env=env,
                                   stdout=log, stderr=subprocess.STDOUT)
        try:
            deadline = time.monotonic() + 20
            while True:
                if process.poll() is not None:
                    raise RuntimeError("Reference server exited during startup")
                try:
                    with urllib.request.urlopen(f"https://localhost:{port}/health", context=context, timeout=1) as response:
                        assert json.load(response)["mode"] == "ECHO"
                    break
                except (urllib.error.URLError, TimeoutError):
                    if time.monotonic() >= deadline:
                        raise
                    # Readiness retries only; policy tests use virtual time with no sleeps.
                    # A bounded socket readiness attempt avoids timing-based assertions.
                    try:
                        with socket.create_connection(("127.0.0.1", port), timeout=0.1):
                            pass
                    except OSError:
                        pass
            subprocess.run([str(repo / "gradlew"), ":sdk-transport:verifyReferenceReconnect", "--console=plain",
                            "--max-workers=2", f"-PrvsdkReconnectEndpoint=wss://localhost:{port}/voice",
                            f"-PrvsdkReconnectTrustStore={truststore}"], cwd=repo, check=True, timeout=180)
            with urllib.request.urlopen(f"https://localhost:{port}/health", context=context, timeout=3) as response:
                health = json.load(response)
            print(json.dumps({"check": "real-wss-heartbeat-reconnect", "status": "passed", "health": health}), flush=True)
        finally:
            process.terminate()
            try:
                process.wait(timeout=8)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait(timeout=3)
