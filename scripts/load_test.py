"""Bounded, local-only HTTP load probes. No destructive writes or real AI spend.

For true transaction contention, use the isolated MySQL Java integration tests.
Authenticated read probes require an explicitly created disposable test user.
"""
import argparse
import collections
import json
import os
import statistics
import time
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
from urllib.parse import quote, urlparse

import requests


def local_base_url(value: str) -> str:
    parsed = urlparse(value)
    if parsed.scheme not in ("http", "https") or parsed.hostname not in ("127.0.0.1", "localhost", "::1"):
        raise argparse.ArgumentTypeError("Use an isolated loopback endpoint, not a production/public target")
    if parsed.username or parsed.password or parsed.query or parsed.fragment or parsed.path not in ("", "/"):
        raise argparse.ArgumentTypeError("Provide only the local origin and port")
    return value.rstrip("/")


def one_request(session, url, timeout):
    start = time.perf_counter()
    status = "transport_error"
    okay = False
    try:
        response = session.get(url, timeout=timeout, allow_redirects=False)
        status = str(response.status_code)
        if 200 <= response.status_code < 300:
            body = response.json()
            okay = isinstance(body, (list, dict)) and (not isinstance(body, dict) or body.get("success", True) is not False)
    except (requests.RequestException, ValueError):
        pass
    return (time.perf_counter()-start)*1000, okay, status


def percentile(values, p):
    if not values:
        return None
    # Nearest-rank percentile without interpolation for easy reproducibility.
    from math import ceil
    return values[max(0, min(len(values)-1, ceil(p*len(values))-1))]


def scenario(base, name, path, users, requests_per_user, timeout, cookies, ca):
    url = base + path
    def new_session():
        session = requests.Session()
        session.trust_env = False  # avoid proxying loopback credentials
        session.verify = ca
        session.cookies.update(cookies)
        return session

    # Warm-ups are excluded from samples; abort when fixture/auth is invalid.
    with new_session() as warm:
        for _ in range(3):
            _, okay, status = one_request(warm, url, timeout)
            if not okay:
                raise RuntimeError(f"Warm-up failed for {name}: {status}; check fixture and server")

    def worker(_):
        with new_session() as sess:
            return [one_request(sess, url, timeout) for _ in range(requests_per_user)]

    began = time.perf_counter()
    with ThreadPoolExecutor(max_workers=users) as executor:
        results = list(executor.map(worker, range(users)))
    elapsed = time.perf_counter()-began
    samples = [sample for chunk in results for sample in chunk]
    successful = sorted(ms for ms, okay, _ in samples if okay)
    all_latencies = sorted(ms for ms, _, _ in samples)
    total = len(samples)
    succeeded = len(successful)
    failures = total-succeeded
    status_counts = dict(collections.Counter(status for _, _, status in samples))

    def round_ms(x):
        return round(x, 2) if x is not None else None

    return {
        "name": name, "path": path,
        "requests": total, "success": succeeded, "failure": failures,
        "success_rate": round(succeeded/total*100, 3),
        "status_counts": status_counts,
        "success_avg_ms": round_ms(statistics.mean(successful)) if successful else None,
        "success_p50_ms": round_ms(percentile(successful, .50)),
        "success_p95_ms": round_ms(percentile(successful, .95)),
        "success_p99_ms": round_ms(percentile(successful, .99)),
        "all_p95_ms": round_ms(percentile(all_latencies, .95)),
        "all_max_ms": round_ms(all_latencies[-1]),
        "throughput_rps": round(total/elapsed, 2),
        "success_rps": round(succeeded/elapsed, 2),
        "wall_seconds": round(elapsed, 3),
        "effective_average_inflight": round(sum(all_latencies)/1000/elapsed, 3),
    }


def login(base, timeout, ca):
    user, password = os.environ.get("CAMPUS_LOAD_USER"), os.environ.get("CAMPUS_LOAD_PASSWORD")
    if not user or not password:
        raise RuntimeError("Set disposable CAMPUS_LOAD_USER and CAMPUS_LOAD_PASSWORD")
    with requests.Session() as session:
        session.trust_env = False
        session.verify = ca
        result = session.post(base+"/api/login", data={"stuid": user, "password": password},
                              headers={"Origin": base, "X-CSRF-Guard": "1"}, timeout=timeout,
                              allow_redirects=False)
        if result.status_code != 200 or result.json().get("success") is not True or not session.cookies:
            raise RuntimeError("Login failed: verify test fixture, not a production user")
        return session.cookies.copy()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base-url", type=local_base_url, default="http://127.0.0.1:8091")
    parser.add_argument("--users", type=int, default=20, help="concurrent clients per scenario")
    parser.add_argument("--requests", type=int, default=10, help="sequential requests per client")
    parser.add_argument("--timeout", type=float, default=5.0)
    parser.add_argument("--goods-id", type=int, help="a known in-sale test-fixture goods ID")
    parser.add_argument("--authenticated", action="store_true", help="include protected read-only pages using one isolated test session")
    parser.add_argument("--ca-bundle", help="optional trusted CA bundle for local HTTPS")
    parser.add_argument("--json", action="store_true")
    args = parser.parse_args()
    if not (1 <= args.users <= 100 and 1 <= args.requests <= 100 and .1 <= args.timeout <= 30):
        parser.error("users/requests must be 1..100, timeout .1..30 seconds")
    if args.goods_id is not None and args.goods_id < 1:
        parser.error("goods ID must be positive")

    base = args.base_url
    cookiejar = login(base, args.timeout, args.ca_bundle or True) if args.authenticated else {}
    cases = [
        ("商品分页", "/api/goods?page=1&size=20", {}),
        ("分类筛选", "/api/goods?page=1&size=20&category="+quote("电子产品"), {}),
        ("关键词搜索", "/api/goods?page=1&size=20&keyword="+quote("耳机"), {}),
        ("分类列表", "/api/categories", {}),
    ]
    if args.goods_id:
        cases.append(("商品详情", f"/api/goods/{args.goods_id}", {}))
    if args.authenticated:
        cases.extend([
            ("我的资料", "/api/auth/me", cookiejar),
            ("我的订单", "/api/orders?page=1&size=20&role=buyer", cookiejar),
            ("消息会话列表", "/api/messages/conversations?page=1&size=20", cookiejar),
            ("我的商品", "/api/goods/mine?page=1&size=20", cookiejar),
        ])
    try:
        results = [scenario(base, n, path, args.users, args.requests, args.timeout, cookies, args.ca_bundle or True)
                   for n, path, cookies in cases]
    except RuntimeError as error:
        parser.exit(2, str(error)+"\n")
    output = {
        "checked_at_utc": datetime.now(timezone.utc).isoformat(),
        "target": base,
        "concurrent_clients": args.users,
        "requests_per_client": args.requests,
        "authenticated_read_probes": args.authenticated,
        "scenarios": results,
    }
    if args.json:
        print(json.dumps(output, ensure_ascii=False, indent=2))
    else:
        for result in results:
            print(f"{result['name']}: {result['success']}/{result['requests']} success, "
                  f"P95(all)={result['all_p95_ms']}ms, throughput={result['throughput_rps']} req/s, "
                  f"statuses={result['status_counts']}")
    # Failure/timeout/rejected input never passes as a successful benchmark.
    if any(r["failure"] or r["all_p95_ms"] > 3000 for r in results):
        raise SystemExit(1)


if __name__ == "__main__":
    main()
