# Altare Always Free deployment (single Docker app)

This adapter is specifically for a **fresh, synthetic-data portfolio/demo deployment**.
It does not copy the developer's local database, uploads, private identity or
dispute evidence, or secrets. Do not use it for real trades, school identity
documents or payments. The existing split-container Compose and its production
deployment remain unchanged.

Altare's [Docker apps](https://docs.altare.gg/apps/docker) are one
linux/amd64 image and one HTTPS web port, not Docker Compose. This adapter
packages Java 17, lightweight Python AI (single TF-IDF worker, no paid LLM or
vision endpoints) and Nginx together, uses internal loopback ports, and uses one
[managed MySQL 8.4](https://docs.altare.gg/databases/mysql) separately. Always Free
allowances vary by account; confirm the actual console first. With 4 GB RAM,
1.25 vCPU, 15 GiB disk and separate 256 MB/1 GB MySQL, this is expected to fit a
low-traffic demonstration. Actual RAM, CPU, storage and MySQL 8.4 compatibility
must be measured on the deployed build. No paid add-on or usage billing should
be enabled. MySQL 1 GB is a real limit, not unlimited storage.

## 1. Build and verify before any public app

From the repository root (Linux Docker Engine):

    python3 -B -m unittest discover -s deploy/altare -p 'test_runtime.py' -v
    docker build --platform linux/amd64 -f deploy/altare/Dockerfile -t campus-altare:local .
    bash deploy/altare/smoke.sh campus-altare:local

The Docker smoke creates an isolated MySQL 8.4 TLS test database, private Docker
network and synthetic test accounts. It verifies server certificate hostname,
probe-only defaults, strict ingress checks, login cookie, upload/approval/AI SSE
and persistence after a container replacement. No host ports are published.
Do not use this script against real infrastructure.

For a private GitHub repository, publish only to a verified private registry
package, e.g. `ghcr.io/<owner>/campus-secondhand-altare:<commit>`. Do not set the
registry image to public or bundle .env/private data. The validation workflow runs only on the dedicated deploy/altare-validation
branch or manual dispatch. It has read-only repository permissions; a separate
manual publication job builds/tests again and alone gets package write access.
Publication must be explicitly selected after verifying the package is private
or is a confirmed new package (GHCR initial visibility is private). Manual
dispatch is available after the workflow exists on the default branch. Pin an image digest at
Altare; leave automatic updates off. For private GHCR pulls, provide only the
appropriate read-only package credential through Altare's private registry form
or supported secret input, never as a chat message or a command-line log.

## 2. Deploy probe mode first

Create one Docker App, with the tested image, port 8080 and durable Data folder
`/data`. Initially give the app **no DB, admin, signing or encryption secrets**.
The default `CAMPUS_DEPLOY_MODE=probe` serves only GET/HEAD `/healthz` and rejects
every business route with 403. Verify its assigned exact HTTPS URL (the
platform injects `ALTARE_URL`).

**Do not infer transport security or trust from an arbitrary forwarded header.**
The raw node/port can be a second access path. Using only the user's own app,
request `https://<exact assigned name>/healthz`; compare the probe log's immediate
peer IP, exact-host check and HTTPS-header check with a direct raw HTTP
`/healthz` request to that app's own documented node:port. The probe records
only peer IP, two booleans, status (no body, query string, Cookie or credentials).
Verify with the provider documentation/authorized support or account
configuration that the ingress source is stable and dedicated to trusted HTTPS
forwarding, direct clients cannot share that peer identity, and the ingress
overwrites Host/protocol consistently. Do not trust the whole private network,
guess CIDRs, or assume a single observed IP proves this. If trusted peer
identity and headers cannot be established, remain in probe mode; do not
enable login or any application data.

Once verified, set `CAMPUS_TRUSTED_PROXY_CIDRS` to the confirmed immediate peer
IP(s) or narrow provider-owned CIDR(s), comma-separated. The adapter refuses
broad networks and accepts requests only from these peer addresses, with the
exact assigned Host and an HTTPS indication. It ignores client-supplied
X-Forwarded-For (rate limiting uses the verified gateway address until an
authenticated client-IP header is explicitly established). It removes or
overwrites all forwarding/internal AI headers when proxying. No application,
management, AI or DB port is published. Generic health is deliberately the
only route reachable from an untrusted source. Revalidate ingress after any
provider networking change, and do not use an HTTP raw address to sign in.

## 3. Attach a fresh free MySQL database and configure serve mode

Create a new dedicated managed MySQL database using the actual free allowance,
attach it to this app, and download the verified per-database public
certificate from its Overview. Altare injects `MYSQL_HOST`, `MYSQL_PORT`,
`MYSQL_DATABASE`, `MYSQL_USER`, `MYSQL_PASSWORD`. These should belong to the
new empty database, not any existing project. Do not log `MYSQL_URL` or show
the password. Put the base64 representation (no line wrapping) of the actual
downloaded certificate(s) into the encrypted app variable
`CAMPUS_MYSQL_CERT_B64`. Example on Linux for a public cert file:
`base64 -w0 altare-mysql-ca.pem`. Never substitute an unverified certificate.

The adapter imports the cert(s) into an ephemeral PKCS12 truststore and
uses JDBC `sslMode=VERIFY_IDENTITY` with a hostname check, no trust fallback;
TLS failure blocks startup. Connector/J uses the UTC+08:00 session timezone
to match the local campus timestamps; Hikari is limited to four connections.
Java enforces the production profile, Secure/HttpOnly/SameSite cookies, exact
HTTPS origin, Flyway V1–V7 on the empty database, no demo seeds, no lax TLS.

Set encrypted per-app variables. Generate independent random values with a
secure generator; do not reuse example values or other projects' secrets:

| Variable | Required value |
|---|---|
| CAMPUS_DEPLOY_MODE | serve, **only after ingress qualification** |
| CAMPUS_TRUSTED_PROXY_CIDRS | Verified narrow peer addresses/CIDRs from step 2 |
| CAMPUS_MYSQL_CERT_B64 | Base64 of verified provider DB certificate(s) |
| AUTH_SECRET | Independent random >=32-byte signing secret |
| OPS_TOKEN | Independent random >=32-byte ASCII internal secret, no whitespace |
| ORDER_DATA_KEY | Base64 of 32 random bytes; keep safe across redeploys |
| IDENTITY_DATA_KEY | Optional independent base64 32-byte key; blank uses domain-separated derivation |
| BOOTSTRAP_ADMIN_STUID | Fictional one-time 4–20 alphanumeric admin ID, paired with password |
| BOOTSTRAP_ADMIN_PASSWORD | Unique strong random 12–64 character password with letters and digits |

Use Altare's assigned `ALTARE_URL` as-is; it is a platform-reserved variable,
not a user-supplied env. The adapter rejects paths, credentials and non-HTTPS
origins. It never copies LLM/vision provider variables into AI or API processes,
so AI uses qualified lexical/search/fallback features only. Real model calls are
not enabled by merely sharing team variables.

On the first successful startup, verify admin login, then remove both bootstrap
admin variables from the platform configuration (do not rotate the order or
identity encryption keys), and verify login after restart. Credentials should
be created or entered privately and never appear in deployment logs or chat.

## 4. Verify, monitor, and roll back

1. `/healthz` should return only `ok` after both Java readiness/DB and AI are
   healthy. Check process health and upload/AI runtime state from the actual
   app logs. An unexpected child exit stops the entire adapter.
2. HTTPS frontend, categories, synthetic sign-in and authenticated operations:
   inspect the Secure HttpOnly SameSite=Strict session cookie; unauthenticated
   private endpoints rejected. Direct raw node:port requests to app routes
   must be rejected **even with forged Host/X-Forwarded-Proto**. If not,
   switch immediately to probe or stop the app. Recheck if gateway changes.
3. Check restricted data paths/AI endpoints are not directly reachable.
   Test synthetic product publish/review/upload, AI fallback SSE and simulated
   order lifecycle. Do not upload any authentic identity or private data.
4. Recreate the app image with the same `/data` folder, database and encryption
   keys, verify uploaded fixtures and records survive. `/data` preserves
   product uploads, private evidence, knowledge, index and metrics. Seeds are
   copied only for empty knowledge, never overwrite an operator's files.
5. Record actual digest, migration result, health, resource usage, and test
   outcomes. MySQL nightly backups do not include app data. Use a separately
   authorized backup of app data + encryption keys before upgrades. Free tier
   limits, provider outages/pauses and storage expiry are not a production SLA.
   Retain previous known-good image and never apply an older binary to an
   incompatible migrated database. No default payment processor, verified
   school identity service or real AI models; do not claim those are available.

The image runs one unprivileged runtime account after preparing its specific
data/temp directories. A bundled process and filesystem is inherently less
isolated than the full split-service production Compose. Use it only for
low-traffic synthetic public demonstration, not sensitive production use.
