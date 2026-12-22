"""Exercise the real guest UI with no live accounts or third-party traffic."""
from playwright.sync_api import sync_playwright
from pathlib import Path
from urllib.parse import urlsplit
out=Path('preview')
out.mkdir(exist_ok=True)
pub=Path("web/public")
with sync_playwright() as pw:
 b=pw.chromium.launch(channel='chrome')
 pg=b.new_page(viewport={'width':390,'height':844},device_scale_factor=3,is_mobile=True,has_touch=True)
 pg.set_default_timeout(10000)
 errors=[];sent=[]
 def route(r):
  u=urlsplit(r.request.url)
  if r.request.method!='GET' or 'script.google' in r.request.url:sent.append(u.hostname)
  if u.hostname=='localhost':
   f=pub/(u.path.lstrip('/') or 'index.html')
   if f.is_file() and pub.resolve() in f.resolve().parents:return r.fulfill(path=str(f))
  if u.hostname=='fonts.googleapis.com':return r.fulfill(content_type='text/css',body='@font-face{font-family:"Bebas Neue";src:local("Bebas Neue")} @font-face{font-family:"Outfit";src:local("DM Sans")}')
  return r.abort()
 pg.route('**/*',route)
 pg.add_init_script('''window.firebase={initializeApp(){},auth:()=>({currentUser:null,onAuthStateChanged(fn){setTimeout(()=>fn(null),10)}}),firestore:()=>({enablePersistence:async()=>{},collection(n){throw Error("Unexpected cloud operation "+n)}})}''')
 pg.on('pageerror',lambda e: errors.append(str(e)))
 pg.on('dialog',lambda d:(print('Dialog',d.message),d.dismiss()))
 def snap(name):
  pg.wait_for_timeout(330)
  pg.screenshot(path=str(out/(name+'.png')))
  print(name,pg.evaluate('document.querySelector(".screen.active")?.id'),errors[:2],sent)
 pg.goto('https://localhost/')
 pg.locator('.splash-start').click()
 pg.locator('#auth-screen .auth-skip').click()
 pg.fill('#inp-name','Ace')
 pg.select_option('#inp-grade','5th-6th')
 pg.check('#inp-consent')
 pg.locator('#signup button.continue-btn').click()
 pg.locator('#meet-coach button.continue-btn').click()
 assert pg.evaluate("state.parentControls.visibility==='nobody' && !state.parentControls.allowRequests && !('email' in state.player)")
 pg.evaluate("startSwishQuest();setLogMode('quick')")
 for i,v in [('ft-att',25),('ft-made',18),('layups-att',20),('layups-made',17),('midrange-att',15),('midrange-made',7),('time',12)]:pg.fill('#log-'+i,str(v))
 snap('log')
 pg.evaluate('saveSession()')
 assert pg.evaluate('state.sessions.length===1 && state.sessions[0].makes===42 && state.sessions[0].shots===60')
 pg.reload()
 pg.locator('.splash-start').click()
 pg.locator('#auth-screen .auth-skip').click()
 pg.wait_for_selector('#dashboard.active')
 assert pg.evaluate('state.sessions[0].makes===42')
 for k in ['dashboard','stats','badges','profile']:
  pg.evaluate("showNav('"+k+"')");snap(k)
 pg.locator('#profile a[href="/delete-account.html"]').click()
 assert pg.locator('a.btn').get_attribute('href').startswith('mailto:houseofswishbasketball@gmail.com')
 snap('delete')
 pg.locator('footer a[href="/privacy.html"]').click()
 snap('policy')
 assert not errors and not sent,(errors,sent)
 for w in [320,390,430]:
  pg.set_viewport_size({'width':w,'height':700})
  for page in ['delete-account','privacy']:
   pg.goto('https://localhost/'+page+'.html')
   assert pg.evaluate('document.documentElement.scrollWidth <= window.innerWidth'),(w,page)
 b.close()
