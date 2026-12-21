import fs from 'node:fs';
const CDP = 'http://127.0.0.1:9222';
const GW = 'http://127.0.0.1:18080';
const SHOT = 'C:/Users/yixin/AppData/Local/Temp/zpy_shots_new';
fs.rmSync(SHOT, { recursive: true, force: true });
fs.mkdirSync(SHOT, { recursive: true });
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
async function api(path, opts = {}) {
  const r = await fetch(GW + path, { method: opts.method || 'GET', headers: { 'Content-Type': 'application/json', ...(opts.token ? { Authorization: 'Bearer ' + opts.token } : {}) }, body: opts.body ? JSON.stringify(opts.body) : undefined });
  return await r.json();
}
async function login(phone, password) { const j = await api('/api/user/auth/login', { method: 'POST', body: { phone, password } }); if (j.code !== 0) throw new Error('login fail ' + phone + ' ' + JSON.stringify(j).slice(0, 120)); return j.data; }
const hr = await login('13977869741', 'Passw0rd!23');
const ad = await login('13800000000', 'Admin@123456');
const sk = await login('13977880703', 'Passw0rd!23');
const t = await (await fetch(CDP + '/json/new?about:blank', { method: 'PUT' })).json();
const ws = new WebSocket(t.webSocketDebuggerUrl);
await new Promise((res, rej) => { ws.onopen = res; ws.onerror = rej; });
let seq = 0; const pending = new Map(); let events = []; let loadResolvers = []; const errs = [];
ws.onmessage = (ev) => {
  const m = JSON.parse(ev.data);
  if (m.id) { const p = pending.get(m.id); if (p) { pending.delete(m.id); m.error ? p.reject(new Error(JSON.stringify(m.error))) : p.resolve(m.result); } return; }
  if (m.method === 'Runtime.exceptionThrown') events.push('EXC: ' + String(m.params.exceptionDetails.exception?.description || m.params.exceptionDetails.text || '').slice(0, 140));
  else if (m.method === 'Runtime.consoleAPICalled' && m.params.type === 'error') events.push('CONSOLE_ERR: ' + m.params.args.map((a) => a.value || a.description || '').join(' ').slice(0, 140));
  else if (m.method === 'Log.entryAdded' && m.params.entry.level === 'error') events.push('LOG_ERR: ' + String(m.params.entry.text || '').slice(0, 140));
  else if (m.method === 'Page.loadEventFired') { loadResolvers.forEach((r) => r()); loadResolvers = []; }
};
const cdp = (method, params = {}) => new Promise((resolve, reject) => { const id = ++seq; pending.set(id, { resolve, reject }); ws.send(JSON.stringify({ id, method, params })); });
await cdp('Page.enable'); await cdp('Runtime.enable'); await cdp('Log.enable');
const evalJs = async (expr) => (await cdp('Runtime.evaluate', { expression: expr, returnByValue: true, awaitPromise: true })).result?.value;
async function nav(url, wait = 1900, label = '') {
  events = [];
  const loaded = new Promise((res) => { loadResolvers.push(res); setTimeout(res, 9000); });
  await cdp('Page.navigate', { url });
  await loaded;
  await sleep(wait);
  const v = await evalJs("JSON.stringify({path:location.pathname, text:(document.body?document.body.innerText:'').slice(0,160)})");
  const info = JSON.parse(v || '{}');
  if (events.length) errs.push({ label: label || url, path: info.path, errors: [...events] });
  return info;
}
async function shot(name) { const r = await cdp('Page.captureScreenshot', { format: 'png' }); fs.writeFileSync(SHOT + '/' + name, Buffer.from(r.data, 'base64')); }
const setAuth = async (token, user) => { await evalJs("localStorage.setItem('zpy_token', " + JSON.stringify(token) + "); localStorage.setItem('zpy_user', " + JSON.stringify(JSON.stringify(user)) + "); true"); };
const clearAndReload = async (url) => { await nav(url, 900); await evalJs('localStorage.clear(); true'); await cdp('Page.reload', { ignoreCache: true }); await sleep(1800); };

// ---------- hr-web ----------
await clearAndReload('http://localhost:5173/login');
await shot('hr_login.png');
await setAuth(hr.token, hr.user);
for (const [n, p] of [['dashboard', '/dashboard'], ['analytics', '/analytics'], ['candidate_detail', '/candidates/25'], ['candidates', '/candidates'], ['jobs', '/jobs'], ['job_new', '/jobs/new'], ['talent', '/talent'], ['fairs', '/fairs'], ['members', '/members'], ['messages', '/messages'], ['interviews', '/interviews'], ['offers', '/offers'], ['onboarding', '/onboarding']]) {
  await nav('http://localhost:5173' + p, 1900, 'hr:' + p);
  await shot('hr_' + n + '.png');
}

// ---------- admin-web ----------
await clearAndReload('http://localhost:5175/admin/login');
await shot('admin_login.png');
await setAuth(ad.token, ad.user);
for (const [n, p] of [['dashboard', '/admin/dashboard'], ['analytics', '/admin/analytics'], ['company_audits', '/admin/company-audits'], ['content_reviews', '/admin/content-reviews'], ['reports', '/admin/reports'], ['users', '/admin/users'], ['fairs', '/admin/fairs'], ['logs', '/admin/logs']]) {
  await nav('http://localhost:5175' + p, 1900, 'admin:' + p);
  await shot('admin_' + n + '.png');
}

// ---------- h5-web (375x812) ----------
await cdp('Emulation.setDeviceMetricsOverride', { width: 375, height: 812, deviceScaleFactor: 2, mobile: true });
await clearAndReload('http://localhost:5174/h5/login');
await shot('h5_login.png');
await setAuth(sk.token, sk.user);
for (const [n, p] of [['home', '/h5'], ['jobs', '/h5/jobs'], ['job_detail', '/h5/jobs/11'], ['resume', '/h5/resume'], ['resume_diagnosis', '/h5/resume/diagnosis'], ['applications', '/h5/applications'], ['interviews', '/h5/interviews'], ['offers', '/h5/offers'], ['favorites', '/h5/favorites'], ['assistant', '/h5/assistant'], ['messages', '/h5/messages'], ['me', '/h5/me'], ['fairs', '/h5/fairs']]) {
  await nav('http://localhost:5174' + p, 1800, 'h5:' + p);
  await shot('h5_' + n + '.png');
}
console.log('ERRORS:', JSON.stringify(errs, null, 1));
console.log('shots:', fs.readdirSync(SHOT).length);
ws.close();
