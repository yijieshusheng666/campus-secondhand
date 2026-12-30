#!/usr/bin/env bash
# Disposable isolated Linux Docker smoke, no host-published ports or real secrets.
set -euo pipefail
image=${1:?Specify locally built Altare adapter image}
here=$(cd "$(dirname "$0")" && pwd)
suffix="campus-altare-smoke-$(openssl rand -hex 6)"
network="$suffix-net"
db="$suffix-db"
app="$suffix-app"
probe="$suffix-probe"
gateway="$suffix-gateway"
volume="$suffix-data"
tmp=$(mktemp -d)
cleanup() {
  docker rm -f "$app" "$probe" "$gateway" "$db" >/dev/null 2>&1 || true
  docker volume rm "$volume" >/dev/null 2>&1 || true
  docker network rm "$network" >/dev/null 2>&1 || true
  rm -rf -- "$tmp"
}
trap cleanup EXIT
umask 077
mkdir "$tmp/cert"
openssl req -newkey rsa:2048 -nodes -x509 -sha256 -days 2 -subj '/CN=mysql.campus.test' \
  -addext 'subjectAltName=DNS:mysql.campus.test' -keyout "$tmp/cert/server-key.pem" \
  -out "$tmp/cert/server-cert.pem" >/dev/null 2>&1
# These are ephemeral synthetic server keys. Make the mounted fixture readable
# to the MySQL image's unprivileged uid; its parent remains mode 0700.
chmod 0755 "$tmp/cert"
chmod 0644 "$tmp/cert/"*.pem
db_password=$(openssl rand -hex 24)
root_password=$(openssl rand -hex 24)
admin_password="AdminSmoke9$(openssl rand -hex 16)"
printf '%s' "$admin_password" > "$tmp/admin-password"
docker network create "$network" >/dev/null
docker volume create "$volume" >/dev/null
docker run -d --name "$db" --network "$network" --network-alias mysql.campus.test \
  -e MYSQL_ROOT_PASSWORD="$root_password" -e MYSQL_DATABASE=campus -e MYSQL_USER=campus \
  -e MYSQL_PASSWORD="$db_password" --mount "type=bind,src=$tmp/cert,dst=/cert,readonly" \
  mysql:8.4 --require-secure-transport=ON --ssl-ca=/cert/server-cert.pem \
  --ssl-cert=/cert/server-cert.pem --ssl-key=/cert/server-key.pem >/dev/null
docker run -d --name "$gateway" --network "$network" python:3.11-slim-bookworm python -c 'import time; time.sleep(3600)' >/dev/null
gateway_ip=$(docker inspect -f '{{range .NetworkSettings.Networks}}{{.IPAddress}}{{end}}' "$gateway")
docker cp "$here/smoke_http.py" "$gateway:/tmp/smoke_http.py"
docker cp "$tmp/admin-password" "$gateway:/tmp/fixture-admin-password"
docker run -d --name "$probe" --network "$network" -e ALTARE_URL=https://campus.go.altare.global "$image" >/dev/null
wait_http() {
  local container=$1
  for i in $(seq 1 90); do
    if docker exec "$container" curl --silent --fail http://127.0.0.1:8080/healthz >/dev/null 2>&1; then return; fi
    if [[ $(docker inspect -f '{{.State.Running}}' "$container") != true ]]; then
      docker logs --tail 30 "$container" >&2
      return 1
    fi
    sleep 2
  done
  docker logs --tail 30 "$container" >&2
  return 1
}
wait_http "$probe"
docker exec "$gateway" python /tmp/smoke_http.py "$probe" probe
for i in $(seq 1 60); do
  if docker exec -e MYSQL_PWD="$db_password" "$db" mysql -u campus --ssl-mode=REQUIRED -h 127.0.0.1 campus -e 'SELECT 1' >/dev/null 2>&1; then break; fi
  sleep 2
done
docker exec -e MYSQL_PWD="$db_password" "$db" mysql -u campus --ssl-mode=REQUIRED -h 127.0.0.1 campus -e 'SELECT 1' >/dev/null
cat > "$tmp/env" <<EOF
CAMPUS_DEPLOY_MODE=serve
ALTARE_URL=https://campus.go.altare.global
CAMPUS_TRUSTED_PROXY_CIDRS=$gateway_ip/32
CAMPUS_MYSQL_CERT_B64=$(base64 -w0 "$tmp/cert/server-cert.pem")
MYSQL_HOST=mysql.campus.test
MYSQL_PORT=3306
MYSQL_DATABASE=campus
MYSQL_USER=campus
MYSQL_PASSWORD=$db_password
AUTH_SECRET=$(openssl rand -hex 32)
OPS_TOKEN=$(openssl rand -hex 32)
ORDER_DATA_KEY=$(openssl rand -base64 32)
BOOTSTRAP_ADMIN_STUID=altareSmokeAdmin
BOOTSTRAP_ADMIN_PASSWORD=$admin_password
EOF
start_app() {
  docker run -d --name "$app" --network "$network" --mount "type=volume,src=$volume,dst=/data" \
    --env-file "$tmp/env" "$image" >/dev/null
  wait_http "$app"
}
start_app
# A different source on the same network cannot spoof the allowed gateway.
docker cp "$here/smoke_http.py" "$probe:/tmp/smoke_http.py"
docker exec "$probe" python /tmp/smoke_http.py "$app" untrusted
docker exec "$gateway" python /tmp/smoke_http.py "$app" full
docker exec -e MYSQL_PWD="$db_password" "$db" mysql -u campus --ssl-mode=REQUIRED -h 127.0.0.1 campus -Nse 'SELECT COUNT(*) FROM flyway_schema_history WHERE success=1' | grep -qx 7
docker rm -f "$app" >/dev/null
# New container, same named volume and DB. Remove bootstrap inputs rather than
# restoring a password on restart. Keep encryption keys unchanged.
sed -i '/^BOOTSTRAP_ADMIN_/d' "$tmp/env"
start_app
docker exec "$gateway" python /tmp/smoke_http.py "$app" restart
echo "Altare image runtime smoke passed (isolated MySQL 8.4, no published host ports)"
