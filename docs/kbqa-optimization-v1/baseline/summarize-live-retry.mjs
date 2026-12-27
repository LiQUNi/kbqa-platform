import fs from 'node:fs';import path from 'node:path';import assert from 'node:assert/strict';
const root=path.resolve('docs/kbqa-optimization-v1'),dir=path.join(root,'evidence/live-baseline-attempt2'),proxy=path.join(root,'evidence/live-proxy-attempt2');
const json=file=>JSON.parse(fs.readFileSync(file,'utf8').replace(/^\uFEFF/,''));
const rows=file=>fs.readFileSync(file,'utf8').replace(/^\uFEFF/,'').trim().split(/\r?\n/).filter(Boolean).map(JSON.parse);
const cases=rows(path.join(dir,'cases.jsonl')),requests=rows(path.join(proxy,'requests.jsonl')),opening=json(path.join(proxy,'opening-budget.json'));
const dispatched=requests.filter(x=>!x.kind),state=json(path.join(proxy,'budget-state.json'));
assert.equal(opening.accountedAndReservedMicros,1560099);assert.equal(opening.priorUnknownReservationReleased,false);
assert.equal(dispatched[0].id,205);assert.ok(state.accountedPeakOrReservedCny<=10);
const percentile=(a,p)=>[...a].sort((x,y)=>x-y)[Math.ceil(p*a.length)-1];
function tariff(r){
  if(!r.usage)return null;
  const h=r.usage.prompt_cache_hit_tokens??r.usage.prompt_tokens_details?.cached_tokens,m=r.usage.prompt_cache_miss_tokens??(r.usage.prompt_tokens-h),c=r.usage.completion_tokens;
  if(![h,m,c].every(Number.isSafeInteger)||h+m!==r.usage.prompt_tokens)return null;
  const day=new Date(Date.parse(r.at)+8*3600_000).getUTCDay();if(day!==0&&day!==6)return null;
  const rates=r.requestedModel==='deepseek-v4-pro'?[15,450,1350]:[2,100,400];return(h*rates[0]+m*rates[1]+c*rates[2])/1e8;
}
let index=0;const perCase=[],rounds=[];
for(const round of [...new Set(cases.map(x=>x.round))]){
  const batch=cases.filter(x=>x.round===round);assert.equal(dispatched[index++].requestedModel,'deepseek-v4-pro');
  for(const row of batch){
    const block=dispatched.slice(index,index+3);index+=block.length;
    const complete=block.length===3&&block.every(x=>x.status===200);
    if(complete)assert.deepEqual(block.map(x=>x.requestedModel),['deepseek-v4-pro','deepseek-v4-flash','deepseek-v4-flash']);
    else assert.equal(row.id,cases.at(-1).id,'Only final interrupted query may have a partial trace');
    const end=Date.parse(row.resource.at),start=end-row.wallIncludingJudgeMs;
    assert.ok(block.every(x=>Date.parse(x.at)>=start-1000&&Date.parse(x.at)<=end+1000));
    const t=block.map(tariff);
    perCase.push({id:row.id,round,completeModelTrace:complete,proxyRequestIds:block.map(x=>x.id),tokenSource:'provider',promptTokens:complete?block.reduce((n,x)=>n+x.usage.prompt_tokens,0):null,completionTokens:complete?block.reduce((n,x)=>n+x.usage.completion_tokens,0):null,conservativePeakCny:block.reduce((n,x)=>n+x.conservativeMicros,0)/1e6,scheduledTariffEstimateCny:t.every(x=>x!==null)?t.reduce((a,b)=>a+b,0):null,costKind:'token usage priced from public schedule; not invoice'});
  }
  const answerable=batch.filter(x=>!x.originalCaseResult.refusalCase),refusals=batch.filter(x=>x.originalCaseResult.refusalCase);
  const errors=batch.filter(x=>x.error||x.answerFailureText||x.answer?.includes('当前模型服务繁忙')||x.gatewayUsage.some(u=>u.outcome!=='SUCCESS')).length;
  const latencies=batch.map(x=>x.originalCaseResult.latencyMs),wall=batch.map(x=>x.wallIncludingJudgeMs);
  const start=Date.parse(batch[0].resource.at)-batch[0].wallIncludingJudgeMs,end=Date.parse(batch.at(-1).resource.at),seconds=(end-start)/1000;
  rounds.push({round,actualQueries:batch.length,plannedQueries:77,complete:batch.length===77,answerable:answerable.length,refusals:refusals.length,documentHits:answerable.filter(x=>x.originalCaseResult.hitAt5).length,citationDocumentHits:answerable.filter(x=>x.originalCaseResult.citationHit).length,correctHeuristicRefusals:refusals.filter(x=>x.originalCaseResult.refusalCorrect).length,meanOriginalJudge:batch.reduce((n,x)=>n+x.originalCaseResult.relevance,0)/batch.length,qaP50Ms:percentile(latencies,.5),qaP95Ms:percentile(latencies,.95),qaP99Ms:percentile(latencies,.99),includingJudgeP50Ms:percentile(wall,.5),includingJudgeP95Ms:percentile(wall,.95),includingJudgeP99Ms:percentile(wall,.99),issuedQps:batch.length/seconds,successfulQps:(batch.length-errors)/seconds,errorQueries:errors,errorRate:errors/batch.length,startUtc:new Date(start).toISOString(),endUtc:new Date(end).toISOString(),heapMaxSampleBytes:Math.max(...batch.map(x=>x.resource.heapUsed)),retrievalTraceMismatches:batch.filter(x=>x.retrievalTraceMatchesDocIds===false).length});
}
assert.equal(index,dispatched.length,'Every dispatched request must be linked or a warmup');
const known=dispatched.filter(x=>x.usage),unknown=dispatched.filter(x=>!x.usage),estimated=known.map(tariff);
const addedPeak=dispatched.reduce((n,x)=>n+x.conservativeMicros,0)/1e6;
assert.ok(Math.abs(state.accountedPeakOrReservedCny-(1.560099+addedPeak))<0.0000001,'Cumulative budget must retain opening costs');
const summary={generatedAt:new Date().toISOString(),sourceBase:'fbaf129126d2351cfac40422e10085f36ce71864',protocol:'CP-009 instrument correction only; source HTTP 60s, guard 62s, same 10-CNY cumulative budget',plannedQueries:231,actualQueries:cases.length,complete:cases.length===231&&rounds.every(x=>x.complete)&&unknown.length===0,rounds,newDispatchedRequests:dispatched.length,newKnownPromptTokens:known.reduce((n,x)=>n+x.usage.prompt_tokens,0),newKnownCompletionTokens:known.reduce((n,x)=>n+x.usage.completion_tokens,0),newUnknownRequests:unknown.length,newGuardRejections:requests.filter(x=>x.kind).length,openingConservativeAndReservedCny:1.560099,openingUnknownReservedCny:0.186669,additionalConservativePeakCny:addedPeak,cumulativeConservativeAndReservedCny:state.accountedPeakOrReservedCny,newScheduledKnownEstimateCny:estimated.every(x=>x!==null)?estimated.reduce((a,b)=>a+b,0):null,providerInvoiceActualCny:null,warmups:rounds.length,newCanary:0,deadlineCorrection:'Initial 28s cutoff was instrumentation behavior, not a proven 28s application failure. Original aborted evidence retained.'};
fs.writeFileSync(path.join(dir,'per-case-token-cost.jsonl'),perCase.map(x=>JSON.stringify(x)).join('\n')+'\n');
fs.writeFileSync(path.join(root,'evidence/summary-live-attempt2.json'),JSON.stringify(summary,null,2));
console.log(JSON.stringify({complete:summary.complete,queries:summary.actualQueries,cumulativeCny:summary.cumulativeConservativeAndReservedCny}));
