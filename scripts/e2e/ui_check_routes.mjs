const CDP = 'http://127.0.0.1:9222';
const GW = 'http://127.0.0.1:18080';
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const results = [];
const rec = (n, okv, info = '') => {
  results.push({ n, okv, info });
  console.log((okv ? '[PASS] ' : '[FAIL] ') + n + (info ? ' | ' + info : ''));
};
async function api(path, opts = {}) {
  const r = await fetch(GW + path, {
    method: opts.method || 'GET',
    headers: { 'Content-Type': 'application/json', ...(opts.token ? { Authorization: 'Bearer ' + opts.token } : {}) },
    body: opts.body ? JSON.stringify(opts.body) : undefined,
  });
  return await r.json();
}
async function login(phone, password) {
  const j = await api('/api/user/auth/login', { method: 'POST', body: { phone, password } });
  if (j.code !== 0) throw new Error('login fail ' + phone + ' ' + JSON.stringify(j));
  return j.data;
}
const hr = await login('13977869741', 'Passw0rd!23');
const sk = await login('13977869742', 'Passw0rd!23');
const ad = await login('13800000000', 'Admin@123456');
const apps = await api('/api/application/applications?page=1&pageSize=5', { token: hr.token });
const appId = apps.code === 0 && apps.data.items.length ? apps.data.items[0].id : null;
const invs = await api('/api/application/interview-invites?page=1&pageSize=10', { token: hr.token });
const invId = invs.code === 0 ? ((invs.data.items.find((x) => x.reportReady) || invs.data.items[0] || {}).id || null) : null;
const skApps = await api('/api/application/applications/mine?page=1&pageSize=5', { token: sk.token });
const skAppId = skApps.code === 0 && skApps.data.items.length ? skApps.data.items[0].id : null;
const skOffers = await api('/api/application/offers/mine?page=1&pageSize=5', { token: sk.token });
const skOfferId = skOffers.code === 0 && skOffers.data.items.length ? skOffers.data.items[0].id : null;
console.log('ids:', JSON.stringify({ appId, invId, skAppId, skOfferId }));

const t = await (await fetch(CDP + '/json/new?about:blank', { method: 'PUT' })).json();
const ws = new WebSocket(t.webSocketDebuggerUrl);
await new Promise((res, rej) => { ws.onopen = res; ws.onerror = rej; });
let seq = 0;
const pending = new Map();
let events = [];
let loadResolvers = [];
ws.onmessage = (ev) => {
  const m = JSON.parse(ev.data);
  if (m.id) {
    const p = pending.get(m.id);
    if (p) { pending.delete(m.id); m.error ? p.reject(new Error(JSON.stringify(m.error))) : p.resolve(m.result); }
    return;
  }
  if (m.method === 'Runtime.exceptionThrown') {
    events.push('EXC: ' + String(m.params.exceptionDetails.exception?.description || m.params.exceptionDetails.text || '').slice(0, 160));
  } else if (m.method === 'Runtime.consoleAPICalled' && m.params.type === 'error') {
    events.push('CONSOLE_ERR: ' + m.params.args.map((a) => a.value || a.description || '').join(' ').slice(0, 160));
  } else if (m.method === 'Log.entryAdded' && m.params.entry.level === 'error') {
    events.push('LOG_ERR: ' + String(m.params.entry.text || '').slice(0, 160));
  } else if (m.method === 'Page.loadEventFired') {
    loadResolvers.forEach((r) => r());
    loadResolvers = [];
  }
};
const cdp = (method, params = {}) => new Promise((resolve, reject) => {
  const id = ++seq;
  pending.set(id, { resolve, reject });
  ws.send(JSON.stringify({ id, method, params }));
});
await cdp('Page.enable');
await cdp('Runtime.enable');
await cdp('Log.enable');
const evalJs = async (expr) => {
  const r = await cdp('Runtime.evaluate', { expression: expr, returnByValue: true, awaitPromise: true });
  return r.result?.value;
};
async function nav(url, wait = 1400) {
  events = [];
  const loaded = new Promise((res) => { loadResolvers.push(res); setTimeout(res, 9000); });
  await cdp('Page.navigate', { url });
  await loaded;
  await sleep(wait);
  const v = await evalJs("JSON.stringify({path:location.pathname, text:(document.body?document.body.innerText:'').slice(0,1500)})");
  const info = JSON.parse(v || '{}');
  return { ...info, errors: [...events] };
}
const setAuth = async (token, user) => {
  await evalJs("localStorage.setItem('zpy_token', " + JSON.stringify(token) + "); localStorage.setItem('zpy_user', " + JSON.stringify(JSON.stringify(user)) + "); true");
};
async function checkPage(label, url, wait = 1400) {
  const r = await nav(url, wait);
  const txt = r.text || '';
  const okv = !txt.includes('页面建设中') && r.errors.length === 0;
  rec(label, okv, 'path=' + r.path + ' text=' + txt.slice(0, 36).replace(/\s+/g, ' ') + (r.errors.length ? ' ERR=' + r.errors.join(' ; ') : ''));
  return r;
}

