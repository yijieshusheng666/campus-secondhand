"""Single-container launch adapter for Altare.

Probe mode (default) serves no app content or auth, only a generic health
response and ingress-peer diagnostics. Serve mode requires verified ingress
source addresses, exact HTTPS origin, TLS DB certificate, separate durable data,
and strong secrets. No model provider credentials are inherited.
"""
from __future__ import annotations

import base64
import binascii
import ipaddress
import os
import re
import select
import shutil
import signal
import ssl
import stat
import subprocess
import sys
import tempfile
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import urlsplit
from urllib.request import ProxyHandler, build_opener

BASE = Path("/opt/secondhand")
RUN = Path("/run/secondhand")
DATA = Path("/data")
PUBLIC_PORT = 8080
BACKEND_PORT = 18080
AI_PORT = 8000
MANAGEMENT_PORT = 9090
HEALTH_PORT = 18081
HOST_RE = re.compile(r"(?=.{1,253}$)(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")
CERT_RE = re.compile(rb"-----BEGIN CERTIFICATE-----[A-Za-z0-9+/=\r\n]+-----END CERTIFICATE-----")

class SetupError(Exception):
    pass

def required(env: dict[str, str], name: str) -> str:
    value = env.get(name, "")
    if not value:
        raise SetupError(f"Missing required setting: {name}")
    return value

def dns_name(host: str) -> bool:
    if not HOST_RE.fullmatch(host):
        return False
    try:
        ipaddress.ip_address(host)
    except ValueError:
        return True
    return False

def exact_origin(value: str) -> tuple[str, str]:
    try:
        parsed = urlsplit(value)
        host = parsed.hostname or ""
        if (parsed.scheme != "https" or not dns_name(host)
                or parsed.username is not None or parsed.password is not None
                or parsed.port not in (None, 443) or parsed.path not in ("", "/")
                or parsed.query or parsed.fragment or parsed.netloc.lower() not in (host, host + ":443")):
            raise ValueError
    except ValueError:
        raise SetupError("ALTARE_URL must be the exact HTTPS hostname, with no path or credentials") from None
    return f"https://{host}", host

def trusted_networks(raw: str) -> list[str]:
    result = []
    for item in raw.split(","):
        try:
            network = ipaddress.ip_network(item.strip(), strict=True)
        except ValueError:
            raise SetupError("CAMPUS_TRUSTED_PROXY_CIDRS must contain explicit gateway IPs or CIDRs") from None
        # Refuse unspecified / very broad network ranges. Operators must verify
        # ownership of each source, not guess all private IP ranges.
        if (network.prefixlen < (24 if network.version == 4 else 64)
                or network.network_address.is_multicast or network.network_address.is_unspecified):
            raise SetupError("Ingress CIDR is too broad or invalid")
        result.append(str(network))
    return sorted(set(result))

def db_settings(env: dict[str, str]) -> dict[str, str]:
    host = required(env, "MYSQL_HOST").lower()
    # Provider certificate is hostname-bound; no literal IPs or injected JDBC properties.
    if not dns_name(host):
        raise SetupError("MYSQL_HOST must be the provider database DNS hostname")
    port = required(env, "MYSQL_PORT")
    if not port.isascii() or not port.isdigit() or not 1 <= int(port) <= 65535:
        raise SetupError("MYSQL_PORT is invalid")
    database = required(env, "MYSQL_DATABASE")
    user = required(env, "MYSQL_USER")
    if not re.fullmatch(r"[A-Za-z0-9_]{1,64}", database) or not re.fullmatch(r"[A-Za-z0-9_]{1,64}", user):
        raise SetupError("MYSQL_DATABASE or MYSQL_USER is invalid")
    return {"host": host, "port": port, "database": database, "user": user,
            "password": required(env, "MYSQL_PASSWORD")}

def certificates(raw: str) -> list[bytes]:
    try:
        pem = base64.b64decode(raw, validate=True).strip()
        certs = CERT_RE.findall(pem)
        if not certs or len(certs) > 6 or CERT_RE.sub(b"", pem).strip():
            raise ValueError
        for cert in certs:
            ssl.PEM_cert_to_DER_cert(cert.decode("ascii"))
        return certs
    except (ValueError, UnicodeError, binascii.Error):
        raise SetupError("CAMPUS_MYSQL_CERT_B64 must contain only the verified provider certificate(s)") from None

