"""Shared UI workflow for keyboard-operable temporary addresses.

Both mock and real suites call this through actual Chromium. Only synthetic
address fields are used; browser storage must not retain any of them.
"""
import re
from urllib.parse import urlparse
from playwright.sync_api import expect

FIRST = {'receiver':'合成收货甲','phone':'123456','address':'合成甲址'+'X'*180}
EDITED = {'receiver':'合成编辑甲','phone':'123456','address':FIRST['address']}
SECOND = {'receiver':'合成收货乙','phone':'1234567890','address':'合成乙址'}
THIRD = {'receiver':'合成收货丙','phone':'123456789012','address':'合成丙址'}


def btn(scope, name):
    return scope.get_by_role('button', name=name, exact=True)


def temp_dialog(page):
    btn(page, '临时收货地址').click()
    dialog=page.get_by_role('dialog', name='临时收货地址')
    expect(dialog).to_be_visible()
    return dialog


def fill(dialog, address):
    dialog.get_by_placeholder('收货人').fill(address['receiver'])
    dialog.get_by_placeholder('联系电话').fill(address['phone'])
    dialog.get_by_placeholder('详细地址').fill(address['address'])


def save(dialog, address):
    fill(dialog,address)
    btn(dialog,'暂存地址').click()


def edit_button(dialog, number):
    return dialog.get_by_role('button',name=re.compile('编辑第'+str(number)+'条临时地址'))


def delete_button(dialog, number):
    return btn(dialog,'删除第'+str(number)+'条临时地址')


def assert_no_horizontal_overflow(page, dialog):
    assert page.evaluate('document.documentElement.scrollWidth <= window.innerWidth+1')
    b=dialog.bounding_box()
    assert b and b['x'] >= -1 and b['x']+b['width'] <= page.viewport_size['width']+1,b
    for control in dialog.locator('.address-edit-button, .address-delete-button, .address-choice-row').all():
        control.scroll_into_view_if_needed()
        r=control.bounding_box()
        assert r and r['x'] >= -1 and r['x']+r['width'] <= page.viewport_size['width']+1,r


def route_mutation(request):
    return urlparse(request.url).path.startswith('/api/') and request.method in ('POST','PUT','PATCH','DELETE')


