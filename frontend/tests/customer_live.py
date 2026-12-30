"""REAL local integration customer regression. Requires dedicated synthetic stack.
This script creates two synthetic accounts, products and one unpaid order; never pays.
"""
import os
import re
import json
import secrets
import tempfile
import struct
import zlib
import time
from pathlib import Path
from urllib.parse import urlparse, parse_qs
from playwright.sync_api import sync_playwright, expect

# This test is destructive to test data by design (creates accounts, goods, an unpaid order).
# Require an explicitly acknowledged isolated loopback-only test stack. Never run on real user data.
assert os.environ.get('CAMPUS_TEST_ISOLATED') == '1', 'Set CAMPUS_TEST_ISOLATED=1 only for an isolated disposable database'
BASE=os.environ['CAMPUS_BASE'].rstrip('/')
url=urlparse(BASE)
assert url.scheme in ('http','https') and url.hostname == '127.0.0.1' and url.port and not url.path and not url.query
ADMIN=os.environ['WEB_ADMIN_STUID']
APASS=os.environ['WEB_ADMIN_PASSWORD']
STAMP=time.strftime('%H%M%S')+secrets.token_hex(1).upper()
PASS='Aa9'+secrets.token_urlsafe(18)
SELLER='CFixSeller'+STAMP
BUYER='CFixBuyer'+STAMP
TITLE='CFix多图课本'+STAMP
EMPTY_TITLE='CFix无图文具'+STAMP
WANTED_ZERO='CFix预算赠送'+STAMP
WANTED_NULL='CFix不限预算'+STAMP
OUT=Path(os.environ['CAMPUS_TEST_ARTIFACTS']) if os.environ.get('CAMPUS_TEST_ARTIFACTS') else Path(tempfile.mkdtemp(prefix='campus-customer-e2e-'))
OUT.mkdir(parents=True,exist_ok=True)
print('Artifacts: '+str(OUT),flush=True)
REPORT={'passed':[], 'network':[], 'errors':[], 'goods':{}}


def save(case):
    REPORT['passed'].append(case)
    print('PASS '+case, flush=True)
    (OUT/'results-fixed-real.json').write_text(json.dumps(REPORT,ensure_ascii=False,indent=2),encoding='utf-8')


def btn(page,name):
    return page.get_by_role('button',name=name,exact=True)


def go(page,path):
    page.goto(BASE+path,wait_until='domcontentloaded')


def png(rgb):
    def chunk(tag,data):
        return struct.pack('!I',len(data))+tag+data+struct.pack('!I',zlib.crc32(tag+data))
    return (b'\x89PNG\r\n\x1a\n'+chunk(b'IHDR',struct.pack('!2I5B',16,16,8,2,0,0,0))
            +chunk(b'IDAT',zlib.compress((b'\0'+bytes(rgb)*16)*16))+chunk(b'IEND',b''))


def page_for(browser,label,width=1440):
    context=browser.new_context(viewport={'width':width,'height':900})
    page=context.new_page()
    page.set_default_timeout(12000)
    page.on('pageerror',lambda e: REPORT['errors'].append({'label':label,'message':str(e)}))
    page.on('response',lambda r: REPORT['network'].append({'label':label,'path':urlparse(r.url).path,
        'status':r.status,'method':r.request.method}) if r.url.startswith(BASE+'/api/') else None)
    return context,page


def register(page,account,nickname):
    go(page,'/login')
    page.get_by_role('tab',name='用户注册').click()
    page.get_by_placeholder('请输入用户名').filter(visible=True).fill(nickname)
    page.get_by_placeholder('请输入学号').filter(visible=True).fill(account)
    page.get_by_placeholder('请输入密码').filter(visible=True).fill(PASS)
    with page.expect_response(lambda r:r.url.endswith('/api/register') and r.request.method=='POST') as reply:
        btn(page,'注册').click()
    assert reply.value.ok and reply.value.json()['success'], (reply.value.status,reply.value.text())
    expect(btn(page,'登录')).to_be_visible()


def login(page,account,pwd):
    page.get_by_placeholder('请输入学号').filter(visible=True).fill(account)
    page.get_by_placeholder('请输入密码').filter(visible=True).fill(pwd)
    with page.expect_response(lambda r:r.url.endswith('/api/login') and r.request.method=='POST') as reply:
        btn(page,'登录').click()
    assert reply.value.ok and reply.value.json()['success'], (reply.value.status,reply.value.text())
    page.wait_for_url(lambda url:'/login' not in url)
    return reply.value.json()


