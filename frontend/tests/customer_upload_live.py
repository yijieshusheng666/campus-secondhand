"""Real loopback-only browser/Java/MySQL image contract and avatar regression.
Requires an explicitly disposable test stack. Uses one random synthetic account.
No payments, external model calls, or production credentials.
"""
from __future__ import annotations
import json
import os
import secrets
import struct
import tempfile
import zlib
from pathlib import Path
from urllib.parse import urlparse
from playwright.sync_api import sync_playwright, expect

MIB = 1024 * 1024
POLICY = {'maxImageCount': 6, 'maxImageBytes': 5*MIB, 'maxTotalBytes': 9*MIB}
MIME = {'image/jpeg', 'image/png', 'image/gif'}


def png_exact(size=None, rgb=(30, 80, 180)):
    """A real small PNG with a valid tEXt chunk padded to exactly the requested byte count."""
    def chunk(tag, data):
        return struct.pack('!I', len(data)) + tag + data + struct.pack('!I', zlib.crc32(tag + data))
    base = (b'\x89PNG\r\n\x1a\n' + chunk(b'IHDR', struct.pack('!2I5B', 16, 16, 8, 2, 0, 0, 0))
            + chunk(b'IDAT', zlib.compress((b'\0' + bytes(rgb) * 16) * 16)) + chunk(b'IEND', b''))
    if size is None:
        return base
    prefix = b'Comment\0'
    padding_size = size - len(base) - 12 - len(prefix)
    assert padding_size >= 0
    result = base[:-12] + chunk(b'tEXt', prefix + b'x' * padding_size) + base[-12:]
    assert len(result) == size
    return result


def img(name, buffer, mime='image/png'):
    return {'name': name, 'mimeType': mime, 'buffer': buffer}


def multipart(title, images):
    boundary = 'campus-boundary-' + secrets.token_hex(12)
    parts = []
    for k, value in {'title': title, 'category': '图书教材', 'price': '0', 'description': '自动化合成图片'}.items():
        parts.append(f'--{boundary}\r\nContent-Disposition: form-data; name="{k}"\r\n\r\n{value}\r\n'.encode())
    for photo in images:
        parts.append((f'--{boundary}\r\nContent-Disposition: form-data; name="images"; filename="{photo["name"]}"\r\n'
                      f'Content-Type: {photo["mimeType"]}\r\n\r\n').encode() + photo['buffer'] + b'\r\n')
    parts.append(f'--{boundary}--\r\n'.encode())
    return b''.join(parts), {'Content-Type': 'multipart/form-data; boundary=' + boundary, 'X-CSRF-Guard': '1'}


def button(page, name):
    return page.get_by_role('button', name=name, exact=True)


def register_login(page, base, account, password):
    page.goto(base + '/login')
    page.get_by_role('tab', name='用户注册').click()
    page.get_by_placeholder('请输入用户名').filter(visible=True).fill('上传边界复验')
    page.get_by_placeholder('请输入学号').filter(visible=True).fill(account)
    page.get_by_placeholder('请输入密码').filter(visible=True).fill(password)
    with page.expect_response(lambda r:r.request.method == 'POST' and urlparse(r.url).path == '/api/register') as reply:
        button(page, '注册').click()
    assert reply.value.ok and reply.value.json()['success']
    page.get_by_placeholder('请输入学号').filter(visible=True).fill(account)
    page.get_by_placeholder('请输入密码').filter(visible=True).fill(password)
    with page.expect_response(lambda r:r.request.method == 'POST' and urlparse(r.url).path == '/api/login') as reply:
        button(page, '登录').click()
    assert reply.value.ok and reply.value.json()['success']
    page.wait_for_url(base + '/')


