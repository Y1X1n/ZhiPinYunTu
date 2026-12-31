// Each role uses a fresh browser context and the accounts created by this run.
import fs from 'node:fs';
import {createRequire} from 'node:module';
import assert from 'node:assert/strict';
const {GJ_PRIVATE:dir,GJ_HR_URL:hr,GJ_ADMIN_URL:admin,GJ_GATEWAY_URL:gateway}=process.env;
assert.ok(dir && process.env.GJ_STAGE==='ui');
const load=name=>JSON.parse(fs.readFileSync(dir+'/'+name+'.json','utf8'));
const run=load('ids'),ctx=load('zpy_guojin_demo');
const {chromium}=createRequire(import.meta.url)('playwright-core');
const browser=await chromium.launch({headless:true,executablePath:process.env.GJ_CHROMIUM});
const cases=[];
let current, step;
function checkpoint(failures=[]) {
  fs.writeFileSync(dir+'/progress.tmp',JSON.stringify({cases,failures}),{mode:0o600});
  fs.renameSync(dir+'/progress.tmp',dir+'/progress.json');
}
function check(value, name) {
  step=name;
  current.assertions++;
  checkpoint(value ? [] : [[cases.length,current.assertions]]);
  if (!value) {
    // Record an assertion only when check() actually failed. A Playwright timeout
    // elsewhere in this section is an execution error, not a failed check.
    fs.writeFileSync(dir+'/failures.json',JSON.stringify([[cases.length,current.assertions]]),{mode:0o600});
    assert.fail(name);
  }
}
async function session(role, work) {
  const base=role==='admin'?admin:hr;
  const bc=await browser.newContext({serviceWorkers:'block'});
  try {
    const page=await bc.newPage(), errors=[];
    page.setDefaultTimeout(15000);
    await page.route('**/*',route=>[base,gateway].includes(new URL(route.request().url()).origin)
      ?route.continue():route.abort());
    page.on('pageerror',()=>errors.push('page'));
    page.on('response',r=>{if(r.status()>=500)errors.push('server')});
    if(role) {
      const auth=role==='admin'?ctx.adminToken:ctx.accounts[role].token;
      step=role+'-profile';
      const resp=await bc.request.get(gateway+'/api/user/me',{headers:{Authorization:'Bearer '+auth},maxRedirects:0});
      check(resp.ok(),step);
      const {data,code}=await resp.json();
      check(code===0 && data,step);
      await page.addInitScript(({base,auth,user})=>{
        if(location.origin!==base)return;
        localStorage.setItem('zpy_token',auth);
        localStorage.setItem('zpy_user',JSON.stringify(user));
      },{base,auth,user:data.user||data});
    }
    async function visit(route,words,label) {
      step=label;
      await page.goto(base+route);
      for(const [i,word] of words.entries()){
        step=label+'-text-'+i;
        await page.waitForFunction(w=>document.body.innerText.includes(w),word);
        check((await page.locator('body').innerText()).includes(word),step);
      }
      check(new URL(page.url()).pathname===route,label+'-route');
      check(!(await page.locator('body').innerText()).includes('页面建设中'),label+'-placeholder');
      if (process.env.GJ_SCREENSHOTS && ['report','analysis','evidence','personal'].includes(label)) {
        step=label+'-screenshot';
        await page.locator('.el-loading-mask:visible').first().waitFor({state:'hidden'});
        await page.screenshot({path:process.env.GJ_SCREENSHOTS+'/'+label+'.png',animations:'disabled',
          mask:[page.locator('input,textarea,.layout-header,.user-name')],fullPage:false});
      }
    }
    await work(page,visit);
    check(errors.length===0,(role||'login')+'-page-errors');
  }finally{await bc.close()}
}
const menus=[
  ['hr',['人才管理工作台','识人对练大厅','人才盘点批次','员工发展总览','知识与胜任锚点库','业务角色与数据权限'],[]],
  ['interviewer',['人才管理工作台','识人对练大厅','我的发展意愿'],['人才盘点批次','业务角色与数据权限']],
  ['biz',['人才盘点批次','员工发展总览'],['业务角色与数据权限']],
  ['reviewer',['人才盘点批次'],['业务角色与数据权限']]
];
async function section(id,work){
  current={id,assertions:0,status:'FAIL'};
  cases.push(current);
  checkpoint();
  await work();
  current.status='PASS';
}
try{
  await section('COACH',async()=>{
    await session(null,async(page,visit)=>{
      await visit('/login',['演示账号一键填充'],'demo');
      const cards=page.getByRole('button',{name:/王人力|李投行|张面试|赵复核|陈研究/});
      check(await cards.count()===5,'demo-cards');
      await cards.first().click();
      check(await page.getByPlaceholder('请输入手机号').evaluate(e=>e.value.length===11),'demo-phone');
      check(await page.getByPlaceholder('请输入密码（至少 8 位）').evaluate(e=>e.value.length>=8),'demo-password');
      step='real-login';
      await page.locator('.login-submit').click();
      await page.waitForURL(u=>u.pathname==='/talent/dashboard');
      await page.locator('.layout-menu').getByText('人才管理工作台',{exact:true}).first().waitFor({state:'visible'});
      check(new URL(page.url()).pathname==='/talent/dashboard','real-login');
    });
    for(const [role,must,forbidden] of menus){
      await session(role,async(page,visit)=>{
        await visit('/talent/dashboard',['人才管理工作台'],role+'-dashboard');
        step=role+'-menu';
        const menu=page.locator('.layout-menu');
        await menu.getByText(must[0],{exact:true}).first().waitFor({state:'attached'});
        for(const [i,title] of must.entries()) check(await menu.getByText(title,{exact:true}).count()>0,role+'-menu-'+i);
        for(const [i,title] of forbidden.entries()) check(await menu.getByText(title,{exact:true}).count()===0,role+'-hidden-'+i);
        if(role==='hr'){
          step='approval-filter';
          await page.getByTestId('todo-inv-approve').click();
          await page.waitForURL(u=>u.pathname==='/talent/inventory' && u.searchParams.get('status')==='PENDING_APPROVAL');
          check((await page.getByTestId('batch-status-filter').innerText()).includes('待审批'),step);
          await page.getByTestId('reset-batch-filter-btn').click();
          await page.waitForURL(u=>!u.searchParams.has('status'));
          check(!(await page.getByTestId('batch-status-filter').innerText()).includes('待审批'),'approval-filter-clear');
        }
        if(role==='interviewer'){
          step='practice-filter';
          check(!await page.getByTestId('todo-inv-all').count(),'interviewer-no-inventory-todo');
          await page.getByTestId('todo-coach-active').click();
          await page.waitForURL(u=>u.searchParams.get('status')==='IN_PROGRESS');
          check((await page.getByTestId('history-status-filter').innerText()).includes('进行中'),step);
          step='inventory-guard';
          await page.goto(hr+'/talent/inventory');
          await page.waitForURL(u=>u.pathname!=='/talent/inventory');
          const path=new URL(page.url()).pathname;
          check(path!=='/talent/inventory' && path!=='/login','inventory-guard');
          await visit('/talent/coach',['场景','候选人'],'lobby');
          await visit('/talent/coach/'+run.sessionId+'/report',['回放','边界'],'report');
          await visit('/talent/my-development',['发展意愿'],'personal');
        }
      });
    }
  });
  await section('INVENTORY',()=>session('hr',async(page,visit)=>{
    const batch='/talent/inventory/'+run.batchId;
    await visit('/talent/inventory',['批次'],'batches');
    await visit(batch+'/import',['对账','规则'],'import');
    await visit(batch+'/analysis',['数据事实','分析线索','待核实'],'analysis');
    await visit(batch+'/calibration',['校准','审批'],'calibration');
    step='approved-calibration';
    await page.getByTestId('approved-banner').waitFor();
    await page.getByTestId('rating-comparison').waitFor();
    await page.getByTestId('only-calibrated-check').click();
    await page.getByTestId('saved-evidence').waitFor();
    const detail=page.getByTestId('emp-detail-panel');
    const text=await detail.innerText();
    check(['绩效等级','潜力等级','上岗准备度','生效结果','理由','材料'].every(label=>text.includes(label)), 'rating-labels');
    check(!/rawJson|parsedJson|employee_no|proposedPerf|reasonCode|evidenceNote|未保存/.test(text), 'business-language');
    check(!await page.getByTestId('calib-form-panel').count() && !await page.getByTestId('submit-batch-btn').count(), 'approved-readonly');
    await detail.getByText('核对导入明细',{exact:false}).first().click();
    const source=await detail.getByRole('table',{name:'核对导入明细'}).innerText();
    check(['文件原值','系统识别结果','工号','绩效等级','潜力等级'].every(label=>source.includes(label)), 'source-fields');
    for(const width of [390,1024,1440]){
      await page.setViewportSize({width,height:860});
      check(await page.locator('main').evaluate(m=>m.scrollWidth<=m.clientWidth+2 && document.body.scrollWidth<=innerWidth+2),'calibration-width-'+width);
    }
    await visit('/talent/inventory/'+run.duplicateBatchId+'/import',['对账','规则'],'duplicate');
    step='duplicate-filter';
    await page.getByRole('tab',{name:/异常问题列表/}).click();
    await page.locator('.filter-select-rule .el-select__wrapper').click();
    await page.locator('.el-select-dropdown__item:visible').filter({hasText:'R02'}).first().click();
    const issue=page.getByTestId('issues-table').locator('tr').filter({has:page.getByText('R02',{exact:true})}).first();
    await issue.getByText('查看原始行').first().click();
    const table=page.getByTestId('related-row-page');
    const rows=table.locator('.el-table__body tr');
    const ids=()=>rows.evaluateAll(rr=>rr.map(r=>r.cells[2].innerText.trim()));
    step='duplicate-first';
    await rows.nth(49).waitFor({state:'attached'});
    const first=await ids();
    check(first.length===50 && new Set(first).size===50,'duplicate-first');
    step='duplicate-next';
    await page.locator('.el-drawer:visible .btn-next').click();
    await rows.nth(1).waitFor({state:'detached'});
    await rows.first().waitFor({state:'attached'});
    const last=await ids();
    check(last.length===1 && last[0] && !first.includes(last[0]),'duplicate-last');
    step='duplicate-back';
    await page.locator('.el-drawer:visible .btn-prev').click();
    await rows.nth(49).waitFor({state:'attached'});
    check(JSON.stringify(await ids())===JSON.stringify(first),'duplicate-back');
  }));
  await section('DEVELOPMENT',()=>session('hr',async(page,visit)=>{
    await visit('/talent/development',['正式','意愿'],'overview');
    step='development-scope';
    await page.waitForFunction(()=>document.querySelector('[data-testid=development-stats] strong')?.innerText.match(/^\d+$/));
    const totals=await page.getByTestId('development-stats').locator('strong').evaluateAll(els=>els.map(el=>Number(el.innerText)));
    check(totals.length===4 && totals[0]>100 && totals[0]===totals[1]+totals[2]+totals[3],step);
    await page.getByTestId('development-stats').getByRole('button',{name:/核心证据不足/}).click();
    await page.waitForFunction(n=>document.querySelector('.filter-meta')?.innerText.includes('共 '+n+' 名员工'),totals[3]);
    check((await page.getByTestId('evidence-level-filter').innerText()).includes('核心证据不足'),'development-scope-filter');
    await visit('/talent/development/'+run.employeeId,['证据','项目经历'],'evidence');
    await visit('/talent/knowledge',['STAR','锚点'],'knowledge');
    await visit('/talent/rules',['规则','权重'],'rules');
    for(const [tab,label] of [['对练反馈权重','综合得分'],['发展证据要求','不同证据条件下的判断']]){
      step='trial-'+label;
      await page.getByRole('tab',{name:tab}).click();
      await page.getByTestId('rule-trial-btn').click();
      const drawer=page.getByTestId('trial-result-drawer');
      await drawer.getByText(label,{exact:true}).waitFor();
      check(!/companyId|dimensionScores|weightSum|minOfficialEvals/.test(await drawer.innerText()),step);
      await page.keyboard.press('Escape');
      await drawer.waitFor({state:'hidden'});
    }
    await visit('/talent/access',['角色','范围'],'access');
  }));
  await section('AUDIT',()=>session('admin',async(page,visit)=>{
    await visit('/admin/logs',['日志'],'audit');
    step='audit-filter';
    await page.locator('.el-select__wrapper').first().click();
    await page.locator('.el-select-dropdown__item:visible').filter({hasText:'人才管理操作'}).first().click();
    const row=page.locator('.el-table__body tr').first();
    await row.waitFor({state:'visible'});
    check(await row.isVisible(),'audit-rows');
  }));
}catch(error){
  fs.writeFileSync(dir+'/failure.json',JSON.stringify({step,kind:error.name}),{mode:0o600});
  process.exitCode=1;
}finally{
  fs.writeFileSync(dir+'/cases.json',JSON.stringify(cases),{mode:0o600});
  await browser.close();
}