def valid_key(value: str, name: str) -> None:
    try:
        if len(base64.b64decode(value, validate=True)) != 32:
            raise ValueError
    except (ValueError, binascii.Error):
        raise SetupError(f"{name} must be a base64-encoded 32-byte key") from None

def validate_serve(env: dict[str, str]) -> tuple[str, str, list[str], dict[str, str], list[bytes]]:
    origin, host = exact_origin(required(env, "ALTARE_URL"))
    networks = trusted_networks(required(env, "CAMPUS_TRUSTED_PROXY_CIDRS"))
    database = db_settings(env)
    certs = certificates(required(env, "CAMPUS_MYSQL_CERT_B64"))
    auth, ops = required(env, "AUTH_SECRET"), required(env, "OPS_TOKEN")
    if len(auth.encode("utf-8")) < 32 or len(ops) < 32 or not ops.isascii() or any(c.isspace() for c in ops):
        raise SetupError("AUTH_SECRET and OPS_TOKEN must be strong random values >=32 bytes; OPS_TOKEN ASCII, no whitespace")
    if auth == ops:
        raise SetupError("AUTH_SECRET and OPS_TOKEN must be independent")
    valid_key(required(env, "ORDER_DATA_KEY"), "ORDER_DATA_KEY")
    if env.get("IDENTITY_DATA_KEY"):
        valid_key(env["IDENTITY_DATA_KEY"], "IDENTITY_DATA_KEY")
        if env["IDENTITY_DATA_KEY"] == env["ORDER_DATA_KEY"]:
            raise SetupError("An explicit identity key must differ from the order key")
    if bool(env.get("BOOTSTRAP_ADMIN_STUID")) != bool(env.get("BOOTSTRAP_ADMIN_PASSWORD")):
        raise SetupError("Provide both bootstrap administrator settings or neither")
    return origin, host, networks, database, certs

def proxy_maps(host: str, networks: list[str]) -> str:
    ranges = "\n".join(f"        {network} 1;" for network in networks)
    # Only immediate peer (not X-Forwarded-For), precise Host and a single HTTPS
    # indication from that verified peer. Raw HTTP can never opt into trust
    # by setting self-supplied forwarding headers.
    return f"""geo $trusted_ingress {{
        default 0;
{ranges}
    }}
    map $http_host $origin_host_ok {{
        default 0;
        "{host}" 1;
        "{host}:443" 1;
    }}
    map $http_x_forwarded_proto $origin_scheme_ok {{
        default 0;
        "https" 1;
    }}
    map $uri $is_health {{
        default 0;
        "/healthz" 1;
    }}
    map "$is_health:$trusted_ingress:$origin_host_ok:$origin_scheme_ok" $allow_request {{
        default 0;
        ~^1: 1;
        "0:1:1:1" 1;
    }}
    log_format ingress_probe 'ingress_peer=$remote_addr scheme_ok=$origin_scheme_ok host_ok=$origin_host_ok status=$status';
"""

def probe_site() -> str:
    return f"""server {{
        listen {PUBLIC_PORT};
        server_name _;
        location = /healthz {{
            if ($request_method !~ ^(GET|HEAD)$) {{ return 405; }}
            default_type text/plain;
            access_log /dev/stdout ingress_probe;
            return 200 "probe\\n";
        }}
        location / {{ return 403; }}
    }}
"""

def single_replace(source: str, old: str, new: str) -> str:
    if source.count(old) != 1:
        raise SetupError("Upstream deployment template changed; review and retest the Altare adapter")
    return source.replace(old, new)

def production_site(source: str, host: str) -> str:
    site = single_replace(source, "server_name _;", f"server_name {host};\n    if ($allow_request = 0) {{ return 403; }}")
    site = single_replace(site, 'location = /healthz { access_log off; return 200 "ok\\n"; }',
                          f"""location = /healthz {{
        if ($request_method !~ ^(GET|HEAD)$) {{ return 405; }}
        access_log off;
        proxy_pass http://127.0.0.1:{HEALTH_PORT}/healthz;
    }}""")
    if site.count("proxy_pass http://backend:8080;") != 4:
        raise SetupError("Proxy routing changed; review the adapter")
    site = site.replace("proxy_pass http://backend:8080;", f"proxy_pass http://127.0.0.1:{BACKEND_PORT};")
    site = site.replace("proxy_set_header Host $http_host;", f"proxy_set_header Host {host};")
    site = site.replace("proxy_set_header X-Forwarded-Host $http_host;", f"proxy_set_header X-Forwarded-Host {host};")
    site = site.replace("proxy_set_header X-Forwarded-Proto $scheme;", "proxy_set_header X-Forwarded-Proto https;")
    site = site.replace('proxy_set_header X-Forwarded-Port "";', "proxy_set_header X-Forwarded-Port 443;")
    site = site.replace('proxy_set_header Forwarded "";', 'proxy_set_header Forwarded "";\n        proxy_set_header X-Ops-Token "";\n        proxy_set_header X-Operator "";')
    return site

