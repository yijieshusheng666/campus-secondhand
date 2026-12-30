"""Real browser and HTTP regression against a loopback, synthetic-data no-key stack.

CAMPUS_TEST_ISOLATED=1 CAMPUS_BASE=http://127.0.0.1:15190
WEB_ADMIN_STUID=... WEB_ADMIN_PASSWORD=... python frontend/tests/live_ai_boundaries_fixed.py
Only the explicitly described buffered-history/held-transport tests inject an SSE response.
"""
import base64
import io
import json
import os
import re
import secrets
import time
from urllib.parse import urlparse
from PIL import Image
from playwright.sync_api import sync_playwright, expect

BASE = os.environ['CAMPUS_BASE'].rstrip('/')
assert os.environ.get('CAMPUS_TEST_ISOLATED') == '1' and urlparse(BASE).hostname in ('127.0.0.1','localhost')
HDR = {'X-CSRF-Guard':'1','Origin':BASE}
MISS = '量子蜂巢幽灵超导矿石ZXQBAbd9655125的制造规范是什么'
STAMP = secrets.token_hex(3).upper()
PASSWORD = 'AiBoundary9#' + secrets.token_hex(8)


def go(page, path='/'):
    page.goto(BASE+path, wait_until='domcontentloaded')


def open_panel(page):
    page.get_by_title('智能客服 (v3)').click()
    panel=page.locator('.chat-panel')
    expect(panel).to_be_visible()
    return panel


def clear(panel): panel.get_by_role('button',name='清空',exact=True).click()


def start(panel, text):
    panel.locator('.chat-input input').fill(text)
    panel.get_by_role('button',name='发送',exact=True).click()
    return panel.locator('.message.ai').last


def complete(panel, text):
    msg=start(panel,text)
    expect(panel.get_by_role('button',name='发送',exact=True)).to_be_visible(timeout=35000)
    return msg


def ok(response):
    assert response.ok, (response.status,response.text()[:800])
    data=response.json()
    assert data.get('success',True), data
    return data


def post(ctx,path,body=None,**kw):
    return ctx.request.post(BASE+path,headers=HDR,**({'data':body} if body is not None else {}),**kw)


def login(ctx,account,pwd): return ok(post(ctx,'/api/login',form={'stuid':account,'password':pwd}))['user']


def register(ctx,suffix):
    name='BFX'+suffix+STAMP
    ok(post(ctx,'/api/register',form={'stuid':name,'username':'合成'+suffix+STAMP,'password':PASSWORD}))
    return login(ctx,name,PASSWORD)


