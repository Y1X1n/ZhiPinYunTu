// Separate contexts, throw-away browser, same run's IDs. Never attach to the user's browser.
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
try{
 for(const [id,role,route,words] of [
   ['COACH','interviewer','/talent/coach/'+run.sessionId+'/report',['回放','边界']],
   ['INVENTORY','hr','/talent/inventory/'+run.batchId+'/calibration',['校准','审批']],
   ['DEVELOPMENT','hr','/talent/development/'+run.employeeId,['证据','项目经历']],
   ['AUDIT','admin','/admin/logs',['日志']]]){
   const base=role==='admin'?admin:hr;
   const auth=role==='admin'?ctx.adminToken:ctx.accounts[role].token;
   const bc=await browser.newContext({serviceWorkers:'block'});
   const errors=[];
   try{
     const resp=await bc.request.get(gateway+'/api/user/me',{headers:{Authorization:'Bearer '+auth},maxRedirects:0});
     assert.ok(resp.ok());
     const {data}=await resp.json();
     const page=await bc.newPage();
     await page.route('**/*',route=>[base,gateway].includes(new URL(route.request().url()).origin)?route.continue():route.abort());
     page.on('pageerror',()=>errors.push('page'));
     page.on('response',r=>{if(r.status()>=500)errors.push('server')});
     await page.addInitScript(({base,auth,user})=>{
       if(location.origin!==base)return;
       localStorage.setItem('zpy_token',auth);
       localStorage.setItem('zpy_user',JSON.stringify(user));
     },{base,auth,user:data.user||data});
     await page.goto(base+route);
     for(const word of words)await page.getByText(word,{exact:false}).first().waitFor({state:'visible'});
     if(id==='AUDIT'){
       await page.locator('.el-select__wrapper').first().click();
       await page.locator('.el-select-dropdown__item:visible').filter({hasText:'人才管理操作'}).first().click();
       await page.locator('.el-table__body tr').first().waitFor({state:'visible'});
     }
     assert.equal(new URL(page.url()).pathname,route);
     assert.deepEqual(errors,[]);
     cases.push({id,assertions:words.length+2,status:'PASS'});
   }finally{await bc.close()}
 }
 fs.writeFileSync(dir+'/cases.json',JSON.stringify(cases),{mode:0o600});
}finally{await browser.close()}
