// Merges the shard re-collection of hard cases into the main LIVE run and summarizes.
import fs from 'node:fs';import path from 'node:path';
const dir=path.resolve(process.argv[2]);
const shardDir=path.resolve(process.argv[3]);
const mainProxy=path.resolve(process.argv[4]);
const shardProxy=path.resolve(process.argv[5]);
const readRows=file=>fs.readFileSync(file,'utf8').replace(/^\uFEFF/,'').trim().split(/\r?\n/).filter(Boolean).map(JSON.parse);
const main=readRows(path.join(dir,'cases.jsonl')),shard=readRows(path.join(shardDir,'cases.jsonl'));
const key=r=>r.round+'|'+r.id;
const failedRow=r=>Boolean(r.error)||Boolean(r.answerFailureText)||!r.answer||
  !(r.gatewayUsage??[]).some(u=>u.outcome==='SUCCESS')||/模型服务繁忙|回答生成失败|请稍后重试|空回复/.test(String(r.answer??''));
const shardMap=new Map(shard.map(r=>[key(r),r]));
const merged=main.map(r=>{const replacement=shardMap.get(key(r));return replacement&&failedRow(r)?replacement:r;});
const replaced=main.filter(r=>shardMap.has(key(r))&&failedRow(r)).length;
fs.writeFileSync(path.join(dir,'cases-merged.jsonl'),merged.map(r=>JSON.stringify(r)).join('\n')+'\n');
const fallback=r=>(r.gatewayUsage??[]).some(u=>u.route==='FALLBACK');
const percentile=(v,p)=>{const s=[...v].sort((a,b)=>a-b);return s.length?s[Math.ceil(p*s.length)-1]:null;};
const rounds=[];
for(const round of [...new Set(merged.map(r=>r.round))]){
  const batch=merged.filter(r=>r.round===round),answerable=batch.filter(r=>r.originalCaseResult&&!r.originalCaseResult.refusalCase),refusal=batch.filter(r=>r.originalCaseResult&&r.originalCaseResult.refusalCase);
  const errors=batch.filter(failedRow);
  const latency=batch.filter(r=>r.originalCaseResult).map(r=>r.originalCaseResult.latencyMs),wall=batch.map(r=>r.wallIncludingJudgeMs);
  rounds.push({round,n:batch.length,complete:batch.length===77,answerable:answerable.length,refusal:refusal.length,
    documentHits:answerable.filter(r=>r.originalCaseResult.hitAt5).length,citationDocumentHits:answerable.filter(r=>r.originalCaseResult.citationHit).length,
    correctHeuristicRefusals:refusal.filter(r=>r.originalCaseResult.refusalCorrect).length,
    meanOriginalJudge:batch.filter(r=>r.originalCaseResult).reduce((n,r)=>n+r.originalCaseResult.relevance,0)/Math.max(1,batch.filter(r=>r.originalCaseResult).length),
    qaP50Ms:percentile(latency,.5),qaP95Ms:percentile(latency,.95),qaP99Ms:percentile(latency,.99),
    includingJudgeP50Ms:percentile(wall,.5),includingJudgeP95Ms:percentile(wall,.95),includingJudgeP99Ms:percentile(wall,.99),
    errorQueries:errors.length,errorCases:errors.map(r=>({id:r.id,error:r.error,answerFailureText:r.answerFailureText})),
    fallbackRouted:batch.filter(fallback).length,shardRows:batch.filter(r=>shardMap.has(key(r))).length});
}
const usage=(proxyDir,evidenceDir)=>{
  const since=Date.parse(JSON.parse(fs.readFileSync(path.join(evidenceDir,'command-result.json'),'utf8')).start)-2000;
  return readRows(path.join(proxyDir,'requests.jsonl')).filter(r=>r.at&&Date.parse(r.at)>=since&&!r.kind);
};
const mainReq=usage(mainProxy,dir),shardReq=usage(shardProxy,shardDir),all=[...mainReq,...shardReq];
const state=JSON.parse(fs.readFileSync(path.join(shardProxy,'budget-state.json'),'utf8'));
const summary={generatedAt:new Date().toISOString(),sourceVariant:'post-KI01-KI05',mode:'live',protocol:{mainRun:'3 rounds x 77 questions, gateway timeout 150s, client read timeout 180s (60s in main run)',shardRun:'same 10 hard cases x 3 rounds re-collected after raising the client read timeout; merged by round+case id'},
  rounds,questions:merged.length,plannedQuestions:231,complete:merged.length===231&&rounds.every(r=>r.complete)&&rounds.every(r=>r.errorQueries===0),
  mainRunProviderRequests:mainReq.length,shardRunProviderRequests:shardReq.length,providerRequests:all.length,
  unknownUsageRequests:all.filter(r=>r.usageSource!=='provider').length,
  promptTokens:all.reduce((n,r)=>n+(r.usage?.prompt_tokens??0),0),completionTokens:all.reduce((n,r)=>n+(r.usage?.completion_tokens??0),0),
  providerReportedCostMicros:all.reduce((n,r)=>n+(r.actualPeakTariffMicros??0),0),
  gatewayReportedCostMicros:merged.reduce((n,r)=>n+(r.gatewayUsage??[]).reduce((a,u)=>a+u.reportedCostMicros,0),0),
  cumulativeBudget:{limitCny:state.limitCny,openingCny:state.openingAccountedAndReservedCny,accountedCny:state.accountedPeakOrReservedCny,pendingCny:state.pendingCny,halted:state.halted,requestCount:state.requestCount},
  amountKind:'provider-usage-at-conservative-peak-tariff-not-invoice',
  replacedRows:replaced,shardRows:shard.length,
  note:'real provider calls under the local budget guard; token counts come from provider usage; gateway cost may stay 0 because prices are not configured (KI-12); refusalCorrect uses the original heuristic'};
fs.writeFileSync(path.join(dir,'summary-live-merged.json'),JSON.stringify(summary,null,2));
console.log(JSON.stringify({complete:summary.complete,questions:summary.questions,replaced,requests:summary.providerRequests,unknown:summary.unknownUsageRequests,budget:summary.cumulativeBudget,rounds:rounds.map(r=>({round:r.round,n:r.n,errors:r.errorQueries,fallback:r.fallbackRouted,hit:r.documentHits,cit:r.citationDocumentHits,refOk:r.correctHeuristicRefusals,qP95:r.qaP95Ms,wallP95:r.includingJudgeP95Ms}))}));
