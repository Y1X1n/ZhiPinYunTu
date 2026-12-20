import fs from 'node:fs';
const CDP = 'http://127.0.0.1:9222';
const GW = 'http://127.0.0.1:18080';
const SHOT = 'C:/Users/yixin/AppData/Local/Temp/zpy_shots_m5';
fs.mkdirSync(SHOT, { recursive: true });
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const results = [];
const rec = (n, okv, info = '') => { results.push({ n, okv, info }); console.log((okv ? '[PASS] ' : '[FAIL] ') + n + (info ? ' | ' + info : '')); };
async function api(path, opts = {}) {
  const r = await fetch(GW + path, { method: opts.method || 'GET', headers: { 'Content-Type': 'application/json', ...(opts.token ? { Authorization: 'Bearer ' + opts.token } : {}) }, body: opts.body ? JSON.stringify(opts.body) : undefined });
  return await r.json();
}
const hr = (await api('/api/user/auth/login', { method: 'POST', body: { phone: '13977869741', password: 'Passw0rd!23' } })).data;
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
async function nav(url, wait = 1800) { events = []; const loaded = new Promise((res) => { loadResolvers.push(res); setTimeout(res, 9000); }); await cdp('Page.navigate', { url }); await loaded; await sleep(wait); const v = await evalJs("JSON.stringify({path:location.pathname, text:(document.body?document.body.innerText:'').slice(0,2600)})"); return { ...JSON.parse(v || '{}'), errors: [...events] }; }
const setAuth = async (token, user) => { await evalJs("localStorage.setItem('zpy_token', " + JSON.stringify(token) + "); localStorage.setItem('zpy_user', " + JSON.stringify(JSON.stringify(user)) + "); true"); };
async function shot(name) { const r = await cdp('Page.captureScreenshot', { format: 'png' }); fs.writeFileSync(SHOT + '/' + name, Buffer.from(r.data, 'base64')); }

await nav('http://localhost:5173/login', 900);
await setAuth(hr.token, hr.user);

// 1) /members
let r = await nav('http://localhost:5173/members', 1800);
const memberOk = (r.text || '').includes('企业成员') && ((r.text || '').includes('主账号') || (r.text || '').includes('OWNER')) && ((r.text || '').includes('邀请') || (r.text || '').includes('还没有其他成员')) && r.errors.length === 0;
rec('hr /members 企业成员页（OWNER 视角）', memberOk, 'text=' + (r.text || '').replace(/\s+/g, ' ').slice(0, 110) + (r.errors.length ? ' ERR=' + r.errors.join(';') : ''));
await shot('hr_members.png');

// 2) /talent -> 按职位推荐 Tab
r = await nav('http://localhost:5173/talent', 1800);
const tabClick = await evalJs("(()=>{var el=[].slice.call(document.querySelectorAll('.el-tabs__item')).filter(function(x){return (x.innerText||'').indexOf('按职位推荐')>=0;})[0]; if(el){el.click(); return 'clicked';} return 'no-tab';})()");
await sleep(1600);
let txt2 = JSON.parse(await evalJs("JSON.stringify({text:(document.body?document.body.innerText:'').slice(0,2600)})")).text || '';
rec('hr /talent 切换到「按职位推荐」Tab', tabClick === 'clicked' && (txt2.includes('推荐') || txt2.includes('职位')), 'click=' + tabClick + ' text=' + txt2.replace(/\s+/g, ' ').slice(0, 80));
// try select first job option & click 推荐
const selRes = await evalJs("(function(){var wrap=document.querySelector('.el-select__wrapper')||document.querySelector('.el-select'); if(!wrap) return 'no-select'; wrap.click(); return 'opened';})()");
await sleep(900);
const optRes = await evalJs("(function(){var items=[].slice.call(document.querySelectorAll('.el-select-dropdown__item')).filter(function(x){return x.offsetParent!==null;}); if(!items.length) return 'no-options'; var it=items.filter(function(x){return (x.innerText||'').indexOf('M3测试Java工程师')>=0;})[0]||items[0]; it.click(); return 'picked:'+(it.innerText||'').slice(0,24);})()");
await sleep(600);
const btnRes = await evalJs("(function(){var btns=[].slice.call(document.querySelectorAll('button')).filter(function(b){return b.offsetParent!==null && (b.innerText||'').trim().indexOf('推荐')>=0;}); if(!btns.length) return 'no-btn'; btns[0].click(); return 'clicked-btn:'+btns[0].innerText.trim().slice(0,12);})()");
await sleep(2600);
const after = JSON.parse(await evalJs("JSON.stringify({text:(document.body?document.body.innerText:'').slice(0,3000)})"));
const recOk = (after.text || '').includes('匹配') || (after.text || '').includes('Java') || (after.text || '').includes('暂无匹配');
rec('hr /talent 按职位推荐出结果（匹配标签/技能）', recOk && events.length === 0, 'sel=' + selRes + ' opt=' + optRes + ' btn=' + btnRes + ' text=' + (after.text || '').replace(/\s+/g, ' ').slice(0, 120));
await shot('hr_talent_recommend.png');

const passed = results.filter((x) => x.okv).length;
const failed = results.filter((x) => !x.okv);
console.log('\n===== M5 UI 检查 PASS ' + passed + '/' + results.length + ' =====');
failed.forEach((f) => console.log('FAIL:', f.n, '|', f.info));
console.log('shots:', fs.readdirSync(SHOT).map((f) => f + ':' + Math.round(fs.statSync(SHOT + '/' + f).size / 1024) + 'KB').join(', '));
ws.close(); process.exit(failed.length ? 1 : 0);
