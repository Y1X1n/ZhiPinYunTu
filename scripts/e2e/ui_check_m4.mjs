import fs from 'node:fs';
const CDP = 'http://127.0.0.1:9222';
const GW = 'http://127.0.0.1:18080';
const SHOT = 'C:/Users/yixin/AppData/Local/Temp/zpy_shots_m4';
fs.mkdirSync(SHOT, { recursive: true });
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const results = [];
const rec = (n, okv, info = '') => { results.push({ n, okv, info }); console.log((okv ? '[PASS] ' : '[FAIL] ') + n + (info ? ' | ' + info : '')); };
async function api(path, opts = {}) {
  const r = await fetch(GW + path, { method: opts.method || 'GET', headers: { 'Content-Type': 'application/json', ...(opts.token ? { Authorization: 'Bearer ' + opts.token } : {}) }, body: opts.body ? JSON.stringify(opts.body) : undefined });
  return await r.json();
}
async function login(phone, password) { const j = await api('/api/user/auth/login', { method: 'POST', body: { phone, password } }); if (j.code !== 0) throw new Error('login fail ' + phone); return j.data; }
const hr = await login('13977869741', 'Passw0rd!23');
const sk = await login('13977880703', 'Passw0rd!23');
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
async function nav(url, wait = 1600) { events = []; const loaded = new Promise((res) => { loadResolvers.push(res); setTimeout(res, 9000); }); await cdp('Page.navigate', { url }); await loaded; await sleep(wait); const v = await evalJs("JSON.stringify({path:location.pathname, text:(document.body?document.body.innerText:'').slice(0,2500)})"); return { ...JSON.parse(v || '{}'), errors: [...events] }; }
const setAuth = async (token, user) => { await evalJs("localStorage.setItem('zpy_token', " + JSON.stringify(token) + "); localStorage.setItem('zpy_user', " + JSON.stringify(JSON.stringify(user)) + "); true"); };
async function shot(name) { const r = await cdp('Page.captureScreenshot', { format: 'png' }); fs.writeFileSync(SHOT + '/' + name, Buffer.from(r.data, 'base64')); }
const has = (t, arr) => arr.some((s) => t.includes(s));

// 1) hr-web 人才搜索
await nav('http://localhost:5173/login', 1000);
await setAuth(hr.token, hr.user);
let r = await nav('http://localhost:5173/talent', 2000);
rec('hr /talent 渲染（默认列表含开放简历 李*）', (r.text || '').includes('人才搜索') && has(r.text || '', ['李*']) && r.errors.length === 0, 'text=' + (r.text || '').slice(0, 60).replace(/\s+/g, ' ') + (r.errors.length ? ' ERR=' + r.errors.join(';') : ''));
await shot('hr_talent.png');

// 2) h5-web
await cdp('Emulation.setDeviceMetricsOverride', { width: 375, height: 812, deviceScaleFactor: 2, mobile: true });
await nav('http://localhost:5174/h5/login', 1000);
await setAuth(sk.token, sk.user);
r = await nav('http://localhost:5174/h5/favorites', 1800);
rec('h5 /h5/favorites 显示已收藏职位', (r.text || '').includes('我的收藏') && (r.text || '').includes('Map') === false && has(r.text || '', ['M3测试Java工程师', 'Java']) && r.errors.length === 0, 'text=' + (r.text || '').slice(0, 70).replace(/\s+/g, ' '));
await shot('h5_favorites.png');
r = await nav('http://localhost:5174/h5/resume', 2000);
rec('h5 /h5/resume 多份简历 chips + 可见性开关', has(r.text || '', ['我的简历', '李四', '默认']) && has(r.text || '', ['允许 HR 搜索', '推荐']) && r.errors.length === 0, 'text=' + (r.text || '').replace(/\s+/g, ' ').slice(0, 90));
await shot('h5_resume_multi.png');
r = await nav('http://localhost:5174/h5/jobs/11', 2000);
rec('h5 职位详情显示已收藏态', has(r.text || '', ['已收藏']) && r.errors.length === 0, 'text=' + (r.text || '').replace(/\s+/g, ' ').slice(0, 60));

// 3) admin-web /admin/logs
await cdp('Emulation.setDeviceMetricsOverride', { width: 1440, height: 900, deviceScaleFactor: 1, mobile: false });
await nav('http://localhost:5175/admin/login', 1000);
await setAuth(ad.token, ad.user);
r = await nav('http://localhost:5175/admin/logs', 2000);
const tabOk = (r.text || '').includes('操作日志') && has(r.text || '', ['USER_STATUS', '用户状态', '企业审核', '职位审核', '举报处置']) && r.errors.length === 0;
rec('admin /admin/logs 操作日志 Tab 有数据', tabOk, 'text=' + (r.text || '').replace(/\s+/g, ' ').slice(0, 80));
await cdp('Runtime.evaluate', { expression: "(()=>{var el=[].slice.call(document.querySelectorAll('.el-tabs__item')).filter(function(x){return (x.innerText||'').indexOf('中枢任务')>=0;})[0]; if(el) el.click(); return !!el;})()" });
await sleep(2200);
const v2 = JSON.parse(await evalJs("JSON.stringify({text:(document.body?document.body.innerText:'').slice(0,2500)})"));
rec('admin /admin/logs 中枢任务 Tab 有数据', has(v2.text || '', ['匹配评估', '面试出题', '面试评估']) && has(v2.text || '', ['已完成', '失败', 'DONE', 'FAILED']), 'text=' + (v2.text || '').replace(/\s+/g, ' ').slice(0, 80));
await shot('admin_logs_tasks.png');

const passed = results.filter((x) => x.okv).length;
const failed = results.filter((x) => !x.okv);
console.log('\n===== M4 UI 检查 PASS ' + passed + '/' + results.length + ' =====');
failed.forEach((f) => console.log('FAIL:', f.n, '|', f.info));
console.log('shots:', fs.readdirSync(SHOT).map((f) => f + ':' + Math.round(fs.statSync(SHOT + '/' + f).size / 1024) + 'KB').join(', '));
ws.close(); process.exit(failed.length ? 1 : 0);
