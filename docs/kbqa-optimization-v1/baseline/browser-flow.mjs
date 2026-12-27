import fs from 'node:fs';
import path from 'node:path';
import {pathToFileURL} from 'node:url';
export async function browserFlow(scratch,base,fixture,out){
  const {chromium}=await import(pathToFileURL(path.join(scratch,'browser-tools/node_modules/playwright/index.mjs')).href);
  const browser=await chromium.launch({headless:true,executablePath:'C:/Program Files/Google/Chrome/Application/chrome.exe',args:['--disable-extensions','--disable-background-networking']});
  const results=[];
  try{
    const context=await browser.newContext({viewport:{width:1365,height:900}});
    await context.route('**/*',route=>new URL(route.request().url()).origin===base?route.continue():route.abort());
    const page=await context.newPage();
    page.on('response',r=>{if(new URL(r.url()).origin===base)results.push({kind:'http',path:new URL(r.url()).pathname,status:r.status()});});
    await page.goto(base,{waitUntil:'domcontentloaded'});
    await page.locator('#settingsBtn').click();await page.locator('#settingsKey').fill('s0-http-key');await page.locator('#saveSettingsBtn').click();
    await page.locator('#authBtn').click();await page.locator('#loginUsername').fill(fixture.readerUsername);await page.locator('#loginPassword').fill(fixture.password);await page.locator('#doLoginBtn').click();
    await page.locator('#authModal').waitFor({state:'hidden'});
    await page.waitForFunction(id=>Array.from(document.querySelector('#kbSpaceSelect').options).some(o=>o.value===id),fixture.spaceId);
    await page.locator('#kbSpaceSelect').selectOption(fixture.spaceId);
    await page.locator('#input').fill('合成政策的退改规则是什么？');await page.locator('#sendBtn').click();
    await page.locator('[id^="msg-"]').first().waitFor({state:'visible'});
    const citations=await page.locator('.citation-ref').count();
    if(citations)await page.locator('.citation-ref').first().click();
    const body=await page.locator('#messages').innerText();
    const evidence={kind:'assertion',case:'ordinary-reader-login-select-query-citation',role:'space reader, global user',hasFakeAnswer:body.includes('fake 固定响应'),citationControls:citations,pass:body.includes('fake 固定响应')&&citations>0};results.push(evidence);
    await page.screenshot({path:path.join(out,'browser-reader.png'),fullPage:true});
    await context.close();
  }catch(e){results.push({kind:'error',error:e.name,message:e.message});}
  finally{await browser.close();fs.writeFileSync(path.join(out,'browser-results.json'),JSON.stringify(results,null,2));}
  return results;
}