def write_nginx(host: str, networks: list[str], serve: bool) -> None:
    source = BASE / "nginx-source"
    main = (source / "nginx.conf").read_text(encoding="utf-8")
    main = single_replace(main, "worker_processes auto;", "worker_processes 1;")
    # nginx runs unprivileged. Do not reopen root-owned container stdout/stderr
    # handles via /dev/fd; stderr is nginx's built-in inherited descriptor and
    # access/probe logs go through an owned, continuously drained FIFO.
    main = single_replace(main, "error_log /dev/stderr warn;", "error_log stderr warn;")
    main = single_replace(main, "access_log /dev/stdout safe;", f"access_log {RUN}/nginx-access.pipe safe;")
    main = single_replace(main, "include /etc/nginx/conf.d/*.conf;", proxy_maps(host, networks) + f"\n    include {RUN}/site.conf;")
    site = production_site((source / "docker-http.conf").read_text(encoding="utf-8"), host) if serve else probe_site()
    site = site.replace("/dev/stdout", f"{RUN}/nginx-access.pipe")
    site = site.replace("/etc/nginx/snippets/security-headers.conf", f"{RUN}/security-headers.conf")
    headers = (source / "security-headers.conf").read_text(encoding="utf-8")
    if serve:
        headers += '\nadd_header Strict-Transport-Security "max-age=31536000" always;\n'
    (RUN / "nginx.conf").write_text(main, encoding="utf-8")
    (RUN / "site.conf").write_text(site, encoding="utf-8")
    (RUN / "security-headers.conf").write_text(headers, encoding="utf-8")
    subprocess.run(["nginx", "-t", "-c", str(RUN / "nginx.conf")], check=True, env=base_env())

def access_log_pipe() -> tuple[int, threading.Event, threading.Thread]:
    path = RUN / "nginx-access.pipe"
    if path.is_symlink():
        raise SetupError("Access log pipe must not be a symlink")
    if path.exists():
        info = path.stat()
        if not stat.S_ISFIFO(info.st_mode) or info.st_uid != os.getuid():
            raise SetupError("Access log pipe has unexpected type or owner")
    else:
        os.mkfifo(path, mode=0o600)
    # Keep a read/write descriptor open before nginx -t opens the writer.
    # This avoids both startup deadlock and unbounded disk-backed logs.
    fd = os.open(path, os.O_RDWR | os.O_NONBLOCK)
    stopping = threading.Event()
    def drain():
        while not stopping.is_set():
            if select.select([fd], [], [], 0.2)[0]:
                payload = os.read(fd, 65536)
                if payload:
                    sys.stdout.buffer.write(payload)
                    sys.stdout.buffer.flush()
    thread = threading.Thread(target=drain, daemon=True)
    thread.start()
    return fd, stopping, thread

def prepare_data() -> None:
    for name in ("uploads", "private-evidence", "knowledge", "index", "metrics"):
        target = DATA / name
        if target.is_symlink():
            raise SetupError("A persistent data directory is a symlink; refusing to follow it")
        if name != "knowledge":
            target.mkdir(mode=0o700, exist_ok=True)
    # Stage the entire knowledge seed atomically before it becomes live.
    # A nonempty existing knowledge directory is always preserved.
    knowledge = DATA / "knowledge"
    if not knowledge.exists() or not any(knowledge.iterdir()):
        with tempfile.TemporaryDirectory(prefix=".seed-", dir=DATA) as work:
            staging = Path(work) / "knowledge"
            staging.mkdir(mode=0o700)
            sources = sorted((BASE / "knowledge-seed").glob("*.json"))
            if len(sources) != 5:
                raise SetupError("Packaged knowledge seed is incomplete")
            for source in sources:
                with (staging / source.name).open("xb") as out:
                    with source.open("rb") as inp:
                        shutil.copyfileobj(inp, out)
            (staging / ".altare-initialized").touch()
            if knowledge.exists():
                knowledge.rmdir()  # only an empty directory; never delete contents
            staging.rename(knowledge)