def publish(page,title,price,photos):
    go(page,'/publish')
    page.get_by_placeholder('请输入商品名称').fill(title)
    page.locator('.el-select').first.click()
    page.locator('.el-select-dropdown__item:visible').filter(has_text='图书教材').first.click()
    page.get_by_placeholder('请输入出售价格').fill(str(price))
    page.get_by_placeholder('详细描述商品成色、使用情况等').fill('本地自动化合成物品，没有真实个人资料。')
    if photos:
        upload=page.locator('input[type=file]')
        expect(upload).to_have_attribute('multiple','')
        expect(upload).to_be_enabled()
        upload.set_input_files(photos)
        expect(page.locator('.el-upload-list__item')).to_have_count(len(photos))
    with page.expect_response(lambda r:r.url.endswith('/api/goods') and r.request.method=='POST',timeout=30000) as reply:
        btn(page,'提交发布').click()
        confirm=page.locator('.el-message-box:visible')
        # Safe synthetic text normally passes moderation.
        if confirm.is_visible():
            btn(confirm,'我知道了，继续发布').click()
    assert reply.value.ok and reply.value.json()['success'], (reply.value.status,reply.value.text())
    goods_id=reply.value.json()['goodsId']
    page.wait_for_url(BASE+'/user')
    expect(page.locator('.goods-row').filter(has_text=title)).to_contain_text('待审核')
    REPORT['goods'][title]=goods_id
    return goods_id


def approve(page,title):
    go(page,'/admin/goods')
    row=page.locator('.el-table__row').filter(has_text=title)
    expect(row).to_be_visible()
    btn(row,'通过').click()
    box=page.locator('.el-message-box:visible')
    expect(box).to_be_visible()
    assert 'OK' not in box.inner_text() and 'Cancel' not in box.inner_text()
    with page.expect_response(lambda r:'/api/admin/goods/' in r.url and r.url.endswith('/audit') and r.request.method=='PUT') as reply:
        box.locator('.el-button--primary').click()
    assert reply.value.ok and reply.value.json()['success']
    expect(row).to_contain_text('在售')


def loaded(page,loc):
    expect(loc).to_be_visible()
    page.wait_for_function('(img) => img.complete && img.naturalWidth > 0',arg=loc.element_handle())


def wanted(page,title,budget):
    page.get_by_placeholder('想求购什么，例如：能降噪的耳机').fill(title)
    if budget is not None:
        page.get_by_placeholder('预算上限（选填）').fill(str(budget))
    with page.expect_response(lambda r:r.url.endswith('/api/wanted') and r.request.method=='POST',timeout=30000) as reply:
        btn(page,'发布求购').click()
    assert reply.value.ok and reply.value.json()['success'], (reply.value.status,reply.value.text())
    row=page.locator('.wanted-item').filter(has_text=title)
    expect(row).to_contain_text('预算 ¥0' if budget == 0 else '预算 不限')
    return row


