// 智聘云图 M8 UI 检查：admin-web / hr-web / h5-web 全量补齐页面（M8_CONTRACTS §13）。
// 依赖：headless Chrome CDP 9222、网关 18080、hr-web http://localhost:5173、h5-web http://localhost:5174、
//       admin-web http://localhost:5175；截图输出 C:/Users/yixin/AppData/Local/Temp/zpy_shots_m8/。
// 账号：管理员 13800000000/Admin@123456（API 登录，失败退出）；HR 13997843702/Zpy@123456；
//       SEEKER 13897851356/Zpy@123456（HR/SEEKER 登录失败仅记录并跳过对应分支，不崩溃）。
// 运行：node scripts/e2e/ui_check_m8.mjs
import fs from 'node:fs';

const CDP = 'http://127.0.0.1:9222';
const GW = 'http://127.0.0.1:18080';
const HR_BASE = 'http://localhost:5173';
const H5_BASE = 'http://localhost:5174';
const ADMIN_BASE = 'http://localhost:5175';
const SHOT = 'C:/Users/yixin/AppData/Local/Temp/zpy_shots_m8';
fs.mkdirSync(SHOT, { recursive: true });
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const results = [];
const rec = (n, okv, info = '') => { results.push({ n, okv, info }); console.log((okv ? '[PASS] ' : '[FAIL] ') + n + (info ? ' | ' + info : '')); };
const norm = (s) => String(s || '').replace(/\s+/g, ' ').trim();

async function api(path, opts = {}) {
  const r = await fetch(GW + path, {
    method: opts.method || 'GET',
    headers: { 'Content-Type': 'application/json', ...(opts.token ? { Authorization: 'Bearer ' + opts.token } : {}) },
    body: opts.body ? JSON.stringify(opts.body) : undefined,
  });
  return await r.json();
}

async function tryLogin(phone, password) {
  try {
    const j = await api('/api/user/auth/login', { method: 'POST', body: { phone, password } });
    if (j && j.code === 0 && j.data && j.data.token && j.data.user) return j.data;
    console.log('[login-fail] ' + phone + ' code=' + (j && j.code) + ' message=' + (j && j.message));
  } catch (e) {
    console.log('[login-err] ' + phone + ' ' + String(e).slice(0, 120));
  }
  return null;
}

const ad = await tryLogin('13800000000', 'Admin@123456');
if (!ad) {
  console.error('管理员登录取 token 失败（网关 18080 未就绪？）');
  process.exit(1);
}
const hr = await tryLogin('13997843702', 'Zpy@123456');
const sk = await tryLogin('13897851356', 'Zpy@123456');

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
await cdp('Page.enable');
await cdp('Runtime.enable');
await cdp('Log.enable');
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
async function waitFor(pred, timeout = 12000, step = 400) {
  const t0 = Date.now();
  while (Date.now() - t0 < timeout) {
    const tx = await bodyText();
    if (pred(tx)) return tx;
    await sleep(step);
  }
  return await bodyText();
}
// 在可见且包含 needle 的元素中取文本最短者点击（el-button / el-tabs__item / a / van-button 等）
const clickByText = async (selectors, needle) => await evalJs(
  "(()=>{var els=[].slice.call(document.querySelectorAll(" + JSON.stringify(selectors) + ")).filter(function(x){return x.offsetParent!==null && (x.innerText||'').indexOf(" + JSON.stringify(needle) + ")>=0;});"
  + " els.sort(function(a,b){return String(a.innerText||'').length-String(b.innerText||'').length;});"
  + " if(els.length){els[0].click(); return 'clicked:'+String(els[0].innerText||'').trim().slice(0,24);} return 'not-found';})()");
const visibleDialogs = async () => JSON.parse(await evalJs(
  "(()=>{var d=[].slice.call(document.querySelectorAll('.el-dialog')).filter(function(x){var cs=getComputedStyle(x);var rc=x.getBoundingClientRect();return cs.display!=='none'&&cs.visibility!=='hidden'&&rc.width>0&&rc.height>0;});"
  + " var el=d[d.length-1]||null; return JSON.stringify({count:d.length, text:el?(el.innerText||'').slice(0,2000):''});})()") || '{}');
