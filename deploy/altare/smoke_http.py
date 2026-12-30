"""HTTP smoke executed only in a disposable Docker network by smoke.sh."""
import http.client
import json
import secrets
import struct
import sys
import zlib
from pathlib import Path
from urllib.parse import urlencode

BASE_HOST = "campus.go.altare.global"
ORIGIN = "https://" + BASE_HOST

def req(app, method, path, expected=200, body=None, headers=None, ingress=True):
    conn = http.client.HTTPConnection(app, 8080, timeout=30)
    default = {"Host": BASE_HOST, "X-Forwarded-Proto": "https", "X-CSRF-Guard": "1", "Origin": ORIGIN}
    if not ingress:
        default.pop("X-Forwarded-Proto")
    default.update(headers or {})
    conn.request(method, path, body=body, headers=default)
    response = conn.getresponse()
    result = response.read(), dict(response.getheaders())
    assert response.status == expected, f"{method} {path.split('?')[0]} expected {expected}, got {response.status}"
    conn.close()
    return result

def form(app, path, values, cookie=None):
    headers = {"Content-Type": "application/x-www-form-urlencoded"}
    if cookie:
        headers["Cookie"] = cookie
    return req(app, "POST", path, body=urlencode(values), headers=headers)

def login(app, stuid, password):
    data, headers = form(app, "/api/login", {"stuid": stuid, "password": password})
    assert json.loads(data)["success"] is True
    cookie = headers.get("Set-Cookie", "")
    assert all(x in cookie for x in ("Secure", "HttpOnly", "SameSite=Strict"))
    assert "token" not in json.loads(data)
    return cookie.split(";", 1)[0]

def fixture_png():
    def chunk(name, payload):
        return struct.pack(">I", len(payload)) + name + payload + struct.pack(">I", zlib.crc32(name + payload) & 0xffffffff)
    header = struct.pack(">IIBBBBB", 4, 4, 8, 2, 0, 0, 0)
    # Each PNG row contains a filter byte followed by exactly 12 RGB bytes.
    rows = b"".join(bytes([0]) + bytes([127, 156, 209]) * 4 for _ in range(4))
    return bytes([137,80,78,71,13,10,26,10]) + chunk(b"IHDR", header) + chunk(b"IDAT", zlib.compress(rows)) + chunk(b"IEND", b"")

def upload(app, cookie, category):
    boundary = "campus" + secrets.token_hex(8)
    sections = []
    for key, value in {"title": "Altare smoke lamp", "category": category, "description": "Synthetic fixture", "price": "12.00"}.items():
        sections.append(f'--{boundary}\r\nContent-Disposition: form-data; name="{key}"\r\n\r\n{value}\r\n'.encode())
    sections.append(f'--{boundary}\r\nContent-Disposition: form-data; name="images"; filename="synthetic.png"\r\nContent-Type: image/png\r\n\r\n'.encode()
                    + fixture_png() + b"\r\n")
    sections.append(f"--{boundary}--\r\n".encode())
    data, _ = req(app, "POST", "/api/goods", body=b"".join(sections),
                  headers={"Cookie": cookie, "Content-Type": "multipart/form-data; boundary=" + boundary})
    result = json.loads(data)
    assert result["success"] is True
    return result["goodsId"]

def main():
    app, stage = sys.argv[1:3]
    if stage == "probe":
        req(app, "GET", "/healthz")
        req(app, "GET", "/", 403)
        req(app, "POST", "/api/login", 403)
        print("Probe serves health only")
        return
    if stage == "untrusted":
        req(app, "GET", "/healthz")
        req(app, "GET", "/", 403)
        req(app, "GET", "/api/goods", 403)
        print("Untrusted source rejected despite spoofed ingress headers")
        return
    req(app, "GET", "/healthz")
    req(app, "GET", "/", 403, ingress=False)
    req(app, "GET", "/", 403, headers={"Host":"wrong.example"})
    page, _ = req(app, "GET", "/")
    assert b"<html" in page.lower()
    req(app, "GET", "/api/auth/me", 401)
    admin_pw = Path("/tmp/fixture-admin-password").read_text().strip()
    admin = login(app, "altareSmokeAdmin", admin_pw)
    assert json.loads(req(app, "GET", "/api/ai/ops/kb/shards", headers={"Cookie": admin})[0])["success"]
    if stage == "restart":
        saved = json.loads(Path("/tmp/altare-smoke-persistence.json").read_text())
        req(app, "GET", f"/api/goods/{saved['id']}")
        req(app, "GET", saved["image"])
        print("Database and uploaded image persist across replacement")
        return
    categories = json.loads(req(app, "GET", "/api/categories")[0])
    seller = "seller" + secrets.token_hex(4)
    password = "SyntheticTest9" + secrets.token_hex(8)
    data, _ = form(app, "/api/register", {"stuid": seller, "username": "Altare smoke seller", "password": password})
    assert json.loads(data)["success"]
    seller_cookie = login(app, seller, password)
    goods = upload(app, seller_cookie, categories[0]["name"])
    detail = json.loads(req(app, "GET", f"/api/goods/{goods}", headers={"Cookie": seller_cookie})[0])
    image = detail["images"][0]["imageUrl"]
    req(app, "GET", f"/api/goods/{goods}", 404)
    req(app, "PUT", f"/api/admin/goods/{goods}/audit", body=b'{"approved":true}',
        headers={"Cookie": admin,"Content-Type":"application/json"})
    req(app, "GET", f"/api/goods/{goods}")
    req(app, "GET", image)
    sse, hdr = req(app, "POST", "/api/ai/chat/stream", body=json.dumps({"question":"How to publish goods?", "history":[]}),
                   headers={"Content-Type": "application/json"})
    assert "text/event-stream" in hdr.get("Content-Type", "") and b'"done"' in sse
    Path("/tmp/altare-smoke-persistence.json").write_text(json.dumps({"id":goods,"image":image}))
    print("Secure login, synthetic register/approval/upload, AI SSE, same-origin forwarding passed")

if __name__ == "__main__":
    main()