def main():
    with sync_playwright() as p:
        browser=p.chromium.launch(channel=os.environ.get('PLAYWRIGHT_BROWSER_CHANNEL', 'chrome') or None, headless=True)
        sc,s=page_for(browser,'seller')
        bc,b=page_for(browser,'buyer')
        ac,a=page_for(browser,'admin')
        cc,c=page_for(browser,'contact')
        try:
            register(s,SELLER,'CFix合成卖家')
            seller=login(s,SELLER,PASS)['user']
            register(b,BUYER,'CFix合成买家') # do not log in yet
            go(a,'/login')
            login(a,ADMIN,APASS)
            gid=publish(s,TITLE,0,[{'name':'first.png','mimeType':'image/png','buffer':png([190,40,40])},
                {'name':'second.png','mimeType':'image/png','buffer':png([40,40,190])}])
            empty_gid=publish(s,EMPTY_TITLE,12,[])
            approve(a,TITLE)
            approve(a,EMPTY_TITLE)
            save('真实注册、双图批量发布、无图商品发布、人工审批')
            go(b,'/')
            category=b.get_by_role('button',name='图书教材',exact=True)
            category.focus(); category.press('Space')
            expect(category).to_have_attribute('aria-pressed','true')
            card=b.locator('.goods-card').filter(has_text=TITLE)
            expect(card).to_be_visible()
            card.get_by_role('button',name=TITLE,exact=True).press('Enter')
            detail=b.get_by_role('dialog',name='宝贝详情')
            image=detail.locator('.detail-img')
            loaded(b,image)
            first=image.get_attribute('src')
            detail.get_by_role('button',name='查看第 2 张图片').press('Enter')
            loaded(b,image)
            second=image.get_attribute('src')
            assert first != second and first.startswith('/uploads/') and second.startswith('/uploads/'),(first,second)
            expect(detail.locator('.gallery-position')).to_have_text('2 / 2')
            b.set_viewport_size({'width':375,'height':800})
            assert b.evaluate('document.documentElement.scrollWidth <= window.innerWidth')
            b.screenshot(path=str(OUT/'fixed-real-gallery-375.png'))
            b.set_viewport_size({'width':1440,'height':900})
            btn(detail,'关闭').click()
            expect(detail).not_to_be_visible()
            empty=b.locator('.goods-card').filter(has_text=EMPTY_TITLE)
            loaded(b,empty.locator('.gc-img'))
            assert empty.locator('.gc-img').get_attribute('src').startswith('data:image/svg+xml')
            save('真实图片文件已持久化、键盘分类/详情/全图切换、窄屏与无图占位')

            btn(empty,'我想要').click()
            expect(btn(b,'登录')).to_be_visible()
            intent=parse_qs(urlparse(parse_qs(urlparse(b.url).query)['redirect'][0]).query)
            assert intent == {'goodsId':[str(empty_gid)],'action':['buy']}
            login(b,BUYER,PASS)
            checkout=b.get_by_role('dialog',name='确认订单')
            expect(checkout.get_by_text(EMPTY_TITLE)).to_be_visible()
            expect(checkout.get_by_text('不发生真实扣款',exact=False)).to_be_visible()
            assert not any(x['label']=='buyer' and x['method']=='POST' and x['path']=='/api/orders' for x in REPORT['network'])
            checkout.get_by_placeholder('收货人').fill('合成收货人')
            checkout.get_by_placeholder('联系电话').fill('1234567890')
            checkout.get_by_placeholder('详细地址').fill('合成校园地址')
            with b.expect_response(lambda r:r.url.endswith('/api/orders') and r.request.method=='POST') as reply:
                btn(checkout,'创建订单').click()
            assert reply.value.ok and reply.value.json()['success']
            expect(checkout).not_to_be_visible()
            go(b,'/orders')
            order=b.locator('.order-card').filter(has_text=EMPTY_TITLE)
            expect(order).to_contain_text('待付款')
            expect(order).to_contain_text('模拟付款')
            save('游客购买登录后恢复原商品、明确创建待付款订单、无自动扣款')

            go(c,'/')
            btn(c.locator('.goods-card').filter(has_text=TITLE),'聊一聊').click()
            expect(btn(c,'登录')).to_be_visible()
            login(c,BUYER,PASS)
            expect(c.locator('.chat-peer')).to_contain_text('CFix合成卖家')
            assert parse_qs(urlparse(c.url).query)=={'goodsId':[str(gid)],'peerId':[str(seller['id'])]}
            save('游客联系登录后恢复真实卖家与商品对话')

            go(c,'/wanted')
            row=wanted(c,WANTED_ZERO,0)
            wanted(c,WANTED_NULL,None)
            go(c,'/wanted/square')
            expect(c.locator('.wanted-item').filter(has_text=WANTED_ZERO)).to_contain_text('预算 ¥0')
            expect(c.locator('.wanted-item').filter(has_text=WANTED_NULL)).to_contain_text('预算 不限')
            go(c,'/wanted')
            row=c.locator('.wanted-item').filter(has_text=WANTED_ZERO)
            btn(row,'关闭求购').click()
            expect(btn(c,'确认关闭')).to_be_visible()
            btn(c,'取消').click()
            expect(row).to_contain_text('进行中')
            save('真实0预算与不限跨页一致、中文关闭确认取消无写入')

            # Verify the client response to one simulated 429 without intentionally exhausting a shared quota.
            go(c,'/')
            intercepted=[]
            def fault(route):
                intercepted.append(route.request.url)
                route.fulfill(status=429,content_type='application/json',headers={'Retry-After':'120'},body='{"success":false}')
            pattern=re.compile(r'.*/api/ai/search(?:\?.*)?$')
            c.route(pattern,fault)
            search=c.get_by_placeholder('搜校园好物',exact=False)
            def perform(word):
                with c.expect_response(lambda r:r.url.startswith(BASE+'/api/goods?') and
                        parse_qs(urlparse(r.url).query).get('keyword')==[word]) as reply:
                    search.fill(word); search.press('Enter')
                assert reply.value.ok
                rows=reply.value.json()
                expect(c.locator('.feed-grid .goods-card')).to_have_count(len(rows))
                expect(c.locator('.sm-tag')).to_contain_text('关键词匹配')
                return rows
            # MySQL's ngram full-text search can legitimately return partially matching titles.
            # Don't assume an overlapping product title is an exact-exclusion filter.
            first=perform(TITLE)
            assert any(row['title']==TITLE for row in first)
            second=perform('QUXVJYBWNZK')
            assert not second,second
            assert len(intercepted)==1
            c.unroute(pattern,fault)
            save('单次429故障注入后真实关键词接口保持可用，不增加AI请求')
            assert not REPORT['errors'],REPORT['errors']
        except Exception as exc:
            REPORT['failure']=str(exc)
            for name,page in [('buyer',b),('seller',s),('admin',a),('contact',c)]:
                try: page.screenshot(path=str(OUT/f'fixed-real-failed-{name}.png'),full_page=True,timeout=3000)
                except Exception: pass
            raise
        finally:
            (OUT/'results-fixed-real.json').write_text(json.dumps(REPORT,ensure_ascii=False,indent=2),encoding='utf-8')
            for context in [sc,bc,ac,cc]: context.close()
            browser.close()


if __name__=='__main__':
    main()
