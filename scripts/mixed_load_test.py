"""Representative closed-loop read/write regression for a disposable local stack.

Creates four synthetic buyers, one seller and 17 approved listings. A small
fixed set of concurrent authenticated writers exercises simulated payments,
order cancellation, shipment, completion, reviews and same-good contention,
while other clients query the real APIs. No genuine payment or external model.
Do not run against production data.
"""
import argparse
from collections import Counter
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
import json
import os
from math import ceil
import secrets
import statistics
import threading
import time
import requests

from load_test import local_base_url

BUYERS = 4
PER_BUYER = 4


def ensure(condition, label):
    if not condition:
        raise AssertionError(label)


def sample_session(base, cookies=None):
    session = requests.Session()
    session.trust_env = False
    session.headers.update({"X-CSRF-Guard":"1", "Origin":base})
    if cookies is not None:
        session.cookies.update(cookies)
    return session


def request(session, base, method, path, expected=(200,), **kwargs):
    response=session.request(method,base+path,timeout=20,allow_redirects=False,**kwargs)
    ensure(response.status_code in expected,f"Fixture or verification {method} {path}: HTTP {response.status_code}")
    payload=response.json()
    if response.status_code==200:
        ensure(isinstance(payload,(dict,list)) and (not isinstance(payload,dict) or payload.get("success",True)),
               f"Fixture API not successful: {method} {path}")
    return payload


def login(session,base,stuid,password):
    return request(session,base,"POST","/api/login",data={"stuid":stuid,"password":password})["user"]