def import_truststore(certs: list[bytes]) -> Path:
    trust = RUN / "mysql-trust.p12"
    if trust.exists():
        trust.unlink()
    for i, cert in enumerate(certs):
        pem = RUN / f"mysql-ca-{i}.pem"
        pem.write_bytes(cert + b"\n")
        result = subprocess.run(["keytool", "-importcert", "-noprompt", "-alias", f"altare-mysql-{i}",
                                 "-file", str(pem), "-keystore", str(trust), "-storetype", "PKCS12",
                                 "-storepass", "changeit"], stdout=subprocess.DEVNULL,
                                stderr=subprocess.DEVNULL, env=base_env())
        pem.unlink()
        if result.returncode:
            raise SetupError("Provider certificate could not be imported")
    return trust

def base_env() -> dict[str, str]:
    return {"PATH": os.environ["PATH"], "LANG": "C.UTF-8", "TZ": "Asia/Shanghai",
            "HOME": str(RUN), "PYTHONUNBUFFERED": "1", "PYTHONDONTWRITEBYTECODE": "1"}

def ai_env(ops: str) -> dict[str, str]:
    return {**base_env(), "OPS_TOKEN": ops, "EMB_FORCE_TFIDF": "true",
            "KNOWLEDGE_DIR": str(DATA / "knowledge"), "INDEX_DIR": str(DATA / "index"),
            "METRICS_DIR": str(DATA / "metrics"), "OMP_NUM_THREADS": "1",
            "OPENBLAS_NUM_THREADS": "1", "MKL_NUM_THREADS": "1", "AI_MAX_CONCURRENT": "4",
            "AI_MAX_REQUESTS_PER_MINUTE": "120"}

def backend_env(env: dict[str, str], origin: str, db: dict[str, str], trust: Path) -> dict[str, str]:
    # The truststore password is not a credential: it protects public certs
    # generated at startup. The DB password is a separate environment value.
    url = (f"jdbc:mysql://{db['host']}:{db['port']}/{db['database']}?sslMode=VERIFY_IDENTITY"
           f"&connectionTimeZone=%2B08:00&forceConnectionTimeZoneToSession=true&trustCertificateKeyStoreUrl=file:{trust}"
           "&trustCertificateKeyStoreType=PKCS12&trustCertificateKeyStorePassword=changeit"
           "&fallbackToSystemTrustStore=false")
    return {**base_env(), "SPRING_PROFILES_ACTIVE": "prod",
            "SPRING_DATASOURCE_URL": url, "SPRING_DATASOURCE_USERNAME": db["user"],
            "SPRING_DATASOURCE_PASSWORD": db["password"], "SERVER_ADDRESS": "127.0.0.1",
            "SERVER_PORT": str(BACKEND_PORT), "MANAGEMENT_SERVER_ADDRESS": "127.0.0.1",
            "MANAGEMENT_SERVER_PORT": str(MANAGEMENT_PORT), "AI_SERVICE_URL": f"http://127.0.0.1:{AI_PORT}",
            "AI_OPS_TOKEN": env["OPS_TOKEN"], "APP_AUTH_SECRET": env["AUTH_SECRET"],
            "APP_ORDER_DATA_KEY": env["ORDER_DATA_KEY"], "APP_IDENTITY_DATA_KEY": env.get("IDENTITY_DATA_KEY", ""),
            "APP_AUTH_COOKIE_SECURE": "true", "APP_AUTH_PUBLIC_ORIGIN": origin, "APP_CORS_ALLOWED_ORIGINS": origin,
            "APP_BOOTSTRAP_DEMO": "false", "APP_BOOTSTRAP_ADMIN_STUID": env.get("BOOTSTRAP_ADMIN_STUID", ""),
            "APP_BOOTSTRAP_ADMIN_PASSWORD": env.get("BOOTSTRAP_ADMIN_PASSWORD", ""),
            "APP_UPLOAD_DIR": str(DATA / "uploads"), "APP_PRIVATE_EVIDENCE_DIR": str(DATA / "private-evidence"),
            "JAVA_TOOL_OPTIONS": "-Xms128m -Xmx640m -XX:ActiveProcessorCount=2 -Duser.timezone=Asia/Shanghai -Dfile.encoding=UTF-8"}

