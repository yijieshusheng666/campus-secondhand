"""Production-bundle Chromium regression for customer UI; isolated mock API, not real settlement/DB.
Run npm run build, then python tests/customer_ui.py (Python Playwright + Chrome).
"""
import json
import os
import struct
import threading
import zlib
from http.server import ThreadingHTTPServer
from urllib.parse import urlparse, parse_qs

from playwright.sync_api import sync_playwright, expect
from browser_smoke import Handler, SESSIONS, DIST, login


def png(rgb):
    def chunk(tag, data):
        return struct.pack('!I', len(data)) + tag + data + struct.pack('!I', zlib.crc32(tag + data))
    return (b'\x89PNG\r\n\x1a\n'
            + chunk(b'IHDR', struct.pack('!2I5B', 2, 2, 8, 2, 0, 0, 0))
            + chunk(b'IDAT', zlib.compress((b'\0' + bytes(rgb) * 2) * 2))
            + chunk(b'IEND', b''))


PHOTOS = {'/test-photo/a.png': png([180, 120, 40]), '/test-photo/b.png': png([80, 140, 220])}
ORDERS = []
AI_SEARCH_CALLS = []
UPLOADS = []
WANTED = [
    {'id': 1, 'userId': 1, 'userName': '同学甲', 'title': '只接受赠送', 'category': '不限', 'maxPrice': 0, 'status': '进行中'},
    {'id': 2, 'userId': 1, 'userName': '同学甲', 'title': '预算没有上限', 'category': '不限', 'maxPrice': None, 'status': '进行中'},
]
GOODS = [
    {'id': 7, 'userId': 2, 'title': '两图测试宝贝', 'category': '数码电子', 'price': 25, 'description': '合成数据', 'status': '在售',
     'images': [{'imageUrl': '/test-photo/a.png'}, {'imageUrl': '/test-photo/b.png'}]},
    {'id': 8, 'userId': 2, 'title': '无图宝贝', 'category': '数码电子', 'price': 0, 'description': '合法无图商品', 'status': '在售', 'images': []},
    {'id': 9, 'userId': 2, 'title': '破损图片宝贝', 'category': '数码电子', 'price': 11, 'description': '用于测试重复加载失败',
     'status': '在售', 'images': [{'imageUrl': '/test-photo/missing1.png'}, {'imageUrl': '/test-photo/missing2.png'}, {'imageUrl': '/test-photo/b.png'}]},
]


class CustomerHandler(Handler):
    def do_GET(self):
        parsed = urlparse(self.path)
        path = parsed.path
        if path in PHOTOS:
            return self.reply(PHOTOS[path], kind='image/png')
        if path.startswith('/test-photo/'):
            return self.reply(b'Missing', 404, kind='text/plain')
        if path == '/api/categories':
            return self.reply([{'name': '数码电子', 'emoji': '📱'}, {'name': '图书资料', 'emoji': '📚'}])
        if path == '/api/ai/search':
            AI_SEARCH_CALLS.append(parsed.query)
            return self.reply({'success': False, 'message': 'Too many requests'}, 429)
        if path == '/api/goods':
            params = parse_qs(parsed.query)
            category = params.get('category', [None])[0]
            keyword = params.get('keyword', [None])[0]
            return self.reply([g for g in GOODS if (not category or g['category'] == category)
                               and (not keyword or keyword in g['title'])])
        if path.startswith('/api/goods/') and path.rsplit('/', 1)[1].isdigit():
            goods = next((g for g in GOODS if str(g['id']) == path.rsplit('/', 1)[1]), None)
            return self.reply(goods or {'success': False}, 200 if goods else 404)
        if path == '/api/users/2':
            return self.reply({'id': 2, 'username': '合成卖家', 'creditScore': 60})
        if path == '/api/messages':
            return self.reply([])
        if path in ('/api/wanted', '/api/wanted/open'):
            return self.reply({'success': True, 'data': WANTED})
        return super().do_GET()

    def do_POST(self):
        path = urlparse(self.path).path
        if path not in ('/api/orders', '/api/goods', '/api/ai/moderate', '/api/wanted/1/close'):
            return super().do_POST()
        raw = self.rfile.read(int(self.headers.get('Content-Length', '0')))
        assert self.headers.get('X-CSRF-Guard') == '1'
        assert SESSIONS.get(self.session())
        if path == '/api/orders':
            ORDERS.append(json.loads(raw))
            return self.reply({'success': True, 'message': '订单待付款', 'orderId': 11})
        if path == '/api/goods':
            UPLOADS.append(raw)
            return self.reply({'success': True, 'goodsId': 10})
        if path == '/api/ai/moderate':
            return self.reply({'level': 'pass'})
        WANTED[0]['status'] = '已关闭'
        return self.reply({'success': True, 'message': '求购已关闭'})