const closeDialogs = async () => await evalJs(
  "(()=>{var btns=[].slice.call(document.querySelectorAll('.el-dialog__headerbtn'));"
  + " if(btns.length){btns[btns.length-1].click(); return 'clicked-close';}"
  + " var cs=[].slice.call(document.querySelectorAll('.el-dialog .el-button')).filter(function(b){return (b.innerText||'').indexOf('取消')>=0;});"
  + " if(cs.length){cs[cs.length-1].click(); return 'clicked-cancel';} return 'no-close-btn';})()");

// ============================================================ 桌面视口 + admin-web
await cdp('Emulation.setDeviceMetricsOverride', { width: 1440, height: 900, deviceScaleFactor: 1, mobile: false });
await nav(ADMIN_BASE + '/admin/login', 900);
await setAuth(ad.token, ad.user);

// ------------------------------------------------------------ 1) /admin/users 行内「警告」
const usersEval = async () => JSON.parse(await evalJs(
  "(()=>{"
  + "var rows=[].slice.call(document.querySelectorAll('.el-table__row'));"
  + "var out={total:rows.length, nonAdminRows:0, adminRows:0, nonAdminWithWarn:0, adminWithWarn:0, adminRowText:'', nonAdminSample:''};"
  + "rows.forEach(function(r){"
  + " var txt=String(r.innerText||'');"
  + " var btns=[].slice.call(r.querySelectorAll('button')).filter(function(b){return String(b.innerText||'').trim().indexOf('警告')>=0;});"
  + " var isAdmin=txt.indexOf('管理员')>=0;"
  + " if(isAdmin){ out.adminRows++; if(btns.length){ out.adminWithWarn++; if(!out.adminRowText) out.adminRowText=txt.split(/\\s+/).join(' ').slice(0,140); } }"
  + " else { out.nonAdminRows++; if(btns.length){ out.nonAdminWithWarn++; if(!out.nonAdminSample) out.nonAdminSample=txt.split(/\\s+/).join(' ').slice(0,140); } }"
  + "});"
  + "return JSON.stringify(out);})()") || '{}');

await nav(ADMIN_BASE + '/admin/users', 2200);
await waitFor((tx) => tx.includes('平台用户') || tx.includes('用户管理'), 12000);
let uinfo = await usersEval();
for (let i = 0; i < 24 && uinfo.total < 1; i++) { await sleep(500); uinfo = await usersEval(); }
await sleep(500);
uinfo = await usersEval();
rec('admin /admin/users 非 ADMIN 行内出现「警告」按钮（ADMIN 行无「警告」按钮）',
  uinfo.nonAdminWithWarn >= 1 && uinfo.adminWithWarn === 0,
  'rows=' + uinfo.total + ' nonAdminRows=' + uinfo.nonAdminRows + ' nonAdminWithWarn=' + uinfo.nonAdminWithWarn
  + ' adminRows=' + uinfo.adminRows + ' adminWithWarn=' + uinfo.adminWithWarn + ' sample=' + norm(uinfo.nonAdminSample).slice(0, 60));
await shot('admin_users_warn.png');

// 搜索管理员账号：管理员行存在且无警告按钮
const kwTyped = await evalJs(
  "(()=>{var el=document.querySelector('.users-page .filter-input input')||document.querySelector('.filter-bar input'); if(!el) return 'no-input';"
  + "var setter=Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype,'value').set; setter.call(el,'13800000000'); el.dispatchEvent(new Event('input',{bubbles:true})); return 'typed';})()");
