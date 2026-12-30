"""Regression: production-built browser, authenticated route and transport failure.

Default: explicitly mocked local API, suitable for CI. --base-url --disposable
runs against the explicitly disposable *real* local stack, with synthetic admin
credentials supplied in environment. Never run against production.
"""
import argparse
import json
import os
import re
import threading
from http.server import ThreadingHTTPServer
from pathlib import Path
from urllib.parse import urlparse

from playwright.sync_api import sync_playwright, expect
from browser_smoke import Handler, DIST

def exercise(base, account, password, route, private_selector, artifact_dir=None):
    with sync_playwright() as p:
        executable = os.environ.get("PLAYWRIGHT_BROWSER_EXECUTABLE")
        if executable:
            browser = p.chromium.launch(headless=True, executable_path=executable)
        else:
            browser = p.chromium.launch(channel=os.environ.get("PLAYWRIGHT_BROWSER_CHANNEL", "chrome") or None, headless=True)
        context = browser.new_context(viewport={"width": 1280, "height": 850})
        if artifact_dir:
            artifact_dir.mkdir(parents=True, exist_ok=True)
            context.tracing.start(screenshots=True, snapshots=True, sources=False)
        page = context.new_page()
        uncaught = []
        page.on("pageerror", lambda error: uncaught.append(str(error)))
        try:
            page.goto(base + route)
            expect(page).to_have_url(re.compile(r"/login\?redirect="))
            page.get_by_placeholder("请输入学号").filter(visible=True).fill(account)
            page.get_by_placeholder("请输入密码").filter(visible=True).fill(password)
            with page.expect_response(lambda r: urlparse(r.url).path == "/api/login" and r.request.method == "POST") as login:
                page.get_by_role("button", name="登录", exact=True).click()
            assert login.value.ok and login.value.json()["success"]
            expect(page).to_have_url(base + route)
            expect(page.locator(private_selector)).to_be_visible()
            session_before = next(c for c in context.cookies() if c["name"] == "CAMPUS_SESSION")
            assert session_before["httpOnly"] and session_before["sameSite"] == "Strict"

            # Inject only a failed auth/me response after a real session is
            # established. Never send a request storm to the test server.
            hits = []
            def interrupt(request_route):
                hits.append(1)
                if len(hits) <= 20:
                    request_route.abort("failed")
                else:
                    request_route.fulfill(status=503, content_type="application/json", body='{"success":false}')
            page.route("**/api/auth/me", interrupt)
            page.evaluate("window.dispatchEvent(new Event('focus'))")
            expect(page.get_by_text("暂时无法验证登录状态", exact=True)).to_be_visible()
            expect(page.locator(private_selector)).to_have_count(0)
            expect(page).to_have_url(base + route)
            # Repeated focus signals or route-watch notifications must not retry
            # within the backoff window (previously 1926 / 10 seconds).
            page.evaluate("for (let i=0;i<100;i++) window.dispatchEvent(new Event('focus'))")
            page.wait_for_timeout(700)
            assert len(hits) == 1, f"auth/me transport storm: {len(hits)} requests"
            recovery = page.locator(".session-recovery-actions button").first
            expect(recovery).to_be_disabled()
            page.unroute("**/api/auth/me", interrupt)
            expect(recovery).to_be_enabled(timeout=7000)
            with page.expect_response(lambda r: urlparse(r.url).path == "/api/auth/me") as resumed:
                recovery.click()
            assert resumed.value.ok and resumed.value.json()["success"]
            expect(page).to_have_url(base + route)
            expect(page.locator(private_selector)).to_be_visible()
            assert next(c for c in context.cookies() if c["name"] == "CAMPUS_SESSION")["value"] == session_before["value"]
            print("PASS single transport failure, 100 focus signals, one auth/me request, responsive recovery without login")

            # Authoritative logout is different: other protected tab must hide
            # content and navigate exactly once, and the server cookie is revoked.
            other = context.new_page()
            other.goto(base + route)
            expect(other.locator(private_selector)).to_be_visible()
            page.get_by_role("button", name="退出", exact=True).click()
            with page.expect_response(lambda r: urlparse(r.url).path == "/api/auth/logout") as logout:
                page.get_by_role("button", name="确定退出", exact=True).click()
            assert logout.value.status in (200, 204)
            expect(page).to_have_url(base + "/login")
            expect(other).to_have_url(re.compile(r"/login\?redirect="))
            expect(other.locator(private_selector)).to_have_count(0)
            assert context.request.get(base + "/api/auth/me").status == 401
            assert not uncaught, uncaught
            print("PASS real logout cross-tab synchronization and server invalidation")
            if artifact_dir:
                (artifact_dir / "result.json").write_text(json.dumps({"injected_auth_requests": len(hits), "recovery": True, "cross_tab_logout": True}), encoding="utf-8")
        except Exception:
            if artifact_dir:
                page.screenshot(path=str(artifact_dir / "failure.png"), full_page=True)
            raise
        finally:
            if artifact_dir:
                context.tracing.stop(path=str(artifact_dir / "session_recovery.zip"))
            context.close()
            browser.close()

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base-url")
    parser.add_argument("--disposable", action="store_true")
    parser.add_argument("--artifact-dir", type=Path)
    args = parser.parse_args()
    if args.base_url:
        url = urlparse(args.base_url)
        if not args.disposable or url.scheme != "http" or url.hostname not in ("127.0.0.1", "localhost") or url.path not in ("", "/") or url.query or url.username:
            parser.error("Real browser regression requires explicitly disposable loopback HTTP stack")
        account = os.environ.get("CAMPUS_SMOKE_ADMIN_STUID")
        password = os.environ.get("CAMPUS_SMOKE_ADMIN_PASSWORD")
        if not account or not password:
            parser.error("Set isolated synthetic admin credentials in environment")
        exercise(args.base_url.rstrip("/"), account, password, "/admin/overview", ".admin-shell", args.artifact_dir)
        return
    assert (DIST / "index.html").exists(), "run npm run build first"
    server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    try:
        exercise(f"http://127.0.0.1:{server.server_port}", "student", "TestAccount2026#", "/orders", ".orders-page", args.artifact_dir)
    finally:
        server.shutdown()
        server.server_close()

if __name__ == "__main__":
    main()