def main():
    with sync_playwright() as pw:
        browser=pw.chromium.launch(channel=os.environ.get('PLAYWRIGHT_BROWSER_CHANNEL','chrome') or None,headless=True)
        context=browser.new_context(viewport={'width':1280,'height':850}); page=context.new_page()
        health=ok(context.request.get(BASE+'/api/ai/health'))
        assert health['ready'] and health['embedding']['mode']=='tfidf' and health['llm']['mode']=='extractive',health
        go(page); panel=open_panel(page); requests=[]
        page.on('request',lambda r:requests.append(r.post_data_json) if r.url.endswith('/api/ai/chat/stream') else None)
        clear(panel); msg=complete(panel,'可以转到我的微信零钱吗')
        expect(msg).to_contain_text('仅模拟交易状态'); expect(msg).to_contain_text('请先登录'); expect(msg.locator('.knowledge-source')).to_have_count(0)
        print('PASS guest financial capability disclosed through real SSE, no sources',flush=True)
        clear(panel); msg=complete(panel,MISS); expect(msg).to_contain_text('没有找到足够相关的内容'); expect(msg.locator('.knowledge-source')).to_have_count(0)
        clear(panel); msg=complete(panel,'怎么发布闲置'); expect(msg.locator('.knowledge-source').first).to_be_visible()
        print('PASS exact former misrecall refused; positive topic sources retained',flush=True)
        clear(panel); field=panel.locator('.chat-input input'); field.fill('界'*501); expect(panel.locator('.question-limit')).to_contain_text('最多 500 字'); expect(panel.get_by_role('button',name='发送',exact=True)).to_be_disabled(); before=len(requests); field.press('Enter'); page.wait_for_timeout(250); assert len(requests)==before
        response=context.request.post(BASE+'/api/ai/chat/stream',headers={**HDR,'Accept':'text/event-stream'},data={'question':'界'*501,'history':[]}); assert response.status==400,(response.status,response.text()); assert 'application/json' in response.headers['content-type']
        field.fill('我的订单'+'🧪'*496); expect(panel.locator('.question-limit')).to_contain_text('500 / 500'); msg=complete(panel,'我的订单'+'🧪'*496); expect(msg).to_contain_text('请先登录')
        print('PASS 500 Unicode CP accepted; 501 no Web request; actual SSE returns structured400',flush=True)
        clear(panel)
        with page.expect_response(lambda r:r.url.endswith('/api/ai/chat/stream')) as response:
            msg=start(panel,'怎么发布闲置')
        # The client cancels its reader after the terminal event. Chromium may
        # not emit requestFinished for that intentional cancellation. The mode
        # tag is set by handleEvent(done), so it directly proves done was read
        # while the typewriter UI is still receiving/rendering buffered text.
        expect(msg.locator('.mode-tag')).to_have_text('资料摘录',timeout=15000)
        stop=panel.get_by_role('button',name='停止',exact=True); expect(stop).to_be_visible(timeout=3000); stop.click()
        expect(panel.get_by_role('button',name='发送',exact=True)).to_be_visible(timeout=1000); expect(msg).to_contain_text('已停止'); expect(msg.locator('.knowledge-source')).to_have_count(0); frozen=msg.inner_text(); page.wait_for_timeout(500); assert msg.inner_text()==frozen
        msg=complete(panel,'怎么退款'); expect(msg).to_contain_text('仅模拟交易状态')
        print('PASS real received-but-buffered SSE stop settles immediately; next request correct',flush=True)
        # Explicit fault injection: first transport stays pending until stopped.
        clear(panel); held=[]
        def hold(route): held.append(route)
        page.route('**/api/ai/chat/stream',hold); msg=start(panel,'怎么发布闲置'); expect(panel.get_by_role('button',name='停止',exact=True)).to_be_visible(); page.wait_for_timeout(150); panel.get_by_role('button',name='停止',exact=True).click(); expect(msg).to_contain_text('已停止'); expect(msg.locator('.knowledge-source')).to_have_count(0)
        for route in held:
            try: route.abort()
            except Exception: pass
        page.unroute('**/api/ai/chat/stream',hold)
        # Explicit controlled first SSE answer >500 CP, then use real backend in next turn.
        clear(panel); long='中'*520
        def long_answer(route):
            events=[{'event':'meta','sources':[]},{'event':'delta','text':long},{'event':'done','mode':'extractive','answer':long,'sources':[]}]
            route.fulfill(status=200,content_type='text/event-stream',body=''.join('data: '+json.dumps(e,ensure_ascii=False)+'\n\n' for e in events))
        page.route('**/api/ai/chat/stream',long_answer); msg=complete(panel,'怎么发布闲置'); assert long in msg.inner_text(); page.unroute('**/api/ai/chat/stream',long_answer)
        msg=complete(panel,'怎么退款'); expect(msg).to_contain_text('仅模拟交易状态'); history=requests[-1]['history']; assert any(h['role']=='assistant' and len(h['content'])==500 for h in history),history
        print('PASS explicit held transport cancellation and long-history next real request',flush=True)
        context.close()
        # Two synthetic users, admin, and two listings: actual Publish/Messages UI.
        seller_ctx=browser.new_context(viewport={'width':1280,'height':850}); buyer_ctx=browser.new_context(viewport={'width':1280,'height':850}); admin=browser.new_context()
        seller=register(seller_ctx,'SELL'); buyer=register(buyer_ctx,'BUY'); login(admin,os.environ['WEB_ADMIN_STUID'],os.environ['WEB_ADMIN_PASSWORD'])
        sp=seller_ctx.new_page(); bp=buyer_ctx.new_page(); go(sp,'/publish')
        button=sp.get_by_role('button',name=re.compile('AI 识别图片并预填')); image=sp.locator('input[type=file]')
        image.set_input_files({'name':'truncated.png','mimeType':'image/png','buffer':b'\x89PNG\r\n\x1a\nAAAA'})
        with sp.expect_response(lambda r:r.url.endswith('/api/ai/vision')) as reply: button.click()
        assert reply.value.status==400,reply.value.text()
        go(sp,'/publish'); good=io.BytesIO(); Image.new('RGB',(8,8)).save(good,'PNG'); sp.get_by_placeholder('请输入商品名称').fill('合成草稿'); sp.locator('input[type=file]').set_input_files({'name':'valid.png','mimeType':'image/png','buffer':good.getvalue()})
        with sp.expect_response(lambda r:r.url.endswith('/api/ai/vision')) as reply: sp.get_by_role('button',name=re.compile('AI 识别图片并预填')).click()
        assert reply.value.ok and not reply.value.json()['available']; expect(sp.get_by_placeholder('请输入商品名称')).to_have_value('合成草稿')
        print('PASS actual Publish vision corrupted PNG400; valid no-key fallback unchanged draft',flush=True)
        ids=[]
        for title,price in [('合成赠送'+STAMP,0),('合成教材'+STAMP,10)]:
            gid=ok(post(seller_ctx,'/api/goods',multipart={'title':title,'category':'图书教材','price':str(price),'description':'本地合成测试教材'}))['goodsId']; ids.append(gid)
            ok(admin.request.put(BASE+'/api/admin/goods/'+str(gid)+'/audit',headers=HDR,data={'approved':True}))
        go(bp,'/messages?goodsId='+str(ids[0])+'&peerId='+str(seller['id']))
        with bp.expect_response(lambda r:r.url.endswith('/api/ai/negotiate'),timeout=15000) as rr: bp.get_by_role('button',name=re.compile('帮我砍价|领取话术')).click()
        data=rr.value.json(); assert data['mode']=='rule'; dialog=bp.get_by_role('dialog',name=re.compile('议价话术|领取话术')); expect(dialog.locator('.script-item')).to_have_count(3); text=dialog.inner_text(); assert '赠送' in text and '超我预算' not in text and '能便宜' not in text
        dialog.get_by_role('button',name='关闭').last.click()
        for actor,target,text in [(buyer_ctx,seller['id'],'明天下午15点在图书馆门口见，可以吗？'),(seller_ctx,buyer['id'],'可以，图书馆门口见。')]:
            ok(post(actor,'/api/messages',{'goodsId':ids[1],'toUserId':target,'content':text}))
        go(bp,'/messages?goodsId='+str(ids[1])+'&peerId='+str(seller['id'])); expect(bp.get_by_text('明天下午15点在图书馆门口见，可以吗？')).to_be_visible(timeout=15000)
        with bp.expect_response(lambda r:r.url.endswith('/api/ai/summarize'),timeout=15000) as rr: bp.get_by_role('button',name='AI 摘要').click()
        data=rr.value.json(); dialog=bp.get_by_role('dialog',name='对话摘要'); expect(dialog).to_contain_text('图书馆'); assert data['stats']['prices']==[] and '15 元' not in dialog.inner_text()
        print('PASS actual Messages free gift logistics and nonmonetary meeting-time summary',flush=True)
        misses=ok(admin.request.get(BASE+'/api/ai/ops/stats/misses'))['data']; assert any(x['question']=='其他问题' for x in misses)
        print('PASS actual admin miss list contains sanitized topic from refused guest query',flush=True)
        browser.close()


if __name__=='__main__': main()
