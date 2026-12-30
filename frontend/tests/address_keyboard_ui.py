"""Production bundle browser test on isolated local mock HTTP only.
Run npm run build, then python tests/address_keyboard_ui.py.
"""
import os
import tempfile
import threading
from pathlib import Path
from http.server import ThreadingHTTPServer
from playwright.sync_api import sync_playwright,expect
from browser_smoke import DIST, login
from customer_ui import CustomerHandler, ORDERS
from address_keyboard_helpers import address_workflow,expiry_after_refresh_logout,THIRD


def main():
    assert (DIST/'index.html').exists()
    server=ThreadingHTTPServer(('127.0.0.1',0),CustomerHandler)
    threading.Thread(target=server.serve_forever,daemon=True).start()
    base=f'http://127.0.0.1:{server.server_port}'
    out=Path(tempfile.mkdtemp(prefix='campus-address-ui-'))
    try:
        with sync_playwright() as p:
            browser=p.chromium.launch(channel=os.environ.get('PLAYWRIGHT_BROWSER_CHANNEL','chrome') or None,headless=True)
            context=browser.new_context(viewport={'width':1440,'height':900})
            page=context.new_page()
            errors=[]
            page.on('pageerror',lambda e:errors.append(str(e)))
            page.goto(base+'/login');login(page,'student');page.wait_for_url(base+'/')
            ORDERS.clear()
            payload=address_workflow(page,base,'两图测试宝贝',lambda s:print('PASS '+s,flush=True),out)
            assert len(ORDERS)==1 and all(ORDERS[0][k]==THIRD[k] for k in THIRD)
            expiry_after_refresh_logout(page,base,lambda s:print('PASS '+s,flush=True),lambda:login(page,'student'))
            assert not errors,errors
            context.close();browser.close()
    finally:server.shutdown();server.server_close()


if __name__=='__main__':
    main()
