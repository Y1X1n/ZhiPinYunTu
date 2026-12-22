// 国金证券命题改造 UI 验收（headless Chrome 自启自灭，独立 CDP 9230，不抢焦点）
// 运行前：全栈（网关 18080、hr-web 5173、admin-web 5175、AI、talent-service）已启动并已执行 bootstrap_guojin_demo.py
// 运行：node scripts/e2e/ui_check_talent.mjs
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { spawn, spawnSync } from 'node:child_process';

const CDP_PORT = Number(process.env.TALENT_CDP_PORT || 9230);
const CDP = `http://127.0.0.1:${CDP_PORT}`;
const GW = process.env.GJ_GATEWAY_URL || 'http://127.0.0.1:18080';
const HR_BASE = process.env.GJ_HR_BASE || 'http://localhost:5173';
const ADMIN_BASE = process.env.GJ_ADMIN_BASE || 'http://localhost:5175';
const SHOT_DIR = process.env.GJ_SHOT_DIR || 'docs/acceptance/screenshots/talent';
fs.mkdirSync(SHOT_DIR, { recursive: true });

const CHROME_EXE = process.env.CHROME_PATH || 'C:/Program Files/Google/Chrome/Application/chrome.exe';
const PROFILE_DIR = fs.mkdtempSync(path.join(os.tmpdir(), 'zpy-talent-chrome-'));
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const results = [];
const rec = (name, ok, info = '') => {
  results.push({ name, ok, info });
  console.log((ok ? '[PASS] ' : '[FAIL] ') + name + (info ? ' | ' + String(info).slice(0, 180) : ''));
};

async function login(phone, password) {
  const r = await fetch(GW + '/api/user/auth/login', {
    method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ phone, password }),
  });
  const j = await r.json();
  if (j.code !== 0) throw new Error(`login failed ${phone}: ${j.message}`);
  return j.data;
}

async function apiGet(token, path) {
  const r = await fetch(GW + '/api' + path, { headers: { Authorization: 'Bearer ' + token } });
  return r.json();
}

const chrome = spawn(CHROME_EXE, [
  '--headless=new', `--remote-debugging-port=${CDP_PORT}`, `--user-data-dir=${PROFILE_DIR}`,
  '--window-size=1440,900', '--no-first-run', '--no-default-browser-check', '--disable-gpu', 'about:blank',
], { stdio: 'ignore', windowsHide: true });

let ws = null;
let cleanupDone = false;
function cleanup() {
  if (cleanupDone) return;
  cleanupDone = true;
  try { if (ws) ws.close(); } catch {}
  try { spawnSync('taskkill', ['/PID', String(chrome.pid), '/F', '/T'], { stdio: 'ignore', windowsHide: true }); } catch {}
  try { fs.rmSync(PROFILE_DIR, { recursive: true, force: true }); } catch {}
}
process.on('exit', cleanup);
process.on('SIGINT', () => { cleanup(); process.exit(1); });

