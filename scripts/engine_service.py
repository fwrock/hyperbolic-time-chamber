#!/usr/bin/env python3
"""Fresh-process engine lifecycle and API bridge, shared by Docker and native launchers."""
import argparse
import contextlib
import http.client
import json
import os
from pathlib import Path
import shlex
import shutil
import signal
import socket
import subprocess
import sys
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.request import urlopen


def log(message):
    print(f"[htc-native] {message}", flush=True)


def get_json(url):
    with urlopen(url, timeout=3) as response:
        return json.load(response)


def collector_options(options, env):
    # ZGenerational no longer selects a collector on JDK 25. Respect an explicit
    # collector in any JVM option source instead of enabling conflicting collectors.
    effective = [*options, *shlex.split(env.get("JAVA_TOOL_OPTIONS", "")),
                 *shlex.split(env.get("JDK_JAVA_OPTIONS", ""))]
    if any(option.startswith("-XX:+Use") and option.endswith("GC") for option in effective):
        return []
    return ["-XX:+UseZGC"]


class Service:
    def __init__(self, name, command, cwd, env, state, stream=False):
        self.name, self.command, self.cwd = name, command, cwd
        self.env, self.state, self.process = env, state, None
        self.stream = stream

    def start(self):
        log(f"Starting {self.name}; log: {self.state / (self.name + '.log')}")
        with (contextlib.nullcontext(None) if self.stream else (self.state / (self.name + ".log")).open("ab")) as output:
            self.process = subprocess.Popen(self.command, cwd=self.cwd, env=self.env,
                                            stdout=output, stderr=output, start_new_session=True)

    def stop(self):
        if self.process is None:
            return
        # Each child owns a session. Never kill by process name or touch external services.
        with contextlib.suppress(ProcessLookupError):
            os.killpg(self.process.pid, signal.SIGTERM)
        try:
            self.process.wait(timeout=15)
        except subprocess.TimeoutExpired:
            with contextlib.suppress(ProcessLookupError):
                os.killpg(self.process.pid, signal.SIGKILL)
            self.process.wait()
        # npm/sbt may exit before their descendants have finished.
        with contextlib.suppress(ProcessLookupError):
            os.killpg(self.process.pid, signal.SIGKILL)
        self.process = None

    def wait_ready(self, probe, timeout):
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            if self.process.poll() is not None:
                raise RuntimeError(f"{self.name} exited; see {self.state / (self.name + '.log')}")
            try:
                if probe():
                    return
            except (OSError, ValueError, http.client.HTTPException):
                pass
            time.sleep(.5)
        raise RuntimeError(f"{self.name} readiness timed out; see {self.state / (self.name + '.log')}")


class Engine:
    """A fresh JVM is required: the engine's stop endpoint cannot return it to Idle."""
    def __init__(self, service, backend_port, timeout):
        self.service, self.port, self.timeout = service, backend_port, timeout
        self.lock = threading.Lock()
        self.managed_stopped = False

    def status(self):
        return get_json(f"http://127.0.0.1:{self.port}/api/v1/simulation/status")

    def start(self):
        self.managed_stopped = False
        self.service.start()
        self.service.wait_ready(lambda: self.status()["status"] == "Idle", self.timeout)
        status = self.status()
        if (status["currentTick"] != 0 or status["apiConfigLoaded"]
                or (status["settingOverrides"] and os.environ.get("HTC_CLUSTER_MANAGED") != "true")):
            raise RuntimeError(f"HTC did not return to its initial state: {status}")

    def reset(self):
        self.service.stop()
        self.start()
        return self.status()