def avatar_keyboard(page):
    # Native radio group: Tab focus and Space/arrow selection, no custom click-only pseudo-buttons.
    button(page, '更换头像').click()
    dialog = page.get_by_role('dialog', name='更换头像')
    group = dialog.get_by_role('group', name='选择头像')
    radios = group.get_by_role('radio')
    expect(radios).to_have_count(4)
    first = radios.first
    first.focus()
    expect(first).to_be_focused()
    first.press('Space')
    expect(first).to_be_checked()
    for _ in range(3):
        page.keyboard.press('ArrowRight')
    last = group.get_by_role('radio', name='毕业生')
    expect(last).to_be_focused()
    expect(last).to_be_checked()
    assert group.locator('.avatar-option').last.evaluate('(x) => getComputedStyle(x).outlineStyle') == 'solid'
    with page.expect_response(lambda r:r.request.method == 'POST' and urlparse(r.url).path == '/api/user/update') as reply:
        button(dialog, '保存').click()
    assert reply.value.ok and reply.value.json()['success']
    expect(dialog).not_to_be_visible()


def publish_fields(page, base, title):
    page.goto(base + '/publish')
    expect(page.get_by_text('总计不超过9 MiB', exact=False).first).to_be_visible()
    expect(page.locator('input[type=file]')).to_be_enabled()
    page.get_by_placeholder('请输入商品名称').fill(title)
    page.locator('.el-select').first.click()
    page.locator('.el-select-dropdown__item:visible').filter(has_text='图书教材').first.click()
    page.get_by_placeholder('请输入出售价格').fill('0')
    page.get_by_placeholder('详细描述商品成色、使用情况等').fill('自动化合成图片测试，不含真实个人资料')


def server_reject(page, base, title, photos, expected):
    body, headers = multipart(title, photos)
    response = page.request.post(base + '/api/goods', data=body, headers=headers, timeout=45000)
    assert response.status == 400, (response.status, response.text())
    assert response.json()['success'] is False
    assert expected in response.json()['message'], response.json()
    return response.status


