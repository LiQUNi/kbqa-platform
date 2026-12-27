import http from 'node:http';
import fs from 'node:fs';
import path from 'node:path';
import {pathToFileURL} from 'node:url';

// Prices in micro-CNY/token, conservative peak rates verified 2026-12-27.
export const PRICES = {'deepseek-flash':[2,8],'deepseek-v4-flash':[2,8],'deepseek-v4-pro':[9,27]};
export class Budget {
  constructor(limit=9_000_000,opening=0) { if(!Number.isSafeInteger(opening)||opening<0||opening>=limit)throw Error('INVALID_OPENING_BALANCE');this.limit=limit;this.accounted=opening;this.pending=0;this.busy=false;this.halted=false; }
  reserve(body) {
    if(this.halted) throw Error('ACCOUNTING_HALTED');
    if(this.busy) throw Error('SERIAL_ONLY');
    const rates=PRICES[body.model];
    if(!rates || body.stream || body.tools || body.functions || !Array.isArray(body.messages)) throw Error('REQUEST_NOT_ALLOWED');
    if(!Number.isInteger(body.max_tokens) || body.max_tokens<1 || body.max_tokens>4096) throw Error('OUTPUT_BOUND_REQUIRED');
    if(body.messages.some(m=>typeof m.content!=='string' || !['system','user','assistant'].includes(m.role))) throw Error('TEXT_MESSAGES_ONLY');
    const bytes=Buffer.byteLength(JSON.stringify(body));
    if(bytes>262144) throw Error('INPUT_TOO_LARGE');
    const inputBound=bytes+2048;
    const reserve=inputBound*rates[0]+body.max_tokens*rates[1];
    if(this.accounted+reserve>this.limit) throw Error('BUDGET_EXHAUSTED');
    this.pending=reserve;this.busy=true;
    return {reserve,inputBound,outputBound:body.max_tokens,rates};
  }
  settle(bound,usage) {
    const p=usage?.prompt_tokens,c=usage?.completion_tokens;
    if(!Number.isSafeInteger(p)||!Number.isSafeInteger(c)||p<0||c<0||p>bound.inputBound||c>bound.outputBound) {
      this.accounted+=bound.reserve;this.pending=0;this.busy=false;this.halted=true;
      return {usageSource:'unknown',conservativeMicros:bound.reserve,actualPeakTariffMicros:null};
    }
    const cost=p*bound.rates[0]+c*bound.rates[1];
    this.accounted+=cost;this.pending=0;this.busy=false;
    return {usageSource:'provider',actualPeakTariffMicros:cost,conservativeMicros:cost};
  }
  unknown(bound) { return this.settle(bound,null); }
}