def address_workflow(page, base, goods_title, report, screenshot_dir=None):
    """Real keyboard edit, delete, radio selection, exact one explicit order, privacy checks."""
    mutations=[]
    page.on('request',lambda r:mutations.append((urlparse(r.url).path,r.method)) if route_mutation(r) else None)
    page.goto(base+'/user')
    dialog=temp_dialog(page)
    expect(dialog.get_by_text('暂无临时地址',exact=False)).to_be_visible()
    before=len(mutations)
    save(dialog,FIRST)
    expect(dialog.locator('.addr-item')).to_have_count(1)
    new=btn(dialog,'新增另一条临时地址')
    new.focus();new.press('Enter')
    expect(dialog.get_by_placeholder('收货人')).to_be_focused()
    save(dialog,SECOND)
    expect(dialog.locator('.addr-item')).to_have_count(2)
    assert len(mutations)==before,'temporary address created an API mutation'

    # The edit and delete actions are sibling genuine buttons in keyboard tab order.
    first=edit_button(dialog,1)
    first.focus()
    expect(first).to_be_focused()
    page.keyboard.press('Tab')
    expect(delete_button(dialog,1)).to_be_focused()
    page.keyboard.press('Tab')
    expect(edit_button(dialog,2)).to_be_focused()
    page.keyboard.press('Shift+Tab')
    expect(delete_button(dialog,1)).to_be_focused()
    page.keyboard.press('Shift+Tab')
    expect(first).to_be_focused()
    assert first.evaluate('(x)=>getComputedStyle(x).outlineStyle')=='solid'
    first.press('Enter')
    expect(first).to_have_attribute('aria-pressed','true')
    expect(edit_button(dialog,2)).to_have_attribute('aria-pressed','false')
    expect(dialog.get_by_placeholder('收货人')).to_have_value(FIRST['receiver'])
    save(dialog,EDITED)
    expect(dialog.locator('.addr-item')).to_have_count(2)
    expect(first).to_contain_text(EDITED['receiver'])
    assert len(mutations)==before
    report('Tab在独立编辑/删除按钮间正确移动，Enter选择及键盘编辑替换原地址，不写服务器')

    for width in (1440,375,320):
        page.set_viewport_size({'width':width,'height':850})
        assert_no_horizontal_overflow(page,dialog)
        if screenshot_dir:
            page.screenshot(path=str(screenshot_dir/f'address-edit-{width}.png'))
    page.set_viewport_size({'width':1440,'height':900})
    report('长地址在1440/375/320视口可换行，按钮不溢出')

    # Cancel deletion with keyboard, then explicitly confirm. Focus stays in the dialog
    # and the next surviving edit action remains available without accidental selection.
    delete=delete_button(dialog,2)
    delete.focus();delete.press('Space')
    box=page.locator('.el-message-box:visible')
    expect(box).to_be_visible()
    cancel=box.get_by_role('button',name=re.compile('取消|Cancel'))
    expect(cancel).to_be_visible();cancel.focus();cancel.press('Enter')
    expect(box).not_to_be_visible()
    expect(dialog.locator('.addr-item')).to_have_count(2)
    delete=delete_button(dialog,2)
    delete.focus();delete.press('Enter')
    expect(box).to_be_visible()
    confirm=box.locator('.el-button--primary')
    confirm.focus();confirm.press('Enter')
    expect(box).not_to_be_visible()
    expect(dialog.locator('.addr-item')).to_have_count(1)
    expect(edit_button(dialog,1)).to_have_attribute('aria-pressed','true')
    expect(edit_button(dialog,1)).to_be_focused(timeout=5000)
    assert len(mutations)==before
    report('键盘取消删除保留，确认只删除目标并恢复到附近编辑按钮，不误选和不写入服务器')

    new=btn(dialog,'新增另一条临时地址')
    new.focus();new.press('Enter')
    expect(dialog.get_by_placeholder('收货人')).to_be_focused()
    save(dialog,THIRD)
    expect(dialog.locator('.addr-item')).to_have_count(2)
    edit_button(dialog,1).click()
    expect(edit_button(dialog,1)).to_have_attribute('aria-pressed','true')
    expect(dialog.get_by_placeholder('收货人')).to_have_value(EDITED['receiver'])
    # The same tab holds the two addresses; another tab using the same cookie does not.
    other=page.context.new_page()
    try:
        other.goto(base+'/user')
        other_dialog=temp_dialog(other)
        expect(other_dialog.locator('.addr-item')).to_have_count(0)
        expect(dialog.locator('.addr-item')).to_have_count(2)
    finally:
        other.close()
    assert page.evaluate("!JSON.stringify(localStorage).includes('合成编辑甲') && !JSON.stringify(sessionStorage).includes('合成编辑甲')")
    btn(dialog,'关闭').click()
    page.get_by_role('link',name='首页',exact=True).click()
    card=page.locator('.goods-card').filter(has_text=goods_title).first
    expect(card).to_be_visible()
    report('鼠标编辑仍可用、同标签地址保留，另标签/浏览器持久存储不泄露临时地址')

    def open_checkout():
        btn(card,'我想要').click()
        dialog=page.get_by_role('dialog',name='确认订单')
        expect(dialog).to_be_visible()
        group=dialog.get_by_role('group',name='选择临时收货地址')
        radios=group.get_by_role('radio')
        expect(radios).to_have_count(2)
        expect(radios.first).not_to_be_checked()
        expect(radios.last).not_to_be_checked()
        return dialog,radios
    checkout,radios=open_checkout()
    first_radio=radios.first
    first_radio.focus();expect(first_radio).to_be_focused()
    first_radio.press('Space');expect(first_radio).to_be_checked()
    page.keyboard.press('ArrowDown')
    expect(radios.last).to_be_checked();expect(radios.last).to_be_focused()
    expect(first_radio).not_to_be_checked()
    assert radios.last.evaluate('(x)=>getComputedStyle(x.parentElement).outlineStyle')=='solid'
    expect(checkout.locator('.addr-item.selected')).to_have_count(1)
    expect(checkout.locator('.addr-item.selected')).to_contain_text(THIRD['receiver'])
    for width in (1440,375,320):
        page.set_viewport_size({'width':width,'height':850})
        assert_no_horizontal_overflow(page,checkout)
        if screenshot_dir:
            page.screenshot(path=str(screenshot_dir/f'address-checkout-{width}.png'))
    page.set_viewport_size({'width':1440,'height':900})
    assert len([m for m in mutations if m[0]=='/api/orders'])==0
    cancel=btn(checkout,'取消')
    cancel.focus();cancel.press('Enter');expect(checkout).not_to_be_visible()
    assert len([m for m in mutations if m[0]=='/api/orders'])==0
    report('订单临时地址原生单选Space/方向键及可见焦点，320/375/1440通过，取消没有订单写入')

    checkout,radios=open_checkout()
    # Mouse still selects; arrow moves selection from first to second. Explicit submission only.
    checkout.locator('.addr-item').first.click()
    expect(radios.first).to_be_checked()
    radios.first.focus();page.keyboard.press('ArrowDown');expect(radios.last).to_be_checked()
    create=btn(checkout,'创建订单')
    create.focus()
    path=lambda r:r.request.method=='POST' and urlparse(r.url).path=='/api/orders'
    matching_request=lambda r:r.method=='POST' and urlparse(r.url).path=='/api/orders'
    with page.expect_request(matching_request) as req, page.expect_response(path,timeout=30000) as reply:
        create.press('Enter')
    payload=req.value.post_data_json
    assert all(payload[k]==THIRD[k] for k in THIRD),payload
    response=reply.value
    assert response.ok and response.json()['success'],(response.status,response.text())
    expect(checkout).not_to_be_visible()
    assert len([m for m in mutations if m[0]=='/api/orders'])==1
    report('只有明确创建订单才发送选择的第二条地址，真实数据字段与选中地址一致')
    return payload


def expiry_after_refresh_logout(page,base,report,relogin):
    page.goto(base+'/user')
    d=temp_dialog(page)
    expect(d.locator('.addr-item')).to_have_count(0)
    save(d,FIRST)
    expect(d.locator('.addr-item')).to_have_count(1)
    btn(d,'关闭').click()
    page.reload()
    d=temp_dialog(page)
    expect(d.locator('.addr-item')).to_have_count(0)
    save(d,SECOND)
    expect(d.locator('.addr-item')).to_have_count(1)
    btn(d,'关闭').click()
    btn(page,'退出').click()
    box=page.locator('.el-message-box:visible')
    expect(box).to_be_visible()
    btn(box,'确定退出').click()
    page.wait_for_url(base+'/login')
    relogin()
    page.wait_for_url(lambda url:urlparse(url).path!='/login')
    page.goto(base+'/user')
    d=temp_dialog(page)
    expect(d.locator('.addr-item')).to_have_count(0)
    report('刷新以及退出重新登录均清空临时地址；未形成账户地址本')