await sleep(300);
const searchClicked = await clickByText('.filter-bar .el-button, .users-page .el-button', '搜索');
await sleep(1600);
const adminSearch = await usersEval();
rec('admin /admin/users 搜索管理员 13800000000 → 管理员行存在且无「警告」按钮（不显示操作）',
  kwTyped !== 'no-input' && searchClicked !== 'not-found' && adminSearch.adminRows >= 1
  && adminSearch.adminWithWarn === 0 && adminSearch.nonAdminRows === 0,
  'typed=' + kwTyped + ' search=' + searchClicked + ' rows=' + adminSearch.total + ' adminRows=' + adminSearch.adminRows
  + ' adminWithWarn=' + adminSearch.adminWithWarn + ' text=' + norm(adminSearch.adminRowText).slice(0, 70));
await clickByText('.filter-bar .el-button, .users-page .el-button', '重置');
await sleep(900);
const usersErrs = cleanErrors();
rec('admin /admin/users 无控制台错误/未捕获异常', usersErrs.length === 0, usersErrs.join('; ').slice(0, 240));

// ------------------------------------------------------------ 2) /admin/logs 类型筛选 + 导出明细
await nav(ADMIN_BASE + '/admin/logs', 2200);
let tx = await waitFor((tt) => tt.includes('操作日志') && tt.includes('导出明细'), 12000);
await sleep(900);
tx = await bodyText();
const logsHasExport = tx.includes('导出明细');
const openSel = await evalJs(
  "(()=>{var w=document.querySelector('.logs-page .el-select__wrapper')||document.querySelector('.filter-select .el-select__wrapper')||document.querySelector('.el-select__wrapper');"
  + " if(!w) return 'no-select'; w.click(); return 'clicked';})()");
await sleep(800);
const selOptions = JSON.parse(await evalJs(
  "(()=>{var items=[].slice.call(document.querySelectorAll('.el-select-dropdown__item')).filter(function(x){return x.offsetParent!==null;});"
  + " return JSON.stringify(items.map(function(x){return String(x.innerText||'').trim();}));})()") || '[]');
const hasWarnOpt = selOptions.some((s) => s.includes('用户警告'));
const hasAdminOpOpt = selOptions.some((s) => s.includes('管理操作'));
const logsFallback = tx.includes('用户警告') && tx.includes('管理操作');
rec('admin /admin/logs 类型筛选含「用户警告」「管理操作」文本/选项 + 页面含「导出明细」',
  logsHasExport && ((hasWarnOpt && hasAdminOpOpt) || logsFallback),
  'open=' + openSel + ' options=' + JSON.stringify(selOptions) + ' exportBtn=' + logsHasExport + ' fallbackText=' + logsFallback);
await evalJs(
  "(()=>{var items=[].slice.call(document.querySelectorAll('.el-select-dropdown__item')).filter(function(x){return x.offsetParent!==null;});"
  + " var all=items.filter(function(x){return String(x.innerText||'').indexOf('全部')>=0;})[0]; if(all){all.click(); return 'picked-all';} document.body.click(); return 'body-click';})()");
await sleep(800);
await shot('admin_logs_m8.png');
const logsErrs = cleanErrors();
rec('admin /admin/logs 无控制台错误/未捕获异常', logsErrs.length === 0, logsErrs.join('; ').slice(0, 240));

// ------------------------------------------------------------ 3) /admin/analytics 平台预测 + 导出按钮
await nav(ADMIN_BASE + '/admin/analytics', 2400);
tx = await waitFor((tt) => tt.includes('生成平台趋势预测') && tt.includes('导出汇总报表'), 16000);
await sleep(700);
tx = await bodyText();
rec('admin /admin/analytics 含「生成平台趋势预测」「导出汇总报表」按钮（不点击预测避免重复耗时）',
  tx.includes('生成平台趋势预测') && tx.includes('导出汇总报表'),
  'hasForecast=' + tx.includes('生成平台趋势预测') + ' hasExport=' + tx.includes('导出汇总报表') + ' text=' + norm(tx).slice(0, 90));
await shot('admin_analytics_m8.png');
const anaErrs = cleanErrors();
rec('admin /admin/analytics 无控制台错误/未捕获异常', anaErrs.length === 0, anaErrs.join('; ').slice(0, 240));