export async function serve(mode,dir,openingFile) {
  if(!['fake','live'].includes(mode)) throw Error('Expected fake/live');
  const capCny=Number(process.env.S0_BUDGET_CAP_CNY??10);
  if(![10,15].includes(capCny)) throw Error('INVALID_CAP_CNY');
  const haltMicros=(capCny-1)*1_000_000;
  const key=mode==='live'?process.env.DEEPSEEK_API_KEY:null;
  if(mode==='live'&&!key) throw Error('Provider credential absent');
  fs.mkdirSync(dir,{recursive:true});
  let opening=null;
  if(openingFile){
    opening=JSON.parse(fs.readFileSync(openingFile,'utf8').replace(/^\uFEFF/,''));
    if(mode!=='live'||!Number.isInteger(opening.limitCny)||opening.limitCny>capCny||opening.pendingCny!==0||!opening.halted)throw Error('INVALID_PRIOR_BUDGET_STATE');
  }
  const openingMicros=opening?Math.round(opening.accountedPeakOrReservedCny*1e6):0;
  if(openingMicros>=haltMicros) throw Error('OPENING_EXCEEDS_CAP');
  const budget=new Budget(haltMicros,openingMicros),rows=[];let requestNo=opening?.requestCount??0;
  // Serialize accounting by queueing instead of rejecting: a fallback attempt may arrive while the
  // previous upstream call is still settling. Queue depth is bounded to keep the guard honest.
  let lock=Promise.resolve(),waiters=0;
  const acquire=async()=>{
    if(waiters>=8) throw Error('SERIAL_ONLY');
    waiters++;let release;const next=new Promise(resolve=>{release=resolve;});const prev=lock;lock=prev.then(()=>next);await prev;waiters--;
    return release;
  };
  const write=(row)=>{rows.push(row);fs.appendFileSync(path.join(dir,'requests.jsonl'),JSON.stringify(row)+'\n');};
  const state=()=>({mode,limitCny:capCny,safetyThresholdCny:capCny-1,openingAccountedAndReservedCny:openingMicros/1e6,openingRequestCount:opening?.requestCount??0,priorBudgetFile:openingFile??null,upstreamDeadlineMs:Number(process.env.S0_UPSTREAM_DEADLINE_MS??62000),accountedPeakOrReservedCny:budget.accounted/1e6,pendingCny:budget.pending/1e6,halted:budget.halted,requestCount:requestNo,tariffSource:'https://api-docs.deepseek.com/zh-cn/quick_start/pricing/',amountKind:mode==='live'?'provider-usage-at-conservative-peak-tariff-not-invoice':'fake-no-provider-charge'});
  const server=http.createServer(async(req,res)=>{
    const send=(code,body)=>{if(!res.destroyed){res.writeHead(code,{'Content-Type':'application/json'});res.end(JSON.stringify(body));}};
    if(req.method==='GET'&&req.url==='/s0/status') return send(200,state());
    if(req.method!=='POST'||!['/chat/completions','/v1/chat/completions'].includes(req.url)) return send(404,{error:{message:'S0_PATH_DENIED',type:'s0_guard'}});
    let raw='',body,bound,release;
    try {
      for await(const chunk of req) {raw+=chunk.toString('utf8');if(Buffer.byteLength(raw)>262144) throw Error('INPUT_TOO_LARGE');}
    } catch(e) {write({at:new Date().toISOString(),kind:'rejected',reason:e.message});return send(400,{error:{message:e.message,type:'s0_guard'}});}
    try {release=await acquire();} catch(e) {write({at:new Date().toISOString(),kind:'rejected',reason:e.message});return send(400,{error:{message:e.message,type:'s0_guard'}});}
    const id=++requestNo,start=Date.now();
    try{ body=JSON.parse(raw);bound=budget.reserve(body); }
    catch(e) {release();write({at:new Date().toISOString(),kind:'rejected',reason:e.message});return send(400,{error:{message:e.message,type:'s0_guard'}});}
    fs.writeFileSync(path.join(dir,'budget-state.json'),JSON.stringify(state(),null,2));
    try {
      let response,status=200,attempts=1;
      if(mode==='fake') {
        const judge=body.messages.some(m=>m.content.includes('只输出一个数字'));
        response={id:'s0-fake-'+id,object:'chat.completion',created:Math.floor(Date.now()/1000),model:body.model,
          choices:[{index:0,message:{role:'assistant',content:judge?'2':'这是 S0 本地 fake 固定响应，仅验证链路，不代表真实质量。[1]'},finish_reason:'stop'}],
          usage:{prompt_tokens:Math.ceil(Buffer.byteLength(raw)/3),completion_tokens:judge?1:30,total_tokens:0}};
        response.usage.total_tokens=response.usage.prompt_tokens+response.usage.completion_tokens;
      } else {
        const deadlineMs=Number(process.env.S0_UPSTREAM_DEADLINE_MS??62000);
        let lastError;
        for(let attempt=1;attempt<=2&&!response;attempt++){
          try {
            const upstream=await fetch('https://api.deepseek.com/chat/completions',{method:'POST',redirect:'error',headers:{'Content-Type':'application/json',Authorization:'Bearer '+key},body:raw,signal:AbortSignal.timeout(deadlineMs)});
            status=upstream.status;
            const content=await upstream.text();
            try{response=JSON.parse(content);}catch{throw Error('NON_JSON_PROVIDER_RESPONSE');}
            attempts=attempt;
          } catch(e) {lastError=e;if(attempt<2) await new Promise(resolve=>setTimeout(resolve,1000));}
        }
        if(!response) throw lastError;
      }
      const settled=budget.settle(bound,response.usage);
      const row={id,at:new Date().toISOString(),mode,requestedModel:body.model,responseModel:response.model??null,status,durationMs:Date.now()-start,finishReason:response.choices?.[0]?.finish_reason??null,upstreamAttempts:attempts,
        inputBound:bound.inputBound,outputBound:bound.outputBound,usage:response.usage??null,...settled};
      if(mode==='fake') Object.assign(row,{usageSource:'fake',actualPeakTariffMicros:null,providerChargeMicros:0});
      write(row);
      // Provider error bodies are not logged or forwarded; avoid credential echo by upstream.
      if(status!==200) send(status,{error:{message:'S0_PROVIDER_HTTP_'+status,type:'s0_upstream'}});
      else send(200,response);
    } catch(e) {
      const settled=budget.unknown(bound);write({id,at:new Date().toISOString(),mode,status:'transport_error',durationMs:Date.now()-start,error:e.name,upstreamAttempts:2,...settled});
      send(502,{error:{message:'S0_UPSTREAM_FAILED_ACCOUNTING_HALTED',type:'s0_guard'}});
    } finally {release();fs.writeFileSync(path.join(dir,'budget-state.json'),JSON.stringify(state(),null,2));}
  });
  await new Promise(resolve=>server.listen(0,'127.0.0.1',resolve));
  const ready={...state(),pid:process.pid,baseUrl:'http://127.0.0.1:'+server.address().port};
  if(opening)fs.writeFileSync(path.join(dir,'opening-budget.json'),JSON.stringify({at:new Date().toISOString(),source:openingFile,priorState:opening,accountedAndReservedMicros:openingMicros,priorUnknownReservationReleased:false,capCny,reason:'continued cumulative accounting under the user-authorized total cap; opening state carried over, budget not reset'},null,2));
  fs.writeFileSync(path.join(dir,'ready.json'),JSON.stringify(ready,null,2));
  console.log(JSON.stringify({mode,baseUrl:ready.baseUrl,evidence:dir}));
  return server;
}
if(process.argv[1]&&import.meta.url===pathToFileURL(path.resolve(process.argv[1])).href) await serve(process.argv[2],process.argv[3],process.argv[4]);
