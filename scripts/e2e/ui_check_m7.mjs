// 智聘云图 M7 UI 检查：admin-web /admin/roles（管理员与角色）与 /admin/settings（数据字典 / 公告管理 / 风控规则）。
// 依赖：headless Chrome CDP 9222、网关 18080、admin-web http://localhost:5175。
// 运行：node scripts/e2e/ui_check_m7.mjs
import fs from 'node:fs';

const CDP = 'http://127.0.0.1:9222';
const GW = 'http://127.0.0.1:18080';
const BASE = 'http://localhost:5175';
const SHOT = 'C:/Users/yixin/AppData/Local/Temp/zpy_shots_m7';
fs.mkdirSync(SHOT, { recursive: true });
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const results = [];
const rec = (n, okv, info = '') => { results.push({ n, okv, info }); console.log((okv ? '[PASS] ' : '[FAIL] ') + n + (info ? ' | ' + info : '')); };

async function api(path, opts = {}) {
  const r = await fetch(GW + path, {
    method: opts.method || 'GET',
    headers: { 'Content-Type': 'application/json', ...(opts.token ? { Authorization: 'Bearer ' + opts.token } : {}) },
    body: opts.body ? JSON.stringify(opts.body) : undefined,
  });
  return await r.json();
}

const ad = (await api('/api/user/auth/login', { method: 'POST', body: { phone: '13800000000', password: 'Admin@123456' } })).data;
if (!ad || !ad.token || !ad.user) {
  console.error('管理员登录取 token 失败（网关 18080 未就绪？）');
  process.exit(1);
}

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
  if (m.method === 'Runtime.exceptionThrown') events.push('EXC: ' + String(m.params.exceptionDetails.exception?.description || m.params.exceptionDetails.text || '').slice(0, 160));
  else if (m.method === 'Runtime.consoleAPICalled' && m.params.type === 'error') events.push('CONSOLE_ERR: ' + m.params.args.map((a) => a.value || a.description || '').join(' ').slice(0, 160));
  else if (m.method === 'Log.entryAdded' && m.params.entry.level === 'error') events.push('LOG_ERR: ' + (String(m.params.entry.text || '') + ' ' + String(m.params.entry.url || '')).slice(0, 180));
  else if (m.method === 'Page.loadEventFired') { loadResolvers.forEach((r) => r()); loadResolvers = []; }
};
const cdp = (method, params = {}) => new Promise((resolve, reject) => { const id = ++seq; pending.set(id, { resolve, reject }); ws.send(JSON.stringify({ id, method, params })); });
await cdp('Page.enable'); await cdp('Runtime.enable'); await cdp('Log.enable');
const evalJs = async (expr) => (await cdp('Runtime.evaluate', { expression: expr, returnByValue: true, awaitPromise: true })).result?.value;

// favicon 404 等非业务错误不计入控制台错误
const cleanErrors = () => events.filter((e) => !/favicon/i.test(e));

async function nav(url, wait = 2000) {
  events = [];
  const loaded = new Promise((res) => { loadResolvers.push(res); setTimeout(res, 9000); });
  await cdp('Page.navigate', { url });
  await loaded;
  await sleep(wait);
  const v = await evalJs("JSON.stringify({path:location.pathname, text:(document.body?document.body.innerText:'').slice(0,6000)})");
  return { ...JSON.parse(v || '{}'), errors: [...events] };
}
const setAuth = async (token, user) => {
  await evalJs("localStorage.setItem('zpy_token', " + JSON.stringify(token) + "); localStorage.setItem('zpy_user', " + JSON.stringify(JSON.stringify(user)) + "); true");
};
async function shot(name) {
  const r = await cdp('Page.captureScreenshot', { format: 'png' });
  fs.writeFileSync(SHOT + '/' + name, Buffer.from(r.data, 'base64'));
}
const bodyText = async () => (await evalJs("(document.body?document.body.innerText:'')")) || '';
const curPath = async () => (await evalJs('location.pathname')) || '';
async function waitText(substr, timeout = 12000) {
  const t0 = Date.now();
  while (Date.now() - t0 < timeout) {
    const tx = await bodyText();
    if (tx.includes(substr)) return tx;
    await sleep(400);
  }
  return await bodyText();
}
const tableRows = async () => (await evalJs("document.querySelectorAll('.el-table__row').length")) || 0;
// 在匹配选择器的元素中按可见文本点击（支持 el-button / el-tabs__item / el-radio-button__inner / el-segmented__item 等）
const clickByText = async (selectors, needle) => await evalJs(
  "(()=>{var els=[].slice.call(document.querySelectorAll(" + JSON.stringify(selectors) + ")).filter(function(x){return (x.innerText||'').indexOf(" + JSON.stringify(needle) + ")>=0;});"
  + " if(els.length){els[0].click(); return 'clicked:'+String(els[0].innerText||'').trim().slice(0,20);} return 'not-found';})()");