// ------------------------------------------------------------ 4) /admin/settings 渠道分发 Tab + 新建渠道对话框
await nav(ADMIN_BASE + '/admin/settings', 2200);
await waitFor((tt) => tt.includes('数据字典'), 12000);
const tabClick = await clickByText('.el-tabs__item, .el-radio-button__inner, .el-segmented__item, [role="tab"]', '渠道分发');
await sleep(1600);
tx = await bodyText();
rec('admin /admin/settings 点击「渠道分发」Tab → 文本含「渠道分发」「新建渠道」',
  tabClick !== 'not-found' && tx.includes('渠道分发') && tx.includes('新建渠道'),
  'click=' + tabClick + ' text=' + norm(tx).slice(0, 120));
const newChClick = await clickByText('.el-tab-pane button, .el-button, button', '新建渠道');
await sleep(1000);
const chDlg = await visibleDialogs();
const chDlgOk = newChClick !== 'not-found' && chDlg.count > 0
  && (chDlg.text.includes('Webhook') || chDlg.text.includes('webhook') || chDlg.text.includes('密钥') || chDlg.text.includes('名称'));
rec('admin /admin/settings 点击「新建渠道」→ 打开对话框（名称 / Webhook URL / 签名密钥）', chDlgOk,
  'click=' + newChClick + ' visible=' + chDlg.count + ' text=' + norm(chDlg.text).slice(0, 140));
await shot('admin_settings_channel_dialog.png');
const closeCh = await closeDialogs();
await sleep(800);
const dlgLeft = (await visibleDialogs()).count;
rec('admin /admin/settings 关闭新建渠道对话框', dlgLeft === 0, 'close=' + closeCh + ' remainingDialogs=' + dlgLeft);
await sleep(300);
await shot('admin_settings_channels.png');
const setErrs = cleanErrors();
rec('admin /admin/settings 渠道分发无控制台错误/未捕获异常', setErrs.length === 0, setErrs.join('; ').slice(0, 240));

