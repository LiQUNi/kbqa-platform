import fs from 'node:fs';import path from 'node:path';import assert from 'node:assert/strict';
const version=path.resolve('docs/kbqa-optimization-v1');
const readRows=file=>fs.existsSync(file)?fs.readFileSync(file,'utf8').replace(/^\uFEFF/,'').trim().split(/\r?\n/).filter(Boolean).map(JSON.parse):[];
const percentile=(values,p)=>{const sorted=[...values].sort((a,b)=>a-b);return sorted.length?sorted[Math.ceil(p*sorted.length)-1]:null;};
const tariffSource='https://api-docs.deepseek.com/zh-cn/quick_start/pricing/';
function tariffEstimate(row){
  const usage=row.usage,p=usage?.prompt_tokens,c=usage?.completion_tokens;
  if(!Number.isSafeInteger(p)||!Number.isSafeInteger(c))return null;
  const hit=usage.prompt_cache_hit_tokens??usage.prompt_tokens_details?.cached_tokens;
  const miss=usage.prompt_cache_miss_tokens??(Number.isInteger(hit)?p-hit:null);
  if(!Number.isInteger(hit)||!Number.isInteger(miss)||hit+miss!==p)return null;
  const date=new Date(new Date(row.at).getTime()+8*3600_000);
  const day=date.getUTCDay();
  // All S0 requests occurred on a Sunday. Do not guess Chinese public holidays on weekdays.
  if(day!==0&&day!==6)return null;
  const rates=row.requestedModel==='deepseek-v4-pro'?[15,450,1350]:[2,100,400];
  return (hit*rates[0]+miss*rates[1]+c*rates[2])/1e8;
}
const result={generatedAt:new Date().toISOString(),tariffSource,metrics:'original document Hit@5/citation-hit and original heuristic refusal/Judge; no chunk-qrels Recall or human faithfulness',modes:{}};
for(const mode of ['fake','live']){
  const dir=path.join(version,'evidence',mode==='fake'?'fake-baseline/attempt-2':'live-baseline');
  const rows=readRows(path.join(dir,'cases.jsonl')),allRequests=readRows(path.join(version,'evidence',mode+'-proxy/requests.jsonl'));
  const dispatched=allRequests.filter(r=>!r.kind),requests=mode==='fake'?dispatched.slice(0,696):dispatched,rejections=allRequests.filter(r=>r.kind);
  if(mode==='fake')assert.equal(rows.length,231,'fake must contain 3 complete rounds of 77');
  let cursor=mode==='live'?1:0; // Separate LIVE credential canary.
  const perCase=[],roundResults=[];
  const actualRounds=[...new Set(rows.map(r=>r.round))];
  for(const round of actualRounds){
    const batch=rows.filter(r=>r.round===round);
    assert.equal(requests[cursor++].requestedModel,'deepseek-v4-pro','One QA warmup per fresh round');
    for(const row of batch){
      const block=requests.slice(cursor,cursor+3);cursor+=block.length;
      const complete=block.length===3&&block.every(x=>x.status===200);
      if(complete)assert.deepEqual(block.map(x=>x.requestedModel),['deepseek-v4-pro','deepseek-v4-flash','deepseek-v4-flash']);
      else assert.equal(row.id,rows.at(-1).id,'Only the final interrupted query may have partial attribution');
      const rowEnd=Date.parse(row.resource.at),rowStart=rowEnd-row.wallIncludingJudgeMs;
      assert.ok(block.every(x=>Date.parse(x.at)>=rowStart-1000&&Date.parse(x.at)<=rowEnd+1000),'Proxy requests must fall in this query window');
      const estimates=block.map(tariffEstimate);
      perCase.push({mode,round,id:row.id,association:complete?'serial original runSingle: QA then two Judge calls; validated model sequence, count and timestamp window':'final interrupted query: available dispatched requests and conservative unknown reservation only',completeModelTrace:complete,proxyRequestIds:block.map(x=>x.id),
        promptTokens:complete?block.reduce((n,x)=>n+x.usage.prompt_tokens,0):null,completionTokens:complete?block.reduce((n,x)=>n+x.usage.completion_tokens,0):null,
        tokenSource:mode==='live'?'provider':'fake',conservativePeakTariffCny:mode==='live'?block.reduce((n,x)=>n+x.conservativeMicros,0)/1e6:null,
        scheduledTariffEstimateCny:mode==='live'&&estimates.every(x=>x!==null)?estimates.reduce((a,b)=>a+b,0):null,
        costKind:mode==='live'?'provider usage valued at public tariff; not invoice':'fake; provider charge zero'});
    }
    const answerable=batch.filter(r=>!r.originalCaseResult.refusalCase),refusal=batch.filter(r=>r.originalCaseResult.refusalCase);
    const errors=batch.filter(r=>r.error||r.answerFailureText||r.answer?.includes('当前模型服务繁忙')||r.gatewayUsage?.some(u=>u.outcome!=='SUCCESS')).length;
    const latency=batch.map(r=>r.originalCaseResult.latencyMs),wall=batch.map(r=>r.wallIncludingJudgeMs);
    const start=Date.parse(batch[0].resource.at)-batch[0].wallIncludingJudgeMs,end=Date.parse(batch.at(-1).resource.at),seconds=(end-start)/1000;
    roundResults.push({round,n:batch.length,plannedN:77,complete:batch.length===77,answerable:answerable.length,refusal:refusal.length,documentHits:answerable.filter(r=>r.originalCaseResult.hitAt5).length,
      citationDocumentHits:answerable.filter(r=>r.originalCaseResult.citationHit).length,correctHeuristicRefusals:refusal.filter(r=>r.originalCaseResult.refusalCorrect).length,
      meanOriginalJudge:batch.reduce((n,r)=>n+r.originalCaseResult.relevance,0)/batch.length,qaP50Ms:percentile(latency,.5),qaP95Ms:percentile(latency,.95),qaP99Ms:percentile(latency,.99),
      includingJudgeP50Ms:percentile(wall,.5),includingJudgeP95Ms:percentile(wall,.95),includingJudgeP99Ms:percentile(wall,.99),
      samplingWindowSeconds:seconds,issuedQps:batch.length/seconds,successfulQps:(batch.length-errors)/seconds,errorQueries:errors,errorRate:errors/batch.length,
      startUtc:new Date(start).toISOString(),endUtc:new Date(end).toISOString(),heapMaxSampleBytes:Math.max(...batch.map(r=>r.resource.heapUsed)),
      qualityInterpretation:mode==='fake'?'not a real model quality score':'original automatic evaluation only; not human fact/citation validation'});
  }
  assert.equal(cursor,requests.length,'All charged requests including warmups/canary must be accounted for');
  fs.writeFileSync(path.join(dir,'per-case-token-cost.jsonl'),perCase.map(x=>JSON.stringify(x)).join('\n')+'\n');
  const known=requests.filter(x=>x.usageSource!=='unknown'),unknown=requests.filter(x=>x.usageSource==='unknown'),estimates=known.map(tariffEstimate);
  result.modes[mode]={rounds:roundResults,plannedRounds:3,plannedQuestions:231,complete:rows.length===231&&unknown.length===0,questions:rows.length,providerRequests:mode==='live'?requests.length:0,fakeRequests:mode==='fake'?requests.length:0,
    otherLocalFlowFakeRequests:mode==='fake'?dispatched.length-requests.length:0,localGuardRejections:rejections.length,unknownUsageRequests:unknown.length,unknownReservedCny:unknown.reduce((n,x)=>n+x.conservativeMicros,0)/1e6,
    knownPromptTokens:known.reduce((n,x)=>n+x.usage.prompt_tokens,0),knownCompletionTokens:known.reduce((n,x)=>n+x.usage.completion_tokens,0),
    tokenSource:mode==='live'?'provider':'fake',conservativePeakTotalCny:mode==='live'?requests.reduce((n,x)=>n+x.conservativeMicros,0)/1e6:null,
    scheduledTariffKnownUsageEstimateCny:mode==='live'&&estimates.every(x=>x!==null)?estimates.reduce((a,b)=>a+b,0):null,
    providerInvoiceActualCny:mode==='live'?null:0,budgetHardLimitCny:10,budgetSafetyThresholdCny:9,warmupRequests:actualRounds.length,credentialCanaryRequests:mode==='live'?1:0,
    timestampWindowGatewayRowsAreNotBillingAuthority:true,
    originalGatewayReportedCostMicros:rows.reduce((n,r)=>n+r.gatewayUsage.reduce((a,u)=>a+u.reportedCostMicros,0),0)};
}
fs.writeFileSync(path.join(version,'evidence/summary.json'),JSON.stringify(result,null,2));
console.log(JSON.stringify({questions:Object.fromEntries(Object.entries(result.modes).map(([k,v])=>[k,v.questions])),liveConservativeCny:result.modes.live.conservativePeakTotalCny,knownScheduledEstimateCny:result.modes.live.scheduledTariffKnownUsageEstimateCny,liveComplete:result.modes.live.complete}));