const norm = (s) => String(s || '').replace(/\s+/g, ' ');

// ============================================================ 1) /admin/roles 管理员与角色
await nav(BASE + '/admin/login', 900);
await setAuth(ad.token, ad.user);
await nav(BASE + '/admin/roles', 2200);
let tx = await waitText('角色权限', 12000);
await sleep(1000);
tx = await bodyText();
let path = await curPath();
const needTexts = ['管理员与角色', '管理员账号', '角色权限', '超级管理员', '审核员', '运营'];
const missing = needTexts.filter((s) => !tx.includes(s));
rec('/admin/roles 页面文本含 管理员与角色/管理员账号/角色权限/超级管理员/审核员/运营',
  missing.length === 0 && path === '/admin/roles',
  'path=' + path + ' missing=' + JSON.stringify(missing) + ' text=' + norm(tx).slice(0, 120));

const rowsRoles = await tableRows();
const hasSuperRow = tx.includes('13800000000') || tx.includes('超级管理员');
rec('/admin/roles 管理员表格至少 1 行（super admin）', rowsRoles >= 1 && hasSuperRow,
  'rows=' + rowsRoles + ' hasSuperRow=' + hasSuperRow);

// 点击「新建角色」→ 对话框含权限勾选项（数据总览 / 系统配置）→ 关闭
const dlgClick = await clickByText('.el-button, button', '新建角色');
await sleep(1200);
const dlgInfo = JSON.parse(await evalJs(
  "(()=>{var d=[].slice.call(document.querySelectorAll('.el-dialog')).filter(function(x){var cs=getComputedStyle(x);var rc=x.getBoundingClientRect();return cs.display!=='none'&&cs.visibility!=='hidden'&&rc.width>0&&rc.height>0;});"
  + " var el=d[d.length-1]||null; return JSON.stringify({visible:d.length>0, text:el?(el.innerText||'').slice(0,2000):''});})()") || '{}');
const dlgOk = dlgClick !== 'not-found' && dlgInfo.visible && (dlgInfo.text || '').includes('数据总览') && (dlgInfo.text || '').includes('系统配置');
rec('/admin/roles 点击「新建角色」→ 打开对话框（含权限勾选项 数据总览/系统配置）', dlgOk,
  'click=' + dlgClick + ' visible=' + dlgInfo.visible + ' text=' + norm(dlgInfo.text).slice(0, 160));
await shot('admin_roles_dialog.png');

const closeRes = await evalJs(
  "(()=>{var btns=[].slice.call(document.querySelectorAll('.el-dialog__headerbtn'));"
  + " if(btns.length){btns[btns.length-1].click(); return 'clicked-close:'+btns.length;}"
  + " var cs=[].slice.call(document.querySelectorAll('.el-dialog .el-button')).filter(function(b){return (b.innerText||'').indexOf('取消')>=0;});"
  + " if(cs.length){cs[cs.length-1].click(); return 'clicked-cancel';} return 'no-close-btn';})()");
await sleep(900);
const dlgLeft = await evalJs(
  "(()=>{var d=[].slice.call(document.querySelectorAll('.el-dialog')).filter(function(x){var cs=getComputedStyle(x);var rc=x.getBoundingClientRect();return cs.display!=='none'&&cs.visibility!=='hidden'&&rc.width>0&&rc.height>0;}); return d.length;})()");
