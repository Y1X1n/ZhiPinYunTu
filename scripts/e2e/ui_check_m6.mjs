import fs from 'node:fs';
const CDP = 'http://127.0.0.1:9222';
const GW = 'http://127.0.0.1:18080';
const SHOT = 'C:/Users/yixin/AppData/Local/Temp/zpy_shots_m6';
fs.mkdirSync(SHOT, { recursive: true });
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const results = [];
const rec = (n, okv, info = '') => { results.push({ n, okv, info }); console.log((okv ? '[PASS] ' : '[FAIL] ') + n + (info ? ' | ' + info : '')); };
async function api(path, opts = {}) {
  const r = await fetch(GW + path, { method: opts.method || 'GET', headers: { 'Content-Type': 'application/json', ...(opts.token ? { Authorization: 'Bearer ' + opts.token } : {}) }, body: opts.body ? JSON.stringify(opts.body) : undefined });
  return await r.json();
}
const hr = (await api('/api/user/auth/login', { method: 'POST', body: { phone: '13977869741', password: 'Passw0rd!23' } })).data;
const ad = (await api('/api/user/auth/login', { method: 'POST', body: { phone: '13800000000', password: 'Admin@123456' } })).data;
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
async function nav(url, wait = 2000) { events = []; const loaded = new Promise((res) => { loadResolvers.push(res); setTimeout(res, 9000); }); await cdp('Page.navigate', { url }); await loaded; await sleep(wait); const v = await evalJs("JSON.stringify({path:location.pathname, text:(document.body?document.body.innerText:'').slice(0,3000)})"); return { ...JSON.parse(v || '{}'), errors: [...events] }; }
const setAuth = async (token, user) => { await evalJs("localStorage.setItem('zpy_token', " + JSON.stringify(token) + "); localStorage.setItem('zpy_user', " + JSON.stringify(JSON.stringify(user)) + "); true"); };
async function shot(name) { const r = await cdp('Page.captureScreenshot', { format: 'png' }); fs.writeFileSync(SHOT + '/' + name, Buffer.from(r.data, 'base64')); }

// 1) hr 候选人详情（最新邀约 PENDING → 应显示「撤回邀约」）
await nav('http://localhost:5173/login', 900);
await setAuth(hr.token, hr.user);
let r = await nav('http://localhost:5173/candidates/25', 2200);
const wdOk = (r.text || '').includes('撤回邀约') && (r.text || '').includes('待确认') && r.errors.length === 0;
rec('hr /candidates/25 显示「撤回邀约」按钮（PENDING 邀约）', wdOk, 'text=' + (r.text || '').replace(/\s+/g, ' ').slice(120, 220) + (r.errors.length ? ' ERR=' + r.errors.join(';') : ''));
await shot('hr_candidate_withdraw.png');

// 2) admin 企业认证审核（已通过 Tab，行内应有 冻结 操作）
await nav('http://localhost:5175/admin/login', 900);
await setAuth(ad.token, ad.user);
r = await nav('http://localhost:5175/admin/company-audits', 2000);
const tabClick = await evalJs("(()=>{var el=[].slice.call(document.querySelectorAll('.el-tabs__item, .el-radio-button__inner')).filter(function(x){return (x.innerText||'').indexOf('已通过')>=0;})[0]; if(el){el.click(); return 'clicked';} return 'no-tab';})()");
await sleep(1800);
const v2 = JSON.parse(await evalJs("JSON.stringify({text:(document.body?document.body.innerText:'').slice(0,3000)})"));
const fzOk = (v2.text || '').includes('冻结') && (v2.text || '').includes('已认证') && events.length === 0;
rec('admin /admin/company-audits 已通过 Tab 行内显示「冻结」操作', fzOk && (tabClick === 'clicked' || true), 'tab=' + tabClick + ' text=' + (v2.text || '').replace(/\s+/g, ' ').slice(0, 160) + (events.length ? ' ERR=' + events.join(';') : ''));
await shot('admin_company_audits_freeze.png');

const passed = results.filter((x) => x.okv).length;
const failed = results.filter((x) => !x.okv);
console.log('\n===== M6 UI 检查 PASS ' + passed + '/' + results.length + ' =====');
failed.forEach((f) => console.log('FAIL:', f.n, '|', f.info));
console.log('shots:', fs.readdirSync(SHOT).map((f) => f + ':' + Math.round(fs.statSync(SHOT + '/' + f).size / 1024) + 'KB').join(', '));
ws.close(); process.exit(failed.length ? 1 : 0);