def main():
    assert os.environ.get('CAMPUS_TEST_ISOLATED') == '1', 'Only use an explicitly disposable database'
    base = os.environ['CAMPUS_BASE'].rstrip('/')
    parsed = urlparse(base)
    assert parsed.scheme in ('http','https') and parsed.hostname == '127.0.0.1' and parsed.port and not parsed.path and not parsed.query
    out = Path(os.environ.get('CAMPUS_TEST_ARTIFACTS') or tempfile.mkdtemp(prefix='campus-upload-regression-'))
    out.mkdir(parents=True, exist_ok=True)
    results = []
    def record(message):
        results.append(message)
        print('PASS ' + message, flush=True)
        (out/'upload-avatar-results.json').write_text(json.dumps(results, ensure_ascii=False, indent=2), encoding='utf-8')
    account = 'UPB' + secrets.token_hex(6)
    password = 'Aa9' + secrets.token_urlsafe(18)
    tag = secrets.token_hex(4)
    with sync_playwright() as p:
        browser = p.chromium.launch(channel=os.environ.get('PLAYWRIGHT_BROWSER_CHANNEL', 'chrome') or None, headless=True)
        context = browser.new_context(viewport={'width':1280,'height':850})
        page = context.new_page()
        errors = []
        page.on('pageerror', lambda e:errors.append(str(e)))
        try:
            assert page.request.get(base+'/api/goods/upload-policy').status == 401
            register_login(page,base,account,password)
            response = page.request.get(base+'/api/goods/upload-policy')
            assert response.ok
            limit = response.json()
            assert {k:limit[k] for k in POLICY} == POLICY and set(limit['allowedMimeTypes']) == MIME, limit
            record('服务器上传规则鉴权与6张/单5MiB/总9MiB/MIME精确一致')
            page.goto(base+'/user')
            avatar_keyboard(page)
            page.reload()
            me=page.request.get(base+'/api/auth/me').json()['user']
            assert me['avatar']=='avatar-4'
            button(page,'更换头像').click()
            dialog=page.get_by_role('dialog',name='更换头像')
            expect(dialog.get_by_role('radio',name='毕业生')).to_be_checked()
            button(dialog,'取消').click()
            record('头像单选键盘 Space/ArrowRight、焦点可见及真实刷新持久化')

            five=img('five.png',png_exact(5*MIB))
            four=img('four.png',png_exact(4*MIB,(120,50,20)))
            over=img('over.png',png_exact(4*MIB+1,(20,120,50)))
            title='上传限额回归'+tag
            publish_fields(page,base,title)
            upload=page.locator('input[type=file]')
            items=page.locator('.el-upload-list__item')
            # Same selection order: reject the second file when total exceeds exactly one byte.
            upload.set_input_files([five,over])
            expect(items).to_have_count(1)
            expect(page.locator('.el-message:visible').filter(has_text='总计不超过9 MiB')).to_be_visible()
            upload.set_input_files([four])
            expect(items).to_have_count(2)
            with page.expect_response(lambda r:r.request.method=='POST' and urlparse(r.url).path=='/api/goods',timeout=45000) as reply:
                button(page,'提交发布').click()
            assert reply.value.ok and reply.value.json()['success'],(reply.value.status,reply.value.text())
            gid=reply.value.json()['goodsId']
            page.wait_for_url(base+'/user')
            stored=page.request.get(base+'/api/goods/'+str(gid)).json()
            assert stored['status']=='待审核' and len(stored['images'])==2
            record('浏览器真实PNG总9MiB+1字节拦截，精确5+4MiB通过Java/MySQL并保存两张图')

            before={g['id'] for g in page.request.get(base+'/api/goods/mine').json()}
            server_reject(page,base,'总量超限'+tag,[five,over],'9 MiB')
            server_reject(page,base,'单图超限'+tag,[img('large.png',png_exact(5*MIB+1))],'5 MiB')
            server_reject(page,base,'空文件'+tag,[img('empty.png',b'')],'不能为空')
            server_reject(page,base,'错误格式'+tag,[img('bad.txt',b'no image','text/plain')],'JPEG/PNG/GIF')
            server_reject(page,base,'数量超限'+tag,[img(f'tiny{i}.png',png_exact()) for i in range(7)],'最多上传6张')
            after={g['id'] for g in page.request.get(base+'/api/goods/mine').json()}
            assert before==after
            record('真实后端绕过前端也拒绝总量+1、单图+1、空文件、MIME、7张，未新增商品')

            # A fake image with plausible MIME passes cheap UI precheck but is rejected by actual decode.
            publish_fields(page,base,'伪造图片回归'+tag)
            page.locator('input[type=file]').set_input_files(img('fake.png',b'not a valid png'))
            with page.expect_response(lambda r:r.request.method=='POST' and urlparse(r.url).path=='/api/goods',timeout=30000) as reply:
                button(page,'提交发布').click()
            assert reply.value.status==400
            toasts=page.locator('.el-message--error:visible')
            expect(toasts).to_have_count(1)
            expect(toasts.first).to_contain_text('不是有效图片')
            expect(page.get_by_text('网络错误，请检查后端服务是否启动',exact=True)).to_have_count(0)
            page.screenshot(path=str(out/'upload-business-error.png'))
            record('实际图片解码400只显示一条正确业务错误，不显示虚假网络错误')

            # Real network failure UI path, explicitly injected for one guarded mutation only.
            publish_fields(page,base,'断网回归'+tag)
            expect(page.locator('.el-message--error:visible')).to_have_count(0)
            def abort_post(route):
                if route.request.method=='POST':route.abort('failed')
                else:route.continue_()
            page.route('**/api/goods',abort_post)
            try:
                button(page,'提交发布').click()
                errors_ui=page.locator('.el-message--error:visible')
                expect(errors_ui).to_have_count(1)
                expect(errors_ui.first).to_contain_text('网络连接失败')
                expect(button(page,'提交发布')).to_be_enabled()
            finally:
                page.unroute('**/api/goods',abort_post)
            record('一次隔离网络故障只显示一条真实网络错误，提交按钮恢复可用')
            assert not errors,errors
        finally:
            context.close();browser.close()


if __name__=='__main__':
    main()
