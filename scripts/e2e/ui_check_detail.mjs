import fs from 'node:fs';
const CDP = 'http://127.0.0.1:9222';
const GW = 'http://127.0.0.1:18080';
const SHOT_DIR = 'C:/Users/yixin/AppData/Local/Temp/zpy_shots';
fs.mkdirSync(SHOT_DIR, { recursive: true });
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const results = [];
const rec = (n, okv, info = '') => { results.push({ n, okv, info }); console.log((okv ? '[PASS] ' : '[FAIL] ') + n + (info ? ' | ' + info : '')); };
async function api(path, opts = {}) {
  const r = await fetch(GW + path, { method: opts.method || 'GET', headers: { 'Content-Type': 'application/json', ...(opts.token ? { Authorization: 'Bearer ' + opts.token } : {}) }, body: opts.body ? JSON.stringify(opts.body) : undefined });
  return await r.json();
}
async function login(phone, password) { const j = await api('/api/user/auth/login', { method: 'POST', body: { phone, password } }); if (j.code !== 0) throw new Error('login fail ' + phone); return j.data; }
const hr = await login('13977869741', 'Passw0rd!23');
const sk = await login('13977869742', 'Passw0rd!23');
const ad = await login('13800000000', 'Admin@123456');
const t = await (await fetch(CDP + '/json/new?about:blank', { method: 'PUT' })).json();
const ws = new WebSocket(t.webSocketDebuggerUrl);
await new Promise((res, rej) => { ws.onopen = res; ws.onerror = rej; });
let seq = 0; const pending = new Map(); let events = []; let loadResolvers = [];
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
async function nav(url, wait = 1600) { events = []; const loaded = new Promise((res) => { loadResolvers.push(res); setTimeout(res, 9000); }); await cdp('Page.navigate', { url }); await loaded; await sleep(wait); const v = await evalJs("JSON.stringify({path:location.pathname, text:(document.body?document.body.innerText:'').slice(0,1800)})"); return { ...JSON.parse(v || '{}'), errors: [...events] }; }
const setAuth = async (token, user) => { await evalJs("localStorage.setItem('zpy_token', " + JSON.stringify(token) + "); localStorage.setItem('zpy_user', " + JSON.stringify(JSON.stringify(user)) + "); true"); };
async function shot(name) { const r = await cdp('Page.captureScreenshot', { format: 'png' }); fs.writeFileSync(SHOT_DIR + '/' + name, Buffer.from(r.data, 'base64')); }
async function check(label, url, marker, shotName) {
  const r = await nav(url);
  const txt = r.text || '';
  const okv = !txt.includes('页面建设中') && txt.includes(marker) && r.errors.length === 0;
  if (shotName) await shot(shotName);
  rec(label, okv, 'path=' + r.path + ' text=' + txt.slice(0, 50).replace(/\s+/g, ' ') + (r.errors.length ? ' ERR=' + r.errors.join(' ; ') : ''));
}

await nav('http://localhost:5173/login', 1000);
await setAuth(hr.token, hr.user);
await check('hr-web 候选人详情（真实评分 90）', 'http://localhost:5173/candidates/24', 'M3求职者', 'hr_candidate_detail.png');
await check('hr-web 招聘数据看板', 'http://localhost:5173/analytics', '招聘', 'hr_analytics.png');
await check('hr-web 面试管理', 'http://localhost:5173/interviews', '', null);
await nav('http://localhost:5175/admin/login', 1000);
await setAuth(ad.token, ad.user);
await check('admin-web 数据分析', 'http://localhost:5175/admin/analytics', '', 'admin_analytics.png');
await check('admin-web 用户管理（含列表数据）', 'http://localhost:5175/admin/users', '139', 'admin_users.png');

await cdp('Emulation.setDeviceMetricsOverride', { width: 375, height: 812, deviceScaleFactor: 2, mobile: true });
await nav('http://localhost:5174/h5/login', 1000);
await setAuth(sk.token, sk.user);
await check('h5-web 投递详情（真实数据）', 'http://localhost:5174/h5/applications/24', 'M3测试Java工程师', 'h5_application_detail.png');
await check('h5-web 首页（推荐 + 招聘会入口）', 'http://localhost:5174/h5', '', 'h5_home.png');
await check('h5-web 我的（头像/角色）', 'http://localhost:5174/h5/me', 'M3求职者', null);

const passed = results.filter((x) => x.okv).length;
const failed = results.filter((x) => !x.okv);
console.log('\n===== UI 详情页检查 PASS ' + passed + '/' + results.length + ' =====');
failed.forEach((f) => console.log('FAIL:', f.n, '|', f.info));
console.log('shots:', fs.readdirSync(SHOT_DIR).map((f) => f + ':' + Math.round(fs.statSync(SHOT_DIR + '/' + f).size / 1024) + 'KB').join(', '));
ws.close(); process.exit(failed.length ? 1 : 0);
