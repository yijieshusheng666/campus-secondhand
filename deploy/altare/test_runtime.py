"""No network or real credentials: unit tests for the Altare deployment adapter."""
import base64
import os
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import runtime as r


class AdapterTests(unittest.TestCase):
    def fixture(self):
        return dict(ALTARE_URL="https://campus.go.altare.global/", CAMPUS_TRUSTED_PROXY_CIDRS="192.0.2.5",
                    MYSQL_HOST="db.campus.example", MYSQL_PORT="3306", MYSQL_DATABASE="campus", MYSQL_USER="campus",
                    MYSQL_PASSWORD="synthetic-only-db-password", CAMPUS_MYSQL_CERT_B64=base64.b64encode(
                        b"-----BEGIN CERTIFICATE-----\nAAAA\n-----END CERTIFICATE-----").decode(),
                    AUTH_SECRET="a" * 48, OPS_TOKEN="b" * 48, ORDER_DATA_KEY=base64.b64encode(b"c" * 32).decode(),
                    LLM_API_KEY="must-not-be-inherited", VISION_API_KEY="must-not-be-inherited")

    def test_exact_origin(self):
        self.assertEqual(r.exact_origin("https://campus.go.altare.global/"), ("https://campus.go.altare.global", "campus.go.altare.global"))
        self.assertEqual(r.exact_origin("https://campus.go.altare.global:443"), ("https://campus.go.altare.global", "campus.go.altare.global"))
        for value in ("http://campus.example", "https://user@campus.example", "https://campus.example/x",
                      "https://campus.example:8080", "https://127.0.0.1", "https://campus.example?x=1",
                      "https://campus.example/#x", "https://campus.example:443:123"):
            with self.subTest(value=value), self.assertRaises(r.SetupError):
                r.exact_origin(value)

    def test_verified_ingress_explicit(self):
        self.assertEqual(r.trusted_networks("192.0.2.5,2001:db8::1"),
                         ["192.0.2.5/32", "2001:db8::1/128"])
        for value in ("", "0.0.0.0/0", "10.0.0.0/8", "::/0", "192.0.2.5/24", "proxy; }", "224.0.0.1"):
            with self.subTest(value=value), self.assertRaises(r.SetupError):
                r.trusted_networks(value)
        maps = r.proxy_maps("campus.example", ["192.0.2.5/32"])
        self.assertIn("geo $trusted_ingress", maps)
        self.assertIn("192.0.2.5/32 1;", maps)
        self.assertIn('"0:1:1:1" 1;', maps)
        self.assertNotIn("http_x_forwarded_for", maps)

    def test_probe_no_business_route(self):
        site = r.probe_site()
        self.assertIn("return 200", site)
        self.assertIn("location / { return 403; }", site)
        self.assertNotIn("proxy_pass", site)
        self.assertNotIn("root /usr/share", site)

    def test_serve_requires_every_boundary(self):
        env = self.fixture()
        origin, host, networks, db, certs = r.validate_serve(env)
        self.assertEqual(origin, "https://campus.go.altare.global")
        self.assertEqual(host, "campus.go.altare.global")
        self.assertEqual(networks, ["192.0.2.5/32"])
        self.assertEqual(db["password"], env["MYSQL_PASSWORD"])
        self.assertEqual(len(certs), 1)
        for key in ("ALTARE_URL", "CAMPUS_TRUSTED_PROXY_CIDRS", "MYSQL_HOST", "MYSQL_PORT", "MYSQL_DATABASE",
                    "MYSQL_USER", "MYSQL_PASSWORD", "CAMPUS_MYSQL_CERT_B64", "AUTH_SECRET", "OPS_TOKEN", "ORDER_DATA_KEY"):
            bad = dict(env)
            bad.pop(key)
            with self.subTest(key=key), self.assertRaises(r.SetupError):
                r.validate_serve(bad)
        for key, value in (("AUTH_SECRET", env["OPS_TOKEN"]), ("OPS_TOKEN", "x " * 30), ("ORDER_DATA_KEY", "bad"),
                           ("MYSQL_HOST", "db.example?sslMode=DISABLED"), ("MYSQL_PORT", "0"),
                           ("MYSQL_DATABASE", "foo/bar"), ("CAMPUS_MYSQL_CERT_B64", "bad"),
                           ("BOOTSTRAP_ADMIN_STUID", "solo"), ("IDENTITY_DATA_KEY", env["ORDER_DATA_KEY"])):
            with self.subTest(key=key), self.assertRaises(r.SetupError):
                r.validate_serve(dict(env, **{key: value}))

    def test_proxy_preserves_routes(self):
        source = (Path(__file__).parent.parent / "nginx" / "docker-http.conf").read_text(encoding="utf-8")
        site = r.production_site(source, "campus.go.altare.global")
        self.assertEqual(site.count("proxy_pass http://127.0.0.1:18080;"), 4)
        self.assertIn("proxy_pass http://127.0.0.1:18081/healthz;", site)
        self.assertIn("if ($allow_request = 0) { return 403; }", site)
        self.assertIn("proxy_buffering off;", site)
        self.assertIn("proxy_set_header X-Forwarded-Proto https;", site)
        self.assertIn("proxy_set_header X-Forwarded-For $remote_addr;", site)
        self.assertIn("proxy_set_header X-Ops-Token", site)
        self.assertNotIn("proxy_pass http://backend", site)
        self.assertNotIn("proxy_pass http://127.0.0.1:8000", site)
        self.assertNotIn("proxy_pass http://127.0.0.1:9090", site)
        self.assertNotIn("proxy_set_header Host $http_host;", site)

    def test_profiles_and_secret_isolation(self):
        env = self.fixture()
        origin, _, _, db, _ = r.validate_serve(env)
        with patch.dict(os.environ, {"LLM_API_KEY": "fake", "VISION_API_KEY": "fake"}):
            ai = r.ai_env(env["OPS_TOKEN"])
            backend = r.backend_env(env, origin, db, Path("/run/secondhand/mysql-trust.p12"))
            nginx = r.base_env()
        self.assertEqual(backend["SPRING_PROFILES_ACTIVE"], "prod")
        self.assertEqual(backend["APP_AUTH_COOKIE_SECURE"], "true")
        self.assertEqual(backend["APP_BOOTSTRAP_DEMO"], "false")
        self.assertEqual(backend["SERVER_ADDRESS"], "127.0.0.1")
        self.assertEqual(backend["MANAGEMENT_SERVER_ADDRESS"], "127.0.0.1")
        jdbc = backend["SPRING_DATASOURCE_URL"]
        self.assertIn("sslMode=VERIFY_IDENTITY", jdbc)
        self.assertIn("forceConnectionTimeZoneToSession=true", jdbc)
        self.assertIn("fallbackToSystemTrustStore=false", jdbc)
        self.assertNotIn(env["MYSQL_PASSWORD"], jdbc)
        self.assertNotIn("MYSQL_PASSWORD", ai)
        self.assertNotIn("AUTH_SECRET", ai)
        for name in ("LLM_API_KEY", "VISION_API_KEY", "MYSQL_PASSWORD", "OPS_TOKEN"):
            self.assertNotIn(name, nginx)
        self.assertNotIn("LLM_API_KEY", ai)
        self.assertNotIn("VISION_API_KEY", ai)
        self.assertEqual(ai["EMB_FORCE_TFIDF"], "true")

    def test_durable_initialization_preserves_data(self):
        with tempfile.TemporaryDirectory() as tmp:
            base, data = Path(tmp) / "base", Path(tmp) / "data"
            (base / "knowledge-seed").mkdir(parents=True)
            data.mkdir()
            for i in range(5):
                (base / "knowledge-seed" / f"{i}.json").write_text("[]")
            with patch.object(r, "BASE", base), patch.object(r, "DATA", data):
                r.prepare_data()
                seed = data / "knowledge" / "0.json"
                self.assertEqual(seed.read_text(), "[]")
                seed.write_text("[42]")
                (data / "uploads" / "synthetic-image").write_text("persist")
                r.prepare_data()
                self.assertEqual(seed.read_text(), "[42]")
                self.assertEqual((data / "uploads" / "synthetic-image").read_text(), "persist")
                self.assertTrue((data / "private-evidence").is_dir())


if __name__ == "__main__":
    unittest.main()