// ---------- hr-web ----------
let r = await nav('http://localhost:5173/login', 1200);
rec('HR 登录页渲染', (r.text || '').includes('登录'), 'path=' + r.path);
try {
  const fill = await evalJs(
    "(function(){var ins=[].slice.call(document.querySelectorAll('input')).filter(function(i){return i.offsetParent!==null;}); if(ins.length<2) return 'inputs='+ins.length;" +
    "function set(el,v){var s=Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype,'value').set; s.call(el,v); el.dispatchEvent(new Event('input',{bubbles:true}));}" +
    "set(ins[0],'13977869741'); set(ins[1],'Passw0rd!23'); var btn=[].slice.call(document.querySelectorAll('button')).filter(function(b){return (b.innerText||'').indexOf('登录')>=0;})[0]; if(!btn) return 'no-btn'; btn.click(); return 'clicked';})()"
  );
  await sleep(2800);
  const after = JSON.parse(await evalJs("JSON.stringify({path:location.pathname, token:!!localStorage.getItem('zpy_token'), text:document.body.innerText.slice(0,80)})"));
  rec('HR 登录表单→真实登录进入首页', after.path === '/dashboard' && after.token, 'fill=' + fill + ' path=' + after.path + ' text=' + String(after.text || '').slice(0, 24).replace(/\s+/g, ' '));
} catch (e) {
  rec('HR 登录表单测试异常', false, String(e).slice(0, 120));
}
for (const p of ['/dashboard', '/onboarding', '/jobs', '/jobs/new', '/candidates', '/messages', '/interviews', '/offers', '/fairs', '/analytics']) {
  await checkPage('hr-web ' + p, 'http://localhost:5173' + p, 1500);
}
if (appId) await checkPage('hr-web /candidates/:id', 'http://localhost:5173/candidates/' + appId, 1600);
if (invId) await checkPage('hr-web /interviews/:id/report', 'http://localhost:5173/interviews/' + invId + '/report', 1600);

// ---------- admin-web ----------
await nav('http://localhost:5175/admin/login', 1200);
await setAuth(ad.token, ad.user);
for (const p of ['/admin/dashboard', '/admin/analytics', '/admin/users', '/admin/fairs', '/admin/reports', '/admin/company-audits', '/admin/content-reviews']) {
  await checkPage('admin-web ' + p, 'http://localhost:5175' + p, 1500);
}

// ---------- h5-web (375x812) ----------
await cdp('Emulation.setDeviceMetricsOverride', { width: 375, height: 812, deviceScaleFactor: 2, mobile: true });
await nav('http://localhost:5174/h5/login', 1200);
await setAuth(sk.token, sk.user);
for (const p of ['/h5', '/h5/jobs', '/h5/fairs', '/h5/fairs/6', '/h5/resume', '/h5/resume/diagnosis', '/h5/applications', '/h5/interviews', '/h5/offers', '/h5/assistant', '/h5/messages', '/h5/me']) {
  await checkPage('h5-web ' + p, 'http://localhost:5174' + p, 1500);
}
if (skAppId) await checkPage('h5-web /h5/applications/:id', 'http://localhost:5174/h5/applications/' + skAppId, 1500);
if (skOfferId) await checkPage('h5-web /h5/offers/:id', 'http://localhost:5174/h5/offers/' + skOfferId, 1500);

const passed = results.filter((x) => x.okv).length;
const failed = results.filter((x) => !x.okv);
console.log('\n===== UI 检查汇总 PASS ' + passed + '/' + results.length + ' =====');
failed.forEach((f) => console.log('FAIL:', f.n, '|', f.info));
ws.close();
process.exit(failed.length ? 1 : 0);