def api_server(engine, port, host="127.0.0.1"):
    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"

        def reply(self, code, data):
            body = json.dumps(data).encode()
            self.send_response(code)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(body)))
            self.send_header("Access-Control-Allow-Origin", "*")
            self.send_header("Connection", "close")
            self.end_headers()
            self.wfile.write(body)
            self.close_connection = True

        def dispatch(self):
            if not engine.lock.acquire(timeout=5):
                self.reply(503, {"error": "HTC is restarting or processing another API request; retry shortly"})
                return
            try:
                if os.environ.get("HTC_CLUSTER_MANAGED") == "true":
                    if self.path == "/api/v1/node/health" and self.command == "GET":
                        process = engine.service.process
                        self.reply(200, {"status": "ok", "running": process is not None and process.poll() is None})
                        return
                    if self.path == "/api/v1/node/stop" and self.command == "POST":
                        engine.managed_stopped = True
                        engine.service.stop()
                        self.reply(200, {"status": "stopped"})
                        return
                    if self.path == "/api/v1/node/start" and self.command == "POST":
                        if engine.service.process is not None and engine.service.process.poll() is None:
                            self.reply(409, {"error": "JVM is already running"})
                        else:
                            engine.start()
                            self.reply(200, engine.status())
                        return
                    if self.path == "/api/v1/simulation/reset" and self.command == "POST":
                        self.reply(409, {"error": "Reset the entire cohort through the cluster controller"})
                        return
                if self.path == "/api/v1/simulation/reset" and self.command == "POST":
                    log("API reset requested; restoring HTC to Idle")
                    self.reply(200, engine.reset())
                    return
                connection = http.client.HTTPConnection("127.0.0.1", engine.port, timeout=60)
                try:
                    length = int(self.headers.get("Content-Length", "0"))
                    if self.headers.get("Transfer-Encoding"):
                        self.reply(400, {"error": "Use Content-Length for API requests"})
                        return
                    body = self.rfile.read(length) if length else None
                    headers = {k: v for k, v in self.headers.items()
                               if k.lower() not in ("host", "connection", "transfer-encoding")}
                    connection.request(self.command, self.path, body, headers)
                    response = connection.getresponse()
                    data = response.read()
                    self.send_response(response.status)
                    for key, value in response.getheaders():
                        if key.lower() not in ("connection", "transfer-encoding", "content-length"):
                            self.send_header(key, value)
                    self.send_header("Content-Length", str(len(data)))
                    self.end_headers()
                    if self.command != "HEAD":
                        self.wfile.write(data)
                finally:
                    connection.close()
            except (OSError, ValueError, RuntimeError, http.client.HTTPException) as error:
                self.reply(502, {"error": str(error)})
            finally:
                engine.lock.release()

        do_GET = do_POST = do_PUT = do_DELETE = do_HEAD = dispatch

        def do_OPTIONS(self):
            self.send_response(204)
            self.send_header("Access-Control-Allow-Origin", "*")
            self.send_header("Access-Control-Allow-Methods", "GET, POST, PUT, DELETE, OPTIONS")
            self.send_header("Access-Control-Allow-Headers", "Content-Type")
            self.send_header("Access-Control-Max-Age", "600")
            self.send_header("Content-Length", "0")
            self.end_headers()

        def log_message(self, fmt, *args):
            # Keep errors and mutations visible; probes and polling are available on demand.
            if (os.environ.get("HTC_API_ACCESS_LOG", "").lower() in ("1", "true")
                    or self.command not in ("GET", "HEAD", "OPTIONS")
                    or not args or not str(args[1] if len(args) > 1 else "").startswith(("2", "3"))):
                log("API " + fmt % args)

    # Local development control API; deliberately bound only to loopback.
    return ThreadingHTTPServer((host, port), Handler)


def main():
    public_port = int(os.environ.get("HTC_API_PORT", "9804"))
    backend_port = int(os.environ.get("HTC_ENGINE_BACKEND_PORT", "19804"))
    if public_port == backend_port:
        raise RuntimeError("Engine API and backend ports must differ")
    state = Path(os.environ.get("HTC_ENGINE_SERVICE_DIR", "/tmp/htc-engine-service"))
    state.mkdir(parents=True, exist_ok=True)
    env = os.environ.copy()
    env.update(HTC_API_ENABLED="true", HTC_API_PORT=str(backend_port))
    options = shlex.split(env.get("JAVA_OPTS", ""))
    resource = env.get("HTC_ENGINE_CONFIG_RESOURCE", "application.conf")
    # A saved profile includes its selected resource; Typesafe Config rejects simultaneous
    # config.resource/config.file selectors. Normalize the resource flag before layering.
    for option in options:
        if option.startswith("-Dconfig.resource="):
            resource = option.split("=", 1)[1]
    options = [option for option in options if not option.startswith("-Dconfig.resource=")]
    profile = env.get("HTC_ENGINE_OVERRIDE_FILE")
    command = ["java", *collector_options(options, env), *options]
    command.extend(["-jar", env.get("HTC_ENGINE_JAR", "/app/app.jar")])
    service = Service("engine", command, Path.cwd(), env, state, stream=True)
    engine = Engine(service, backend_port, int(env.get("HTC_ENGINE_STARTUP_TIMEOUT", "180")))
    original_start = service.start
    def start():
        selected = list(command)
        if profile and Path(profile).is_file():
            selected.insert(-2, f"-Dconfig.file={profile}")
        else:
            selected.insert(-2, f"-Dconfig.resource={resource}")
        service.command = selected
        original_start()
    service.start = start
    server = None
    def terminate(signum, frame):
        raise KeyboardInterrupt
    signal.signal(signal.SIGTERM, terminate)
    try:
        engine.start()
        server = api_server(engine, public_port, env.get("HTC_ENGINE_API_HOST", "0.0.0.0"))
        threading.Thread(target=server.serve_forever, daemon=True).start()
        log(f"Engine API :{public_port}; POST /api/v1/simulation/reset restores a fresh Idle JVM")
        while True:
            with engine.lock:
                if not engine.managed_stopped and (service.process is None or service.process.poll() is not None):
                    raise RuntimeError("Engine exited unexpectedly; restarting the container is required")
            time.sleep(.5)
    finally:
        if server:
            server.shutdown()
            server.server_close()
        with engine.lock:
            service.stop()


if __name__ == "__main__":
    try:
        main()
    except KeyboardInterrupt:
        pass
    except (RuntimeError, OSError) as error:
        sys.exit(f"[htc-engine] ERROR: {error}")