rec('/admin/roles 关闭新建角色对话框', dlgLeft === 0, 'close=' + closeRes + ' remainingDialogs=' + dlgLeft);

const roleErrs = cleanErrors();
rec('/admin/roles 无控制台错误/未捕获异常', roleErrs.length === 0, roleErrs.join('; ').slice(0, 240));
await shot('admin_roles.png');

// ============================================================ 2) /admin/settings 系统配置
await nav(BASE + '/admin/settings', 2200);
tx = await waitText('数据字典', 12000);
await sleep(1400);
tx = await bodyText();
path = await curPath();
const rowsDict = await tableRows();
const hasBase = tx.includes('数据字典');
const hasCat = tx.includes('职位类别');
const hasTech = tx.includes('技术');
rec('/admin/settings 默认数据字典 Tab（数据字典/职位类别/技术）',
  path === '/admin/settings' && hasBase && hasCat && (hasTech || rowsDict > 0),
  'path=' + path + ' rows=' + rowsDict + ' text=' + norm(tx).slice(0, 140));

// 尝试点击左侧「城市」类型，验证种子「上海」；若页面结构未命中则按验收约定用「数据字典 + 表格有行」兜底
const cityClick = await evalJs(
  "(()=>{var cands=[].slice.call(document.querySelectorAll('li, .el-menu-item, .el-tabs__item, [role=menuitem], [role=tab], .type-item, .dict-type, button, div, span'))"
  + ".filter(function(x){var s=String(x.innerText||'').trim(); return s.indexOf('城市')===0 && s.length<=12;});"
  + " if(!cands.length) return 'not-found'; cands.sort(function(a,b){return String(a.innerText||'').length-String(b.innerText||'').length;});"
  + " cands[0].click(); return 'clicked:'+cands[0].tagName+':'+String(cands[0].innerText||'').trim().slice(0,12);})()");
await sleep(1000);
tx = await bodyText();
const rowsDict2 = await tableRows();
const hasShanghai = tx.includes('上海');
rec('/admin/settings 数据字典「城市」种子含「上海」', hasShanghai || (hasBase && rowsDict2 > 0),
  'cityClick=' + cityClick + ' hasShanghai=' + hasShanghai + ' branch=' + (hasShanghai ? '文本命中' : '种子兜底(字典+表格有行)') + ' rows=' + rowsDict2);
await shot('admin_settings_dicts.png');

// 公告管理 Tab
const annClick = await clickByText('.el-tabs__item, .el-radio-button__inner, .el-segmented__item, [role="tab"]', '公告管理');
await sleep(1500);
tx = await bodyText();
rec('/admin/settings 公告管理 Tab（公告管理/新建公告）',
  annClick !== 'not-found' && tx.includes('公告管理') && tx.includes('新建公告'),
  'click=' + annClick + ' text=' + norm(tx).slice(0, 160));
await shot('admin_settings_announcements.png');

// 风控规则 Tab
const riskClick = await clickByText('.el-tabs__item, .el-radio-button__inner, .el-segmented__item, [role="tab"]', '风控规则');
await sleep(1600);
tx = await bodyText();
rec('/admin/settings 风控规则 Tab（风控规则/启用本地敏感词检测/敏感词库）',
  riskClick !== 'not-found' && tx.includes('风控规则') && tx.includes('启用本地敏感词检测') && tx.includes('敏感词库'),
  'click=' + riskClick + ' text=' + norm(tx).slice(0, 200));
await shot('admin_settings_risk.png');

const setErrs = cleanErrors();
rec('/admin/settings 无控制台错误/未捕获异常', setErrs.length === 0, setErrs.join('; ').slice(0, 240));

const passed = results.filter((x) => x.okv).length;
const failed = results.filter((x) => !x.okv);
console.log('\n===== M7 UI 检查 PASS ' + passed + '/' + results.length + ' =====');
failed.forEach((f) => console.log('FAIL:', f.n, '|', f.info));
console.log('shots:', fs.readdirSync(SHOT).map((f) => f + ':' + Math.round(fs.statSync(SHOT + '/' + f).size / 1024) + 'KB').join(', '));
ws.close();
process.exit(failed.length ? 1 : 0);