def ready(url: str) -> bool:
    try:
        with build_opener(ProxyHandler({})).open(url, timeout=2) as stream:
            return stream.status == 200
    except Exception:
        return False

def start_health_server(children: list[subprocess.Popen]) -> ThreadingHTTPServer:
    class Health(BaseHTTPRequestHandler):
        def do_HEAD(self) -> None:
            self.respond(False)
        def do_GET(self) -> None:
            self.respond(True)
        def respond(self, include_body: bool) -> None:
            ok = (len(children) == 3 and all(p.poll() is None for p in children)
                  and ready(f"http://127.0.0.1:{MANAGEMENT_PORT}/actuator/health/readiness")
                  and ready(f"http://127.0.0.1:{AI_PORT}/health"))
            self.send_response(200 if ok else 503)
            self.send_header("Content-Type", "text/plain")
            self.send_header("Cache-Control", "no-store")
            self.end_headers()
            if include_body:
                self.wfile.write(b"ok\n" if ok else b"not ready\n")
        def log_message(self, fmt, *args):
            pass
    server = ThreadingHTTPServer(("127.0.0.1", HEALTH_PORT), Health)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    return server

def stop_children(children: list[subprocess.Popen]) -> None:
    for process in reversed(children):
        if process.poll() is None:
            os.killpg(process.pid, signal.SIGTERM)
    deadline = time.monotonic() + 15
    for process in reversed(children):
        try:
            process.wait(timeout=max(0.1, deadline - time.monotonic()))
        except subprocess.TimeoutExpired:
            os.killpg(process.pid, signal.SIGKILL)
            process.wait()

def main() -> int:
    os.umask(0o077)
    env = dict(os.environ)
    mode = env.get("CAMPUS_DEPLOY_MODE", "probe")
    if mode not in ("probe", "serve"):
        raise SetupError("CAMPUS_DEPLOY_MODE must be probe or serve")
    serve = mode == "serve"
    if serve:
        origin, host, networks, db, certs = validate_serve(env)
        prepare_data()
        trust = import_truststore(certs)
    else:
        # Probe can be created before a domain is assigned, safely fail closed.
        host = exact_origin(env["ALTARE_URL"])[1] if env.get("ALTARE_URL") else "unconfigured.invalid"
        networks = []
    log_fd, log_stop, log_thread = access_log_pipe()
    children: list[subprocess.Popen] = []
    try:
        write_nginx(host, networks, serve)
    except BaseException:
        log_stop.set()
        log_thread.join(timeout=1)
        os.close(log_fd)
        raise
    health = start_health_server(children) if serve else None
    stopping = threading.Event()
    def on_signal(signum, frame):
        stopping.set()
    for sig in (signal.SIGINT, signal.SIGTERM):
        signal.signal(sig, on_signal)
    try:
        children.append(subprocess.Popen(["nginx", "-c", str(RUN / "nginx.conf"), "-g", "daemon off;"], env=base_env(), start_new_session=True))
        if serve:
            children.append(subprocess.Popen([sys.executable, "-m", "uvicorn", "app.main:app", "--host", "127.0.0.1",
                                             "--port", str(AI_PORT), "--workers", "1", "--limit-concurrency", "16",
                                             "--timeout-keep-alive", "5", "--no-access-log"], cwd=BASE / "ai",
                                             env=ai_env(env["OPS_TOKEN"]), start_new_session=True))
            children.append(subprocess.Popen(["java", "-jar", str(BASE / "app.jar"),
                                             "--spring.datasource.hikari.maximum-pool-size=4",
                                             "--spring.datasource.hikari.minimum-idle=1",
                                             "--server.tomcat.threads.max=24", "--server.tomcat.threads.min-spare=2"],
                                             env=backend_env(env, origin, db, trust), start_new_session=True))
        print(f"Campus Altare adapter started in {mode} mode", flush=True)
        while not stopping.wait(1):
            if any(p.poll() is not None for p in children):
                print("A required child process exited; stopping the app", file=sys.stderr)
                return 1
        return 0
    finally:
        stop_children(children)
        if health is not None:
            health.shutdown()
            health.server_close()
        log_stop.set()
        log_thread.join(timeout=1)
        os.close(log_fd)

if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except SetupError as exc:
        print(str(exc), file=sys.stderr)
        raise SystemExit(1)
    except (OSError, subprocess.CalledProcessError):
        print("Deployment startup failed; inspect non-secret child diagnostics", file=sys.stderr)
        raise SystemExit(1)