// ============================================================ hr-web
if (!hr) {
  rec('HR 演示账号 13997843702/Zpy@123456 登录失败（跳过 HR 页面检查）', false, '登录接口未返回 token（可能未初始化演示账号或密码不符）');
} else {
  await nav(HR_BASE + '/login', 900);
  await setAuth(hr.token, hr.user);

  // ---------------------------------------------------------- 5) /company 企业主页
  await nav(HR_BASE + '/company', 2400);
  tx = await waitFor((tt) => tt.includes('企业主页')
    && (tt.includes('主页展示信息') || tt.includes('预览') || tt.includes('保存')), 14000);
  await sleep(700);
  tx = await bodyText();
  const companyOk = tx.includes('企业主页') && (tx.includes('主页展示信息') || tx.includes('预览') || tx.includes('保存'));
  rec('hr /company 文本含「企业主页」且表单/预览出现（主页展示信息 / 保存 / 预览）',
    companyOk,
    'path=' + (await curPath()) + ' hasForm=' + tx.includes('主页展示信息') + ' hasSave=' + tx.includes('保存')
    + ' hasPreview=' + tx.includes('预览') + ' text=' + norm(tx).slice(0, 110));
  await shot('hr_company.png');
  const companyErrs = cleanErrors();
  rec('hr /company 无控制台错误/未捕获异常', companyErrs.length === 0, companyErrs.join('; ').slice(0, 240));

  // ---------------------------------------------------------- 6) /settings 账号设置
  await nav(HR_BASE + '/settings', 2400);
  tx = await waitFor((tt) => tt.includes('通知偏好') && tt.includes('个人资料'), 14000);
  await sleep(800);
  tx = await bodyText();
  const needHrSettings = ['账号设置', '个人资料', '通知偏好', '账号注销'];
  const missingHr = needHrSettings.filter((s) => !tx.includes(s));
  rec('hr /settings 文本含「账号设置」「个人资料」「通知偏好」「账号注销」',
    missingHr.length === 0,
    'path=' + (await curPath()) + ' missing=' + JSON.stringify(missingHr) + ' text=' + norm(tx).slice(0, 110));
  await shot('hr_settings.png');
  const hrSetErrs = cleanErrors();
  rec('hr /settings 无控制台错误/未捕获异常', hrSetErrs.length === 0, hrSetErrs.join('; ').slice(0, 240));

  // ---------------------------------------------------------- 7) /login 忘记密码弹窗
  await nav(HR_BASE + '/login', 1200);
  await evalJs('localStorage.clear(); true');
  await nav(HR_BASE + '/login', 1600);
  tx = await waitFor((tt) => tt.includes('忘记密码'), 12000);
  await sleep(400);
  tx = await bodyText();
  const hasForgotEntry = tx.includes('忘记密码');
  const forgotClick = await clickByText('a, button, .el-link, .el-button, span', '忘记密码');
  await sleep(1100);
  const forgotDlg = await visibleDialogs();
  rec('hr /login 文本含「忘记密码」，点击后弹窗含「发送验证码」',
    hasForgotEntry && forgotClick !== 'not-found' && forgotDlg.count > 0 && forgotDlg.text.includes('发送验证码'),
    'entry=' + hasForgotEntry + ' click=' + forgotClick + ' dialog=' + forgotDlg.count + ' text=' + norm(forgotDlg.text).slice(0, 130));
  await shot('hr_forgot.png');
  const forgotErrs = cleanErrors();
  rec('hr /login 忘记密码弹窗无控制台错误/未捕获异常', forgotErrs.length === 0, forgotErrs.join('; ').slice(0, 240));
  await closeDialogs();
  await sleep(500);

  // ---------------------------------------------------------- 8) /analytics 招聘趋势预测按钮
  await setAuth(hr.token, hr.user);
  await nav(HR_BASE + '/analytics', 2400);
  tx = await waitFor((tt) => tt.includes('生成招聘趋势预测'), 16000);
  await sleep(700);
  tx = await bodyText();
  rec('hr /analytics 文本含「生成招聘趋势预测」',
    tx.includes('生成招聘趋势预测'),
    'path=' + (await curPath()) + ' text=' + norm(tx).slice(0, 110));
  await shot('hr_analytics_m8.png');
  const hrAnaErrs = cleanErrors();
  rec('hr /analytics 无控制台错误/未捕获异常', hrAnaErrs.length === 0, hrAnaErrs.join('; ').slice(0, 240));
}

// ============================================================ h5-web（移动视口 375x812）
await cdp('Emulation.setDeviceMetricsOverride', { width: 375, height: 812, deviceScaleFactor: 2, mobile: true });

// ------------------------------------------------------------ 9) /h5/login 忘记密码
await nav(H5_BASE + '/h5/login', 1400);
await evalJs('localStorage.clear(); true');
await nav(H5_BASE + '/h5/login', 1600);
tx = await waitFor((tt) => tt.includes('忘记密码'), 12000);
await sleep(400);
tx = await bodyText();
rec('h5 /h5/login 文本含「忘记密码」',
  tx.includes('忘记密码'), 'path=' + (await curPath()) + ' text=' + norm(tx).slice(0, 100));
await shot('h5_login_m8.png');
const h5LoginErrs = cleanErrors();
rec('h5 /h5/login 无控制台错误/未捕获异常', h5LoginErrs.length === 0, h5LoginErrs.join('; ').slice(0, 240));

// 取一个可得职位 id（用于分享检查）
let jobId = 11;
try {
  const sr = await api('/api/job/jobs/search?pageSize=1');
  const it = sr && sr.data && sr.data.items && sr.data.items[0];
  if (it && it.id) jobId = it.id;
} catch (e) { /* 回退 11 */ }