def percentile(values,p):
    return round(values[max(0,ceil(len(values)*p)-1)],2) if values else None


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base-url",type=local_base_url,default="http://127.0.0.1:8091")
    parser.add_argument("--disposable",action="store_true")
    parser.add_argument("--readers",type=int,default=32)
    parser.add_argument("--reads",type=int,default=6,help="reads per concurrent read-only client")
    args=parser.parse_args()
    if not args.disposable or not args.base_url.startswith("http://") or not(1<=args.readers<=64 and 1<=args.reads<=12):
        parser.error("Use a disposable HTTP loopback stack, 1..64 readers and 1..12 reads/client")
    base=args.base_url
    admin_id,admin_password=os.environ.get("CAMPUS_SMOKE_ADMIN_STUID"),os.environ.get("CAMPUS_SMOKE_ADMIN_PASSWORD")
    ensure(bool(admin_id and admin_password),"Set disposable bootstrap admin credentials")
    nonce=secrets.token_hex(5)
    password="TestOnly9"+secrets.token_urlsafe(16)
    synth_address={"receiver":"模拟收件","phone":"13800000000","address":"仅隔离混合负载虚构地址"}

    with sample_session(base) as guest, sample_session(base) as admin:
        login(admin,base,admin_id,admin_password)
        categories=request(guest,base,"GET","/api/categories")
        ensure(bool(categories),"Need seeded categories")
        category=categories[0]["name"]
        def account(prefix,display):
            stuid=prefix+nonce
            request(guest,base,"POST","/api/register",data={"stuid":stuid,"username":display,"password":password})
            session=sample_session(base)
            login(session,base,stuid,password)
            return session
        seller=account("mixsell","混合测试卖家")
        buyers=[account("mixb"+str(i),"混合测试买家"+str(i)) for i in range(BUYERS)]
        goods=[]
        try:
            for i in range(BUYERS*PER_BUYER+1):
                body={"title":"混合负载台灯"+nonce+str(i),"category":category,"price":"12.00","description":"隔离合成测试商品"}
                gid=request(seller,base,"POST","/api/goods",data=body)["goodsId"]
                request(admin,base,"PUT",f"/api/admin/goods/{gid}/audit",json={"approved":True})
                goods.append(gid)
            seller_cookie=seller.cookies.copy()
            buyer_cookies=[buyer.cookies.copy() for buyer in buyers]
        finally:
            seller.close()
            for buyer in buyers: buyer.close()

    samples=[]
    failures=[]
    results=[]
    lock=threading.Lock()
    initial=threading.Barrier(args.readers+BUYERS)
    race_start=threading.Barrier(BUYERS)
    race_end=threading.Barrier(BUYERS)

    def timed(session,method,path,label,allowed=(200,),**kw):
        started=time.perf_counter()
        status="transport_error"
        success=False
        payload=None
        try:
            response=session.request(method,base+path,timeout=20,allow_redirects=False,**kw)
            status=str(response.status_code)
            payload=response.json()
            success=response.status_code in allowed and (
                response.status_code!=200 or (isinstance(payload,(list,dict)) and
                (not isinstance(payload,dict) or payload.get("success",True))))
        except (requests.RequestException,ValueError):
            pass
        finally:
            elapsed=(time.perf_counter()-started)*1000
            with lock: samples.append((label,elapsed,status,success))
        if not success:
            raise AssertionError(label+": unexpected "+status)
        return payload,int(status)

    def reader(index):
        try:
            with sample_session(base,buyer_cookies[index%BUYERS]) as client:
                reads=("/api/goods?page=1&size=20","/api/categories","/api/auth/me","/api/orders?role=buyer&page=1&size=10",
                       "/api/messages/conversations?page=1&size=10","/api/goods?keyword="+requests.utils.quote("台灯")+"&page=1&size=10")
                initial.wait(timeout=30)
                for i in range(args.reads):
                    path=reads[(i+index)%len(reads)]
                    timed(client,"GET",path,"read:"+path.split("?")[0])
        except Exception as exc:
            with lock: failures.append(f"reader {index}: {type(exc).__name__}: {exc}")

    def writer(index):
        try:
            with sample_session(base,buyer_cookies[index]) as buyer, sample_session(base,seller_cookie) as seller:
                initial.wait(timeout=30)
                expected_orders={}
                for offset in range(PER_BUYER):
                    gid=goods[index*PER_BUYER+offset]
                    order,_=timed(buyer,"POST","/api/orders","write:reserve",json={"goodsId":gid,**synth_address})
                    oid=order["orderId"]
                    ensure(order.get("paymentMode")=="simulation","Real payment must never occur")
                    if offset%2==0:
                        for client,state,label in ((buyer,"待发货","write:simulate-payment"),(seller,"已发货","write:ship"),(buyer,"已完成","write:complete")):
                            timed(client,"PUT",f"/api/orders/{oid}/status",label,json={"status":state})
                        timed(buyer,"POST","/api/reviews","write:review",json={"orderId":oid,"score":5,"content":"合成负载评价"})
                        expected_orders[oid]="已完成"
                    else:
                        timed(buyer,"PUT",f"/api/orders/{oid}/status","write:cancel",json={"status":"已取消"})
                        expected_orders[oid]="已取消"
                # Four authenticated independent buyers contend for one extra good.
                race_start.wait(timeout=30)
                order,status=timed(buyer,"POST","/api/orders","write:contention",(200,400,409),
                                   json={"goodsId":goods[-1],**synth_address})
                oid=order.get("orderId") if status==200 else None
                with lock:
                    results.append(("contention", status, oid))
                race_end.wait(timeout=30)
                if status==200:
                    ensure(bool(oid),"winning order missing ID")
                    timed(buyer,"PUT",f"/api/orders/{oid}/status","write:cancel-contention-winner",json={"status":"已取消"})
                    expected_orders[oid]="已取消"
                rows=request(buyer,base,"GET","/api/orders?role=buyer&page=1&size=50")
                actual={o["id"]:o["status"] for o in rows}
                ensure(all(actual.get(oid)==state for oid,state in expected_orders.items()),"Order final states inconsistent")
                with lock: results.append(("writer",len(expected_orders),index))
        except Exception as exc:
            with lock: failures.append(f"writer {index}: {type(exc).__name__}: {exc}")

    start=time.perf_counter()
    with ThreadPoolExecutor(max_workers=args.readers+BUYERS) as pool:
        futures=[pool.submit(reader,i) for i in range(args.readers)]+[pool.submit(writer,i) for i in range(BUYERS)]
        for f in futures: f.result()
    duration=time.perf_counter()-start
    contention=[x for x in results if x[0]=="contention"]
    wins=sum(x[1]==200 for x in contention)
    if len(contention)!=BUYERS or wins!=1:
        failures.append(f"Expected one successful reservation in {BUYERS} contenders; got {wins} of {len(contention)}")
    if sum(x[0]=="writer" for x in results)!=BUYERS:
        failures.append("Not all writers verified their final states")
    groups={}
    for label in sorted({s[0] for s in samples}):
        values=[s for s in samples if s[0]==label]
        latencies=sorted(s[1] for s in values)
        groups[label]={"requests":len(values),"expected_outcomes":sum(s[3] for s in values),
                      "status_counts":dict(Counter(s[2] for s in values)),
                      "avg_ms":round(statistics.mean(latencies),2),"p95_ms":percentile(latencies,.95),"max_ms":round(max(latencies),2)}
    expected_count=sum(s[3] for s in samples)
    output={"checked_at_utc":datetime.now(timezone.utc).isoformat(),"target":base,"readers":args.readers,"reads_per_reader":args.reads,
            "independent_writers":BUYERS,"fixture_goods":len(goods),"requests":len(samples),"expected_outcomes":expected_count,
            "contention_winners":wins,"contention_conflicts":len(contention)-wins,
            "complete_workflows":sum(x[0]=="writer" for x in results),"wall_seconds":round(duration,3),
            "p95_ms":percentile(sorted(s[1] for s in samples),.95),"groups":groups,"failures":failures}
    print(json.dumps(output,ensure_ascii=False,indent=2))
    if failures or expected_count!=len(samples): raise SystemExit(1)


if __name__=="__main__":
    main()
