"""Focused production-bundle browser tests; local mock HTTP, no Java/MySQL claim.
The counterpart customer_upload_live.py verifies the same boundary with actual Java.
"""
import json
import os
import threading
from http.server import ThreadingHTTPServer
from urllib.parse import urlparse
from playwright.sync_api import sync_playwright, expect
from browser_smoke import DIST, SESSIONS, login
from customer_ui import CustomerHandler
from customer_upload_live import POLICY, MIME, MIB, avatar_keyboard, png_exact, img, publish_fields, button

UPLOADS = []


class UploadHandler(CustomerHandler):
    def do_GET(self):
        path = urlparse(self.path).path
        if path == '/api/goods/upload-policy':
            return self.reply({**POLICY, 'allowedMimeTypes': sorted(MIME)})
        if path == '/api/categories':
            return self.reply([{'name': '图书教材', 'emoji': '📚'}])
        return super().do_GET()

    def do_POST(self):
        path = urlparse(self.path).path
        if path not in ('/api/user/update', '/api/goods'):
            return super().do_POST()
        raw = self.rfile.read(int(self.headers.get('Content-Length', '0')))
        assert self.headers.get('X-CSRF-Guard') == '1'
        user = SESSIONS.get(self.session())
        assert user
        if path == '/api/user/update':
            value = json.loads(raw)
            assert value == {'avatar': 'avatar-4'}
            user['avatar'] = value['avatar']
            return self.reply({'success': True})
        if b'not a valid png' in raw:
            return self.reply({'success': False, 'message': '不是有效图片'}, 400)
        UPLOADS.append(raw)
        return self.reply({'success': True, 'goodsId': 11})


def main():
    assert (DIST / 'index.html').exists()
    server = ThreadingHTTPServer(('127.0.0.1', 0), UploadHandler)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    base = f'http://127.0.0.1:{server.server_port}'
    try:
        with sync_playwright() as p:
            browser=p.chromium.launch(channel=os.environ.get('PLAYWRIGHT_BROWSER_CHANNEL','chrome') or None,headless=True)
            context=browser.new_context(viewport={'width':1280,'height':850})
            page=context.new_page()
            errors=[]
            page.on('pageerror', lambda e:errors.append(str(e)))
            page.goto(base+'/login')
            login(page,'student')
            page.wait_for_url(base+'/')
            page.goto(base+'/user')
            avatar_keyboard(page)
            page.reload()
            button(page,'更换头像').click()
            dialog=page.get_by_role('dialog',name='更换头像')
            expect(dialog.get_by_role('radio',name='毕业生')).to_be_checked()
            button(dialog,'取消').click()
            print('PASS native avatar keyboard selection, focus state and persistence')

            five=img('five.png',png_exact(5*MIB))
            four=img('four.png',png_exact(4*MIB))
            over=img('over.png',png_exact(4*MIB+1))
            # Simulate a deployment tightening its server limit; the Web help and selection both follow it.
            def stricter(route):
                route.fulfill(json={**POLICY,'maxTotalBytes':8*MIB,'allowedMimeTypes':sorted(MIME)})
            page.route('**/api/goods/upload-policy',stricter)
            page.goto(base+'/publish')
            upload=page.locator('input[type=file]')
            expect(page.get_by_text('总计不超过8 MiB',exact=False)).to_be_visible()
            expect(upload).to_be_enabled()
            upload.set_input_files([five,four])
            expect(page.locator('.el-upload-list__item')).to_have_count(1)
            page.unroute('**/api/goods/upload-policy',stricter)
            print('PASS actual policy response changes help and file selection bound')

            publish_fields(page,base,'实际字节数回归')
            upload=page.locator('input[type=file]')
            items=page.locator('.el-upload-list__item')
            upload.set_input_files([five,over])
            expect(items).to_have_count(1)
            expect(page.locator('.el-message:visible').filter(has_text='总计不超过9 MiB')).to_be_visible()
            upload.set_input_files([four])
            expect(items).to_have_count(2)
            button(page,'提交发布').click()
            page.wait_for_url(base+'/user')
            assert len(UPLOADS)==1 and UPLOADS[0].count(b'name="images"')==2
            assert len(UPLOADS[0])>=9*MIB and len(UPLOADS[0])<10*MIB
            print('PASS actual PNG bytes: 9MiB+1 rejected, exact9MiB sent under transport bound')

            publish_fields(page,base,'业务错误回归')
            page.locator('input[type=file]').set_input_files(img('fake.png',b'not a valid png'))
            with page.expect_response(lambda r:r.request.method=='POST' and urlparse(r.url).path=='/api/goods') as reply:
                button(page,'提交发布').click()
            assert reply.value.status==400
            toasts=page.locator('.el-message--error:visible')
            expect(toasts).to_have_count(1)
            expect(toasts.first).to_contain_text('不是有效图片')
            expect(page.get_by_text('网络错误，请检查后端服务是否启动',exact=True)).to_have_count(0)
            print('PASS HTTP400 displays one business error only')

            publish_fields(page,base,'网络错误回归')
            expect(page.locator('.el-message--error:visible')).to_have_count(0)
            def abort_post(route):
                if route.request.method=='POST':route.abort('failed')
                else:route.continue_()
            page.route('**/api/goods',abort_post)
            button(page,'提交发布').click()
            expect(toasts).to_have_count(1)
            expect(toasts.first).to_contain_text('网络连接失败')
            expect(button(page,'提交发布')).to_be_enabled()
            page.unroute('**/api/goods',abort_post)
            print('PASS connection failure displays one true network error and restores controls')

            publish_fields(page,base,'代理超限回归')
            expect(page.locator('.el-message--error:visible')).to_have_count(0)
            def too_large(route):
                if route.request.method=='POST':
                    route.fulfill(status=413,content_type='text/html',body='payload too large')
                else: route.continue_()
            page.route('**/api/goods',too_large)
            button(page,'提交发布').click()
            expect(toasts).to_have_count(1)
            expect(toasts.first).to_contain_text('上传内容过大')
            page.unroute('**/api/goods',too_large)
            print('PASS proxy 413 HTML reports size error, not network error')
            assert not errors,errors
            context.close()
            browser.close()
    finally:
        server.shutdown();server.server_close()


if __name__=='__main__':
    main()
