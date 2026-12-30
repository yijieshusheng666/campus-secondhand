"""Real local Java/MySQL browser regression for temporary-address accessibility.

Only a disposable isolated loopback stack; two random synthetic students, one
test listing and one unpaid order, never pays. Reuses the repository's guarded
customer_live setup; configure CAMPUS_TEST_ISOLATED, CAMPUS_BASE and test admin
credentials via environment. Optional CAMPUS_TEST_ARTIFACTS controls output.
"""
import json
import os
import secrets
from playwright.sync_api import sync_playwright
from customer_live import BASE, ADMIN, APASS, PASS, OUT, register, login, publish, approve
from address_keyboard_helpers import address_workflow, expiry_after_refresh_logout, THIRD


def main():
    tag=secrets.token_hex(5)
    seller='AddrSeller'+tag
    buyer='AddrBuyer'+tag
    title='临时地址键盘回归'+tag
    messages=[]
    def record(text):
        messages.append(text)
        print('PASS '+text,flush=True)
        (OUT/'address-keyboard-real-results.json').write_text(json.dumps(messages,ensure_ascii=False,indent=2),encoding='utf-8')
    with sync_playwright() as p:
        browser=p.chromium.launch(channel=os.environ.get('PLAYWRIGHT_BROWSER_CHANNEL','chrome') or None,headless=True)
        contexts=[browser.new_context(viewport={'width':1440,'height':900}) for _ in range(3)]
        s,b,a=[context.new_page() for context in contexts]
        errors=[]
        for page in [s,b,a]:page.on('pageerror',lambda e:errors.append(str(e)))
        try:
            register(s,seller,'临时地址合成卖家')
            login(s,seller,PASS)
            register(b,buyer,'临时地址合成买家')
            login(b,buyer,PASS)
            a.goto(BASE+'/login')
            login(a,ADMIN,APASS)
            goods_id=publish(s,title,21,[])
            approve(a,title)
            record('真实学生注册和待审商品人工审批')
            contexts[2].close()
            contexts[0].close()

            payload=address_workflow(b,BASE,title,record,OUT)
            orders=b.request.get(BASE+'/api/orders')
            assert orders.ok
            rows=[row for row in orders.json() if row.get('goodsId')==goods_id]
            assert len(rows)==1,rows
            order=rows[0]
            assert order.get('status')=='待付款',order
            assert all(order.get(k)==THIRD[k] for k in THIRD),order
            assert all(payload[k]==THIRD[k] for k in THIRD)
            record('Java/MySQL真实订单仅一条待付款，订单收货字段为键盘选中的地址，未支付')
            expiry_after_refresh_logout(b,BASE,record,lambda:login(b,buyer,PASS))
            assert not errors,errors
            record('无未捕获浏览器错误')
        finally:
            for c in contexts:c.close()
            browser.close()


if __name__=='__main__':
    main()