let passed = 0;
let failed = 0;
try {
  for (let i = 0; i < 60; i++) {
    try { await fetch(CDP + '/json/version'); break; } catch { await sleep(500); }
  }
  const pages = await (await fetch(CDP + '/json/list')).json();
  const page = pages.find((p) => p.type === 'page');
  ws = new WebSocket(page.webSocketDebuggerUrl);
  await new Promise((res, rej) => { ws.onopen = res; ws.onerror = rej; });
  let seq = 0;
  const pending = new Map();
  let events = [];
  ws.onmessage = (ev) => {
    const m = JSON.parse(ev.data);
    if (m.id) {
      const p = pending.get(m.id);
      if (p) { pending.delete(m.id); m.error ? p.reject(new Error(JSON.stringify(m.error))) : p.resolve(m.result); }
      return;
    }
    if (m.method === 'Runtime.exceptionThrown') {
      events.push('EXC: ' + String(m.params.exceptionDetails.exception?.description || m.params.exceptionDetails.text || '').slice(0, 200));
    } else if (m.method === 'Runtime.consoleAPICalled' && m.params.type === 'error') {
      events.push('CONSOLE_ERR: ' + m.params.args.map((a) => a.value || a.description || '').join(' ').slice(0, 200));
    }
  };
  const cdp = (method, params = {}) => new Promise((resolve, reject) => {
    const id = ++seq; pending.set(id, { resolve, reject });
    ws.send(JSON.stringify({ id, method, params }));
  });
  await cdp('Page.enable');
  await cdp('Runtime.enable');
  await cdp('Emulation.setDeviceMetricsOverride', { width: 1440, height: 900, deviceScaleFactor: 1, mobile: false });

  const evalJs = async (expr) => (await cdp('Runtime.evaluate', { expression: expr, returnByValue: true, awaitPromise: true })).result?.value;
  const bodyText = async () => (await evalJs("(document.body?document.body.innerText:'')")) || '';
  const cleanErrors = () => events.filter((e) => !/favicon|ResizeObserver/i.test(e));

  async function nav(url, waitMs = 2000) {
    events = [];
    await cdp('Page.navigate', { url });
    for (let i = 0; i < 20; i++) {
      await sleep(400);
      const t = await bodyText();
      if (t.length > 120) break;
    }
    await sleep(waitMs);
  }
  async function setAuth(token, user) {
    await evalJs("localStorage.setItem('zpy_token', " + JSON.stringify(token) + "); localStorage.setItem('zpy_user', " + JSON.stringify(JSON.stringify(user)) + "); true");
  }
  async function shot(name) {
    const r = await cdp('Page.captureScreenshot', { format: 'png' });
    fs.writeFileSync(path.join(SHOT_DIR, name), Buffer.from(r.data, 'base64'));
  }
  async function checkPage(name, url, mustInclude, forbidden = ['页面建设中']) {
    await nav(url, 2300);
    const text = await bodyText();
    const p = await (await evalJs('location.pathname')) || '';
    const errs = cleanErrors();
    const miss = mustInclude.filter((m) => !text.includes(m));
    rec(`${name} 路径与核心内容`, (p.startsWith(url.replace(HR_BASE, '').replace(ADMIN_BASE, '')) || !url.startsWith('http')) && miss.length === 0, miss.length ? `缺少文案: ${miss.join(',')} | path=${p}` : `path=${p}`);
    rec(`${name} 无建设中占位与前端运行异常`, forbidden.every((f) => !text.includes(f)) && errs.length === 0, errs.join(' ; '));
  }

  const acc = {
    hr: await login('13988000001', 'Zpy@123456'),
    biz: await login('13988000002', 'Zpy@123456'),
    itv: await login('13988000003', 'Zpy@123456'),
    rev: await login('13988000004', 'Zpy@123456'),
    adm: await login('13800000000', 'Admin@123456'),
  };

  // 0) 演示账号一键填充卡：5 个账号按钮齐全且点击回填手机号与密码
  await nav(HR_BASE + '/login', 1200);
  const fillRes = await evalJs(`(() => {
    const btns = Array.from(document.querySelectorAll('button')).filter(b => /王人力|李投行|张面试|赵复核|陈研究/.test(b.textContent || ''));
    if (btns.length !== 5) return { count: btns.length };
    btns[0].click();
    return { count: btns.length, clicked: true };
  })()`);
  await sleep(300);
  const fillVals = await evalJs(`(() => {
    const p = document.querySelector('input[placeholder="请输入手机号"]');
    const pw = document.querySelector('input[placeholder="请输入密码（至少 8 位）"]');
    return { phone: p ? p.value : '', pwLen: pw ? pw.value.length : 0 };
  })()`);
  rec('登录页演示账号一键填充卡 5 按钮可回填手机号与密码', fillRes?.count === 5 && fillVals?.phone === '13988000001' && fillVals?.pwLen >= 8, JSON.stringify({ fillRes, fillVals }));
  await shot('ui_00_demo_login_fill.png');

  // 1) 五角色菜单权限与路由守卫
  const rolesSpec = [
    { key: 'hr', auth: acc.hr, must: ['人才管理工作台', '识人对练大厅', '人才盘点批次', '员工发展总览', '知识与胜任锚点库', '业务角色与数据权限'], mustNot: [] },
    { key: 'itv', auth: acc.itv, must: ['人才管理工作台', '识人对练大厅', '我的发展意愿'], mustNot: ['人才盘点批次', '业务角色与数据权限'] },
    { key: 'biz', auth: acc.biz, must: ['人才盘点批次', '员工发展总览'], mustNot: ['业务角色与数据权限'] },
    { key: 'rev', auth: acc.rev, must: ['人才盘点批次'], mustNot: ['业务角色与数据权限'] },
  ];
  for (const rs of rolesSpec) {
    await nav(HR_BASE + '/login', 800);
    await setAuth(rs.auth.token, rs.auth.user);
    await nav(HR_BASE + '/talent/dashboard', 2600);
    const menuText = await evalJs("([].slice.call(document.querySelectorAll('.layout-menu')).map(e=>e.innerText||'').join(' | '))");
    const miss = rs.must.filter((m) => !menuText.includes(m));
    const extra = rs.mustNot.filter((m) => menuText.includes(m));
    rec(`角色 ${rs.key} 侧栏菜单权限精确匹配`, miss.length === 0 && extra.length === 0, `missing=${miss} extra=${extra}`);
    await shot(`ui_01_menu_${rs.key}.png`);
  }

  // 面试官直接访问无权限 /talent/inventory 被前端守卫重定向
  await nav(HR_BASE + '/login', 600);
  await setAuth(acc.itv.token, acc.itv.user);
  await nav(HR_BASE + '/talent/inventory', 2500);
  const pAfterGuard = await evalJs('location.pathname');
  rec('面试官直接访问 /talent/inventory 被路由守卫重定向', pAfterGuard !== '/talent/inventory', pAfterGuard);

  // 2) 用 hr 真实上下文跑各主页面
  await nav(HR_BASE + '/login', 600);
  await setAuth(acc.hr.token, acc.hr.user);

  await checkPage('对练大厅页', HR_BASE + '/talent/coach', ['场景', '候选人']);
  await shot('ui_02_coach_hall.png');

  // 查找真实会话与盘点批次用于详情页截图
  const sessions = await apiGet(acc.itv.token, '/talent/coach/sessions?page=1&pageSize=20');
  const completedSess = (sessions?.data?.items || []).find((s) => s.status === 'COMPLETED' || s.reportStatus === 'DONE');
  if (completedSess) {
    await nav(HR_BASE + '/login', 400);
    await setAuth(acc.itv.token, acc.itv.user);
    await checkPage('对练报告与回放页', `${HR_BASE}/talent/coach/${completedSess.id}/report`, ['回放', '边界']);
    await shot('ui_04_coach_report_top.png');
    await evalJs(`(()=>{const els=[...document.querySelectorAll('h1,h2,h3,p,div,span')].filter(e=>e.offsetParent!==null && e.children.length<=3 && (e.innerText||'').trim().startsWith('逐轮问答与原声')); if(els.length){els[0].scrollIntoView({block:'start'}); return true;} return false;})()`);
    await sleep(600);
    const st1 = await evalJs("(()=>{const m=document.querySelector('.el-main')||document.scrollingElement; return m?m.scrollTop:0;})()");
    await shot('ui_04_replay_evidence.png');
    rec('报告回放区真实滚动定位并截图', st1 > 100, `scrollTop=${st1}`);
    await evalJs(`(()=>{const els=[...document.querySelectorAll('h1,h2,h3,p,div,span')].filter(e=>e.offsetParent!==null && e.children.length<=3 && ((e.innerText||'').includes('揭示复盘') || (e.innerText||'').includes('隐藏信息复盘') || (e.innerText||'').includes('候选人隐藏'))); if(els.length){els[els.length-1].scrollIntoView({block:'start'}); return true;} return false;})()`);
    await sleep(600);
    await shot('ui_04_revealed_playbook.png');
  } else {
    rec('存在已完成对练报告用于截图', false, '无 COMPLETED 会话，请先跑 e2e_talent_g2_coach.py');
  }

  await nav(HR_BASE + '/login', 400);
  await setAuth(acc.hr.token, acc.hr.user);
  await checkPage('盘点批次列表页', HR_BASE + '/talent/inventory', ['批次']);
  await shot('ui_05_inventory_list.png');

  const batches = await apiGet(acc.hr.token, '/talent/inventory/batches?page=1&pageSize=20');
  const bList = batches?.data?.items || [];
  if (bList.length) {
    const pickForImport = bList[0];
    await checkPage('盘点导入与异常检查页', `${HR_BASE}/talent/inventory/${pickForImport.id}/import`, ['对账', '规则']);
    await shot('ui_05_headcount_reconcile.png');

    try {
      await fetch(GW + `/api/talent/inventory/batches/${pickForImport.id}/insights`, {
        method: 'POST', headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + acc.hr.token },
        body: JSON.stringify({ force: false }),
      });
      for (let k = 0; k < 40; k++) {
        await sleep(2500);
        const ins = await apiGet(acc.hr.token, `/talent/inventory/batches/${pickForImport.id}/insights`);
        const st = ins?.data?.insightStatus;
        if (st === 'DONE' || st === 'FAILED') break;
      }
    } catch (e) { console.log('[info] trigger insight for screenshot skipped:', String(e).slice(0, 80)); }
    await checkPage('人才分布九宫格与三栏洞察页', `${HR_BASE}/talent/inventory/${pickForImport.id}/analysis`, ['数据事实', '分析线索', '待核实']);
    await shot('ui_06_ninebox.png');
    await evalJs(`(()=>{const els=[...document.querySelectorAll('h1,h2,h3,p,div,span')].filter(e=>e.offsetParent!==null && e.children.length<=3 && /^([①1][、. ]?)?数据事实$/.test((e.innerText||'').trim())); if(els.length){els[0].scrollIntoView({block:'center'}); return true;} const alt=[...document.querySelectorAll('*')].filter(e=>e.offsetParent!==null && e.children.length===0 && (e.innerText||'').includes('数据事实')); if(alt.length){alt[0].scrollIntoView({block:'center'}); return true;} return false;})()`);
    await sleep(600);
    await shot('ui_06_ai_three_columns.png');

    await checkPage('盘点校准与审批工作台页', `${HR_BASE}/talent/inventory/${pickForImport.id}/calibration`, ['校准', '审批']);
    await shot('ui_07_calibration_form.png');
  } else {
    rec('存在盘点批次用于详情页 UI 验收', false, '无批次数据，请先跑 e2e_talent_g3_inventory.py');
  }

  await checkPage('员工发展总览页', HR_BASE + '/talent/development', ['正式', '意愿']);
  await shot('ui_08_dev_list.png');
  const devEmps = await apiGet(acc.hr.token, '/talent/dev/employees?page=1&pageSize=20');
  const firstEmp = (devEmps?.data?.items || [])[0];
  if (firstEmp) {
    await checkPage('员工发展详情与证据门禁页', `${HR_BASE}/talent/development/${firstEmp.employeeId}`, ['证据', '项目经历']);
    await shot('ui_08_dev_evidence_gate.png');
  }

  // 员工本人自服务门户
  await nav(HR_BASE + '/login', 400);
  await setAuth(acc.itv.token, acc.itv.user);
  await checkPage('员工本人我的发展意愿页', HR_BASE + '/talent/my-development', ['发展意愿']);
  await shot('ui_09_my_wish.png');

  await nav(HR_BASE + '/login', 400);
  await setAuth(acc.hr.token, acc.hr.user);
  await checkPage('知识库五类配置页', HR_BASE + '/talent/knowledge', ['STAR', '锚点']);
  await shot('ui_09_kb_anchors.png');
  await checkPage('规则参数与权重配置页', HR_BASE + '/talent/rules', ['规则', '权重']);
  await shot('ui_09_rule_weight_block.png');
  await checkPage('业务角色与数据权限页', HR_BASE + '/talent/access', ['角色', '范围']);
  await shot('ui_09_access_assign.png');

  // 管理端日志第 7 源
  await nav(ADMIN_BASE + '/admin/login', 800);
  await setAuth(acc.adm.token, acc.adm.user);
  await nav(ADMIN_BASE + '/admin/logs', 2400);
  const admMenuOrText = await bodyText();
  rec('admin-web 操作日志页加载正常且无前端异常', admMenuOrText.includes('日志') && !admMenuOrText.includes('页面建设中') && cleanErrors().length === 0, cleanErrors().join(';'));
  await evalJs("(()=>{const el=document.querySelector('.el-select__wrapper'); if(el){el.click(); return true;} return false;})()");
  await sleep(900);
  await evalJs("(()=>{const items=[].slice.call(document.querySelectorAll('.el-select-dropdown__item')).filter(x=>x.offsetParent!==null && (x.innerText||'').includes('人才管理操作')); if(items.length){items[0].click(); return true;} return false;})()");
  await sleep(1800);
  const logsAfter = await bodyText();
  rec('admin-web 选择「人才管理操作」筛选有审计记录', logsAfter.includes('人才管理') || logsAfter.includes('TALENT'), logsAfter.slice(0, 200));
  await shot('ui_10_admin_talent_logs.png');
} catch (err) {
  rec('UI 验收脚本异常中断', false, String(err && err.stack || err));
} finally {
  cleanup();
}

passed = results.filter((r) => r.ok).length;
failed = results.length - passed;
console.log(`\n[ui_check_talent] ${passed}/${results.length} passed, ${failed} failed; screenshots in ${path.resolve(SHOT_DIR)}`);
process.exit(failed > 0 ? 1 : 0);