def check_loaded(locator):
    expect(locator).to_be_visible()
    locator.page.wait_for_function(
        '(img) => img.complete && img.naturalWidth > 0', arg=locator.element_handle())


def main():
    assert (DIST / 'index.html').exists(), 'Run npm run build first'
    server = ThreadingHTTPServer(('127.0.0.1', 0), CustomerHandler)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    base = f'http://127.0.0.1:{server.server_port}'
    try:
        with sync_playwright() as p:
            browser = p.chromium.launch(channel=os.environ.get('PLAYWRIGHT_BROWSER_CHANNEL', 'chrome') or None, headless=True)
            context = browser.new_context(viewport={'width': 1280, 'height': 850})
            page = context.new_page()
            errors = []
            page.on('pageerror', lambda e: errors.append(str(e)))
            page.goto(base)
            card = page.locator('.goods-card').filter(has_text='两图测试宝贝')
            expect(card).to_be_visible()
            category = page.get_by_role('button', name='数码电子', exact=True)
            category.focus()
            category.press('Space')
            expect(category).to_have_attribute('aria-pressed', 'true')
            page.get_by_role('button', name='图书资料', exact=True).press('Enter')
            expect(card).to_have_count(0)
            page.get_by_role('button', name='全部', exact=True).press('Enter')
            expect(card).to_be_visible()

            card.get_by_role('button', name='两图测试宝贝', exact=True).press('Enter')
            detail = page.get_by_role('dialog', name='宝贝详情')
            expect(detail).to_be_visible()
            photo = detail.locator('.detail-img')
            check_loaded(photo)
            expect(photo).to_have_attribute('src', '/test-photo/a.png')
            detail.get_by_role('button', name='查看第 2 张图片').press('Enter')
            expect(photo).to_have_attribute('src', '/test-photo/b.png')
            check_loaded(photo)
            expect(detail.locator('.gallery-position')).to_have_text('2 / 2')
            detail.get_by_role('button', name='关闭', exact=True).click()
            expect(detail).not_to_be_visible()

            no_photo = page.locator('.goods-card').filter(has_text='无图宝贝')
            check_loaded(no_photo.locator('.gc-img'))
            assert no_photo.locator('.gc-img').get_attribute('src').startswith('data:image/svg+xml')
            no_photo.get_by_role('button', name='无图宝贝', exact=True).click()
            check_loaded(photo)
            expect(detail.locator('.gallery-thumbnail')).to_have_count(0)
            detail.get_by_role('button', name='关闭', exact=True).click()
            expect(detail).not_to_be_visible()

            page.locator('.goods-card').filter(has_text='破损图片宝贝').get_by_role('button', name='破损图片宝贝', exact=True).click()
            expect(photo).to_have_class('detail-img img-fallback')
            check_loaded(photo)
            detail.get_by_role('button', name='查看第 2 张图片').click()
            page.wait_for_function('(img) => img.src.startsWith("data:image/svg+xml") && img.naturalWidth > 0', arg=photo.element_handle())
            detail.get_by_role('button', name='查看第 3 张图片').click()
            expect(photo).to_have_attribute('src', '/test-photo/b.png')
            check_loaded(photo)
            detail.get_by_role('button', name='关闭', exact=True).click()
            expect(detail).not_to_be_visible()
            print('PASS keyboard controls, all gallery images, zero/broken image placeholders')

            search = page.get_by_placeholder('搜校园好物', exact=False)
            search.fill('两图')
            search.press('Enter')
            expect(page.locator('.sm-tag')).to_contain_text('关键词匹配')
            expect(card).to_be_visible()
            search.fill('无图')
            search.press('Enter')
            expect(page.locator('.goods-card').filter(has_text='无图宝贝')).to_be_visible()
            expect(card).to_have_count(0)
            assert len(AI_SEARCH_CALLS) == 1
            expect(page.locator('.sm-tag')).to_contain_text('关键词匹配')
            search.fill('')
            search.press('Enter')
            expect(card).to_be_visible()
            print('PASS one AI 429 enters cooldown, subsequent search remains keyword-only')

            card.get_by_role('button', name='我想要').click()
            expect(page.get_by_role('button', name='登录', exact=True)).to_be_visible()
            redirect = parse_qs(urlparse(page.url).query)['redirect'][0]
            assert parse_qs(urlparse(redirect).query) == {'goodsId': ['7'], 'action': ['buy']}
            login(page, 'student')
            checkout = page.get_by_role('dialog', name='确认订单')
            expect(checkout).to_be_visible()
            expect(checkout.get_by_text('两图测试宝贝')).to_be_visible()
            expect(checkout.get_by_text('不发生真实扣款', exact=False)).to_be_visible()
            expect(checkout.get_by_role('button', name='创建订单')).to_be_visible()
            assert not ORDERS
            checkout.get_by_placeholder('收货人').fill('合成收货人')
            checkout.get_by_placeholder('联系电话').fill('1234567890')
            checkout.get_by_placeholder('详细地址').fill('合成校园地址')
            checkout.get_by_role('button', name='创建订单').click()
            expect(checkout).not_to_be_visible()
            assert len(ORDERS) == 1 and ORDERS[0]['goodsId'] == 7
            assert not urlparse(page.url).query
            print('PASS guest purchase survives login, no automatic order, explicit simulation disclosure')

            other = browser.new_context()
            other_page = other.new_page()
            other_page.goto(base)
            other_page.locator('.goods-card').filter(has_text='两图测试宝贝').get_by_role('button', name='聊一聊').click()
            expect(other_page.get_by_role('button', name='登录', exact=True)).to_be_visible()
            login(other_page, 'student')
            expect(other_page.locator('.chat-peer')).to_contain_text('合成卖家')
            assert parse_qs(urlparse(other_page.url).query) == {'goodsId': ['7'], 'peerId': ['2']}
            assert len(ORDERS) == 1
            other.close()
            print('PASS guest contact survives login and selects the current seller')

            page.goto(base + '/wanted')
            expect(page.locator('.wanted-item').filter(has_text='只接受赠送')).to_contain_text('预算 ¥0')
            expect(page.locator('.wanted-item').filter(has_text='预算没有上限')).to_contain_text('预算 不限')
            page.goto(base + '/wanted/square')
            expect(page.locator('.wanted-item').filter(has_text='只接受赠送')).to_contain_text('预算 ¥0')
            expect(page.locator('.wanted-item').filter(has_text='预算没有上限')).to_contain_text('预算 不限')
            page.goto(base + '/wanted')
            page.locator('.wanted-item').filter(has_text='只接受赠送').get_by_role('button', name='关闭求购').click()
            expect(page.get_by_role('button', name='确认关闭')).to_be_visible()
            page.get_by_role('button', name='取消', exact=True).click()
            assert WANTED[0]['status'] == '进行中'
            print('PASS two views distinguish zero/unlimited, localized cancellation makes no change')

            page.goto(base + '/publish')
            image_input = page.locator('input[type=file]')
            expect(image_input).to_have_attribute('multiple', '')
            expect(image_input).to_be_enabled()
            a = {'name': 'one.png', 'mimeType': 'image/png', 'buffer': PHOTOS['/test-photo/a.png']}
            b = {'name': 'two.png', 'mimeType': 'image/png', 'buffer': PHOTOS['/test-photo/b.png']}
            bad = {'name': 'bad.txt', 'mimeType': 'text/plain', 'buffer': b'not an image'}
            items = page.locator('.el-upload-list__item')
            image_input.set_input_files([a, b])
            expect(items).to_have_count(2)
            image_input.set_input_files([bad, a])
            expect(items).to_have_count(3)
            expect(page.locator('.el-message__content').get_by_text('仅支持非空 JPEG', exact=False)).to_be_visible()
            image_input.set_input_files([a,b,a,b])
            expect(page.get_by_text('最多上传6张图片，请减少', exact=False)).to_be_visible()
            expect(items).to_have_count(3)
            image_input.set_input_files([a,b,a])
            expect(items).to_have_count(6)
            page.get_by_placeholder('请输入商品名称').fill('六图回归商品')
            page.get_by_placeholder('请输入出售价格').fill('0')
            page.get_by_placeholder('详细描述商品成色、使用情况等').fill('合成回归说明')
            page.get_by_role('button', name='提交发布').click()
            page.wait_for_url(base + '/user')
            assert len(UPLOADS) == 1
            assert UPLOADS[0].count(b'name="images"') == 6
            assert b'name="images"; filename="image0.png"' in UPLOADS[0]
            assert b'bad.txt' not in UPLOADS[0]
            print('PASS simultaneous multi-file selection, rejected neighbour, six limit and multipart upload')

            page.set_viewport_size({'width': 375, 'height': 800})
            page.goto(base)
            page.locator('.goods-card').filter(has_text='两图测试宝贝').get_by_role('button', name='两图测试宝贝', exact=True).click()
            expect(detail.locator('.gallery-thumbnail')).to_have_count(2)
            assert page.evaluate('document.documentElement.scrollWidth <= window.innerWidth')
            print('PASS basic narrow-screen gallery')
            assert not errors, errors
            context.close()
            browser.close()
    finally:
        server.shutdown()
        server.server_close()


if __name__ == '__main__':
    main()
