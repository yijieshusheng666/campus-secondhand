"""
校园二手交易平台压测脚本（任务书指标：不少于 100 个用户并发访问，常用页面响应时间不超过 3 秒）

用法（后端需先在 8080 端口启动）：
    python scripts/load_test.py
    python scripts/load_test.py --users 100 --requests 10

只依赖 Python 标准库 + requests（pip install requests）。
每个场景创建 100 个并发线程，每个线程模拟一个用户顺序访问 10 次，统计成功率与延迟分位数。
"""

import argparse
import json
import statistics
import time
from concurrent.futures import ThreadPoolExecutor

import requests

BASE = "http://localhost:8080"

SCENARIOS = [
    ("首页商品列表", "/api/goods"),
    ("分类筛选", "/api/goods?category=电子产品"),
    ("关键词搜索", "/api/goods?keyword=耳机"),
    ("商品详情", "/api/goods/4"),
]


def one_request(session, url, timeout):
    start = time.perf_counter()
    try:
        resp = session.get(url, timeout=timeout)
        elapsed_ms = (time.perf_counter() - start) * 1000
        return elapsed_ms, resp.status_code == 200
    except Exception:
        elapsed_ms = (time.perf_counter() - start) * 1000
        return elapsed_ms, False


def percentile(sorted_values, p):
    if not sorted_values:
        return 0.0
    idx = min(len(sorted_values) - 1, int(round((len(sorted_values) - 1) * p)))
    return sorted_values[idx]


def run_scenario(name, path, users, requests_per_user, timeout):
    url = BASE + path

    # 预热：避开类加载与连接池首次建立
    warm = requests.Session()
    for _ in range(10):
        one_request(warm, url, timeout)
    warm.close()

    def worker(_):
        sess = requests.Session()
        adapter = requests.adapters.HTTPAdapter(pool_connections=1, pool_maxsize=1)
        sess.mount("http://", adapter)
        results = [one_request(sess, url, timeout) for _ in range(requests_per_user)]
        sess.close()
        return results

    started = time.perf_counter()
    with ThreadPoolExecutor(max_workers=users) as pool:
        chunks = list(pool.map(worker, range(users)))
    wall_seconds = time.perf_counter() - started

    samples = [item for chunk in chunks for item in chunk]
    latencies = sorted(ms for ms, _ in samples)
    success = sum(1 for _, ok in samples if ok)
    total = len(samples)

    return {
        "name": name,
        "path": path,
        "requests": total,
        "success": success,
        "success_rate": round(success / total * 100, 2) if total else 0,
        "avg_ms": round(statistics.mean(latencies), 1) if latencies else 0,
        "p50_ms": round(percentile(latencies, 0.50), 1),
        "p95_ms": round(percentile(latencies, 0.95), 1),
        "p99_ms": round(percentile(latencies, 0.99), 1),
        "max_ms": round(max(latencies), 1) if latencies else 0,
        "throughput_rps": round(total / wall_seconds, 1) if wall_seconds > 0 else 0,
        "wall_seconds": round(wall_seconds, 2),
    }


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--users", type=int, default=100)
    parser.add_argument("--requests", type=int, default=10)
    parser.add_argument("--timeout", type=float, default=10.0)
    parser.add_argument("--json", action="store_true", help="输出 JSON 便于存档")
    args = parser.parse_args()

    results = []
    for name, path in SCENARIOS:
        result = run_scenario(name, path, args.users, args.requests, args.timeout)
        results.append(result)
        if not args.json:
            print(
                f"{result['name']}: {result['requests']} 次请求, "
                f"成功率 {result['success_rate']}%, 平均 {result['avg_ms']}ms, "
                f"P95 {result['p95_ms']}ms, 最大 {result['max_ms']}ms, "
                f"吞吐 {result['throughput_rps']} req/s"
            )

    if args.json:
        print(json.dumps({
            "users": args.users,
            "requests_per_user": args.requests,
            "scenarios": results,
        }, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