if (!sk) {
  rec('SEEKER 演示账号 13897851356/Zpy@123456 登录失败（跳过 h5 个人中心/助手/分享检查）', false, '登录接口未返回 token（可能未初始化演示账号或密码不符）');
} else {
  await setAuth(sk.token, sk.user);

  // ---------------------------------------------------------- 10) /h5/me 个人中心
  await nav(H5_BASE + '/h5/me', 2400);
  tx = await waitFor((tt) => tt.includes('通知偏好'), 14000);
  await sleep(900);
  tx = await bodyText();
  const meHasPref = tx.includes('通知偏好');
  const meHasPwd = tx.includes('修改密码');
  const meHasDeactivate = tx.includes('账号注销') || tx.includes('注销账号');
  rec('h5 /h5/me 个人中心文本含「通知偏好」「账号注销/注销账号」「修改密码」等',
    meHasPref && meHasPwd && meHasDeactivate,
    'pref=' + meHasPref + ' pwd=' + meHasPwd + ' deactivate=' + meHasDeactivate
    + ' hasEmail=' + tx.includes('邮箱') + ' text=' + norm(tx).slice(0, 100));
  await shot('h5_me_m8.png');
  const meErrs = cleanErrors();
  rec('h5 /h5/me 无控制台错误/未捕获异常', meErrs.length === 0, meErrs.join('; ').slice(0, 240));

  // ---------------------------------------------------------- 11) /h5/assistant 流式问答
  await evalJs("localStorage.removeItem('zpy_qa_messages_v1'); true");
  await nav(H5_BASE + '/h5/assistant', 2000);
  await waitFor((tt) => tt.includes('求职助手'), 10000);
  const inputRes = await evalJs(
    "(()=>{var el=document.querySelector('.assistant-input-bar input, .assistant-input-bar textarea')||document.querySelector('.assistant-page textarea')||document.querySelector('.assistant-page input');"
    + " if(!el) return 'no-input';"
    + " var proto=el.tagName==='TEXTAREA'?window.HTMLTextAreaElement.prototype:window.HTMLInputElement.prototype;"
    + " var setter=Object.getOwnPropertyDescriptor(proto,'value').set;"
    + " setter.call(el,'请用三句话说明简历优化的关键点');"
    + " el.dispatchEvent(new Event('input',{bubbles:true})); return 'typed:'+el.tagName;})()");
  await sleep(500);
  const sendRes = await evalJs(
    "(()=>{var btn=document.querySelector('.assistant-send-btn')||[].slice.call(document.querySelectorAll('button')).filter(function(b){return b.offsetParent!==null && String(b.innerText||'').trim()==='发送';})[0];"
    + " if(!btn) return 'no-btn'; if(btn.disabled) return 'disabled'; btn.click(); return 'clicked';})()");
  let finalReply = '';
  let sawPending = false;
  let grew = 0;
  let lastLen = -1;
  let stable = 0;
  const deadline = Date.now() + 40000;
  while (Date.now() < deadline) {
    const st = JSON.parse(await evalJs(
      "(()=>{var bubbles=[].slice.call(document.querySelectorAll('.qa-row-assistant .qa-bubble'));"
      + "var rows=bubbles.map(function(b){return {text:String(b.innerText||'').trim(), cls:String(b.className||'')};});"
      + "var last=rows.length?rows[rows.length-1]:{text:'',cls:''};"
      + "var pending=rows.some(function(r){return r.cls.indexOf('qa-bubble-thinking')>=0 || r.text.indexOf('正在回答')>=0 || r.text.indexOf('正在思考')>=0;});"
      + "return JSON.stringify({count:rows.length, lastLen:last.text.length, last:last.text.slice(0,600), pending:pending});})()") || '{}');
    if (st.pending) sawPending = true;
    const txt = String(st.last || '');
    const usable = st.lastLen >= 8 && txt.indexOf('正在回答') < 0 && txt.indexOf('正在思考') < 0 && txt.indexOf('网络开小差') < 0;
    if (usable && !st.pending) {
      if (st.lastLen === lastLen) { stable += 1; } else { if (st.lastLen > lastLen && lastLen >= 0) grew += 1; stable = 0; lastLen = st.lastLen; }
      if (stable >= 2) { finalReply = txt; break; }
    } else if (usable) {
      if (st.lastLen > lastLen && lastLen >= 0) grew += 1;
      lastLen = st.lastLen;
      stable = 0;
    }
    await sleep(500);
  }
  if (!finalReply) {
    try {
      const lastInfo = JSON.parse(await evalJs(
        "(()=>{var bubbles=[].slice.call(document.querySelectorAll('.qa-row-assistant .qa-bubble')); var last=bubbles.length?String(bubbles[bubbles.length-1].innerText||'').trim():''; return JSON.stringify({last:last.slice(0,300)});})()") || '{}');
      if (lastInfo.last && lastInfo.last.indexOf('正在回答') < 0 && lastInfo.last.indexOf('正在思考') < 0) finalReply = lastInfo.last;
    } catch (e) { /* 忽略 */ }
  }
  rec('h5 /h5/assistant 输入问题并发送 → 40s 内出现非空 assistant 回复文本（真实流式）',
    !!finalReply && finalReply.length >= 8 && finalReply.indexOf('网络开小差') < 0,
    'input=' + inputRes + ' send=' + sendRes + ' grewSteps=' + grew + ' sawPending=' + sawPending
    + ' replyLen=' + String(finalReply || '').length + ' reply=' + norm(finalReply).slice(0, 60));
  await shot('h5_assistant_stream.png');
  const asstErrs = cleanErrors();
  rec('h5 /h5/assistant 无控制台错误/未捕获异常', asstErrs.length === 0, asstErrs.join('; ').slice(0, 240));

  // ---------------------------------------------------------- 12) /h5/jobs/{id} 分享弹层 + 生成海报
  await nav(H5_BASE + '/h5/jobs/' + jobId, 2400);
  tx = await waitFor((tt) => tt.includes('分享') && (tt.includes('职位') || tt.includes('薪资') || tt.includes('公司')), 14000);
  await sleep(700);
  const shareClick = await evalJs(
    "(()=>{var cands=[].slice.call(document.querySelectorAll('.job-share-btn, button, .van-button, [role=button], a, span, div')).filter(function(x){"
    + " if(x.offsetParent===null) return false; var s=String(x.innerText||'').trim(); return s==='分享' || (s.indexOf('分享')===0 && s.length<=6);});"
    + " cands.sort(function(a,b){return String(a.innerText||'').length-String(b.innerText||'').length;});"
    + " if(!cands.length) return 'not-found'; cands[0].click(); return 'clicked:'+cands[0].tagName+':'+String(cands[0].innerText||'').trim().slice(0,10);})()");
  await sleep(1300);
  // 注意：Vant 弹层为 position:fixed，offsetParent 恒为 null，需用 computedStyle + boundingRect 判可见
  const sheet = JSON.parse(await evalJs(
    "(()=>{var vis=function(x){var cs=getComputedStyle(x);var rc=x.getBoundingClientRect();return cs.display!=='none'&&cs.visibility!=='hidden'&&rc.width>0&&rc.height>0;};"
    + "var pops=[].slice.call(document.querySelectorAll('.van-popup, .van-action-sheet, .van-dialog')).filter(vis);"
    + "var popTxt=pops.map(function(x){return String(x.innerText||'');}).join(' '); var bodyTxt=String(document.body?document.body.innerText:'');"
    + "return JSON.stringify({visible:pops.length>0, popTxt:popTxt.slice(0,800), bodyLink:bodyTxt.indexOf('复制链接')>=0, bodyPoster:bodyTxt.indexOf('生成分享海报')>=0});})()") || '{}');
  const hasCopy = String(sheet.popTxt || '').includes('复制链接') || sheet.bodyLink;
  const hasPosterBtn = String(sheet.popTxt || '').includes('生成分享海报') || sheet.bodyPoster;
  rec('h5 /h5/jobs/' + jobId + ' 点击「分享」→ 弹层出现「复制链接」「生成分享海报」',
    shareClick !== 'not-found' && String(shareClick).indexOf('clicked') === 0 && (sheet.visible || (hasCopy && hasPosterBtn)) && hasCopy && hasPosterBtn,
    'click=' + shareClick + ' visible=' + sheet.visible + ' hasCopy=' + hasCopy + ' hasPoster=' + hasPosterBtn
    + ' popTxt=' + norm(sheet.popTxt).slice(0, 100));
  await shot('h5_job_share_sheet.png');
  const posterClick = await evalJs(
    "(()=>{var vis=function(x){var cs=getComputedStyle(x);var rc=x.getBoundingClientRect();return cs.display!=='none'&&cs.visibility!=='hidden'&&rc.width>0&&rc.height>0;};"
    + "var btn=document.querySelector('.share-poster-btn');"
    + " if(!btn){btn=[].slice.call(document.querySelectorAll('button, .van-button')).filter(function(b){return vis(b) && String(b.innerText||'').indexOf('生成分享海报')>=0;})[0];}"
    + " if(!btn) return 'not-found'; btn.click(); return 'clicked:'+String(btn.innerText||'').trim().slice(0,12);})()");
  let poster = {};
  for (let i = 0; i < 20; i++) {
    await sleep(500);
    poster = JSON.parse(await evalJs(
      "(()=>{var imgs=[].slice.call(document.querySelectorAll('img')).filter(function(im){var s=im.getAttribute('src')||''; return s.indexOf('data:image/png')===0;});"
      + "var imgOk=false, srcLen=0, naturalW=0; imgs.forEach(function(im){ if((im.naturalWidth||0)>0 && (im.getAttribute('src')||'').length>200){ imgOk=true; srcLen=(im.getAttribute('src')||'').length; naturalW=im.naturalWidth; } });"
      + "var canvasOk=false, canvasInfo=''; [].slice.call(document.querySelectorAll('canvas')).forEach(function(c){"
      + " if(canvasOk || !c.width || !c.height) return;"
      + " try{var d=c.getContext('2d').getImageData(0,0,Math.min(c.width,60),Math.min(c.height,60)).data; for(var i=0;i<d.length;i+=4){ if(d[i+3]>0 && (d[i]+d[i+1]+d[i+2])>0){ canvasOk=true; canvasInfo=c.width+'x'+c.height; break; } }}catch(e){} });"
      + "var saveBtn=[].slice.call(document.querySelectorAll('button, .van-button')).some(function(b){var rc=b.getBoundingClientRect(); return rc.width>0 && rc.height>0 && String(b.innerText||'').indexOf('保存海报')>=0;});"
      + "return JSON.stringify({imgCount:imgs.length, imgOk:imgOk, srcLen:srcLen, naturalW:naturalW, canvasOk:canvasOk, canvasInfo:canvasInfo, saveBtn:saveBtn});})()") || '{}');
    if (poster.imgOk) break;
  }
  rec('h5 /h5/jobs/' + jobId + ' 点击「生成分享海报」→ 出现 data:image/png 预览 <img>（或非空 canvas）',
    posterClick !== 'not-found' && (poster.imgOk === true || poster.canvasOk === true),
    'click=' + posterClick + ' imgOk=' + poster.imgOk + ' imgCount=' + poster.imgCount + ' srcLen=' + poster.srcLen
    + ' naturalW=' + poster.naturalW + ' canvasOk=' + poster.canvasOk + ' canvas=' + poster.canvasInfo + ' saveBtn=' + poster.saveBtn);
  await shot('h5_job_share.png');
  const shareErrs = cleanErrors();
  rec('h5 /h5/jobs/' + jobId + ' 无控制台错误/未捕获异常', shareErrs.length === 0, shareErrs.join('; ').slice(0, 240));
}

// ============================================================ 汇总
const passed = results.filter((x) => x.okv).length;
const failed = results.filter((x) => !x.okv);
console.log('\n===== M8 UI 检查 PASS ' + passed + '/' + results.length + ' =====');
failed.forEach((f) => console.log('FAIL:', f.n, '|', f.info));
console.log('shots:', fs.readdirSync(SHOT).map((f) => f + ':' + Math.round(fs.statSync(SHOT + '/' + f).size / 1024) + 'KB').join(', '));
ws.close();
process.exit(failed.length ? 1 : 0);
