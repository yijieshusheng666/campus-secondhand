#!/usr/bin/env bash
# Deliberately does not create/alter a database user, read other projects'
# credentials, change firewall rules, reindex using guessed accounts, or print secrets.
set -euo pipefail
APP_DIR=/opt/secondhand
API_CFG=$APP_DIR/backend/application.properties
AI_CFG=$APP_DIR/ai-service/.env
die() { printf 'Deployment stopped: %s\n' "$*" >&2; exit 1; }
[[ $# -eq 0 ]] || die 'No arguments accepted; reindex explicitly from authenticated admin UI'
[[ $EUID -eq 0 ]] || die 'Run with authorized server administrator'
id secondhand >/dev/null 2>&1 || die 'Create secondhand service account first'
[[ -r "$API_CFG" && -r "$AI_CFG" ]] || die 'Missing external configuration'
[[ -f "$APP_DIR/backend/demo1.jar" && -f "$APP_DIR/frontend/dist/index.html" ]] || die 'Missing tested build artifacts'
[[ -x "$APP_DIR/ai-service/.venv/bin/uvicorn" ]] || die 'Install AI environment first'
[[ -r /etc/nginx/tls/fullchain.pem && -r /etc/nginx/tls/privkey.pem ]] || die 'TLS certificate/key missing'
# Verify minimum secret lengths, key format and matching internal trust token,
# without sourcing untrusted .env shell or showing any secret.
python3 - "$API_CFG" "$AI_CFG" <<'PY'
import base64, hmac, pathlib, sys
def settings(path):
    result = {}
    for line in pathlib.Path(path).read_text(encoding="utf-8").splitlines():
        if not line.strip() or line.lstrip().startswith("#") or "=" not in line:
            continue
        key, value = line.split("=", 1)
        result[key.strip()] = value.strip()
    return result
p, a = map(settings, sys.argv[1:])
def require(condition, name):
    if not condition:
        raise SystemExit("missing/invalid setting: " + name)
require(p.get("spring.profiles.active") == "prod", "spring.profiles.active")
require(p.get("app.auth.cookie-secure") == "true", "app.auth.cookie-secure")
require(p.get("app.auth.public-origin", "").startswith("https://"), "app.auth.public-origin")
require(p.get("spring.datasource.username") and p.get("spring.datasource.password"), "spring.datasource credentials")
require("sslMode=VERIFY_IDENTITY" in p.get("spring.datasource.url", ""), "verified TLS JDBC URL")
require(len(p.get("app.auth.secret", "").encode()) >= 32, "app.auth.secret")
require(len(a.get("OPS_TOKEN", "").encode()) >= 32 and hmac.compare_digest(a["OPS_TOKEN"], p.get("ai.ops.token", "")), "shared AI token")
try:
    key = base64.b64decode(p.get("app.order.data-key", ""), validate=True)
except Exception:
    key = b""
require(len(key) == 32, "app.order.data-key")
identity = p.get("app.identity.data-key", "")
if identity:
    try:
        require(len(base64.b64decode(identity, validate=True)) == 32, "app.identity.data-key")
    except Exception:
        raise SystemExit("missing/invalid setting: app.identity.data-key")
for name in ("app.order.retention-days", "app.identity.retention.unapproved-days", "app.identity.retention.disabled-days",
             "app.identity.retention.audit-evidence-days", "app.identity.retention.access-log-days"):
    try:
        require(0 <= int(p.get(name, "0")) <= 36500, name)
    except ValueError:
        raise SystemExit("missing/invalid setting: " + name)
PY
install -d -o secondhand -g secondhand -m 0750 "$APP_DIR/uploads" "$APP_DIR/private-evidence" "$APP_DIR/ai-service/data/index" "$APP_DIR/ai-service/data/metrics" "$APP_DIR/ai-service/data/hf"
# The knowledge directory is stateful. Install seed files once only during provisioning.
[[ -d "$APP_DIR/ai-service/data/knowledge" ]] || die 'Knowledge seed directory missing'
chown secondhand:secondhand "$API_CFG" "$AI_CFG"
chmod 600 "$API_CFG" "$AI_CFG"
nginx -t
systemctl daemon-reload
systemctl restart secondhand-ai
wait_ready() {
    for _ in $(seq 1 90); do
        if curl --fail --silent --max-time 3 "$1" >/dev/null; then return 0; fi
        sleep 2
    done
    die "$2 failed readiness"
}
wait_ready http://127.0.0.1:8010/health "AI"
systemctl restart secondhand-api
wait_ready http://127.0.0.1:9091/actuator/health/readiness "Backend"
systemctl reload nginx
echo 'Deployment services are ready on the configured HTTPS entrypoint; no public smoke or payment/identity provider test was performed.'
