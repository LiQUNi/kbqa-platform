// Summarizes a LIVE (real provider) sampling run. Conservative tariff, not an invoice.
import fs from 'node:fs';import path from 'node:path';
const [evidenceDir,proxyDir,mode='live',sourceVariant='post-KI01-KI05']=process.argv.slice(2);
if(!evidenceDir||!proxyDir)throw Error('usage: node summarize-live.mjs <evidenceDir> <proxyDir> [mode] [sourceVariant]');
const readRows=file=>fs.existsSync(file)?fs.readFileSync(file,'utf8').replace(/^\uFEFF/,'').trim().split(/\r?\n/).filter(Boolean).map(JSON.parse):[];
const percentile=(v,p)=>{const s=[...v].sort((a,b)=>a-b);return s.length?s[Math.ceil(p*s.length)-1]:null;};
const rows=readRows(path.join(evidenceDir,'cases.jsonl'));
const attempt=JSON.parse(fs.readFileSync(path.join(evidenceDir,'command-result.json'),'utf8'));
const since=Date.parse(attempt.start)-2000;
const all=readRows(path.join(proxyDir,'requests.jsonl'));
const requests=all.filter(r=>r.at&&Date.parse(r.at)>=since&&!r.kind);
const rejections=all.filter(r=>r.at&&Date.parse(r.at)>=since&&r.kind);
const rounds=[];
for(const round of [...new Set(rows.map(r=>r.round))]){
  const batch=rows.filter(r=>r.round===round),answerable=batch.filter(r=>r.originalCaseResult&&!r.originalCaseResult.refusalCase),refusal=batch.filter(r=>r.originalCaseResult&&r.originalCaseResult.refusalCase);
  const errors=batch.filter(r=>r.error||r.answerFailureText||r.gatewayUsage?.some(u=>u.outcome!=='SUCCESS'));
  const latency=batch.filter(r=>r.originalCaseResult).map(r=>r.originalCaseResult.latencyMs),wall=batch.map(r=>r.wallIncludingJudgeMs);
  const start=Date.parse(batch[0].resource.at)-batch[0].wallIncludingJudgeMs,end=Date.parse(batch.at(-1).resource.at),seconds=(end-start)/1000;
  rounds.push({round,n:batch.length,complete:batch.length===77,answerable:answerable.length,refusal:refusal.length,
    documentHits:answerable.filter(r=>r.originalCaseResult.hitAt5).length,citationDocumentHits:answerable.filter(r=>r.originalCaseResult.citationHit).length,
    correctHeuristicRefusals:refusal.filter(r=>r.originalCaseResult.refusalCorrect).length,
    meanOriginalJudge:batch.filter(r=>r.originalCaseResult).reduce((n,r)=>n+r.originalCaseResult.relevance,0)/Math.max(1,batch.filter(r=>r.originalCaseResult).length),
    qaP50Ms:percentile(latency,.5),qaP95Ms:percentile(latency,.95),qaP99Ms:percentile(latency,.99),
    includingJudgeP50Ms:percentile(wall,.5),includingJudgeP95Ms:percentile(wall,.95),includingJudgeP99Ms:percentile(wall,.99),
    samplingWindowSeconds:seconds,issuedQps:batch.length/seconds,errorQueries:errors.length,errorRate:errors.length/batch.length,
    startUtc:new Date(start).toISOString(),endUtc:new Date(end).toISOString(),
    heapMaxSampleBytes:Math.max(...batch.map(r=>r.resource.heapUsed)),
    retrievalTraceMismatches:batch.filter(r=>r.retrievalTraceMatchesDocIds===false).length,
    errors:errors.map(r=>({id:r.id,error:r.error,answerFailureText:r.answerFailureText}))});
}
const state=fs.existsSync(path.join(proxyDir,'budget-state.json'))?JSON.parse(fs.readFileSync(path.join(proxyDir,'budget-state.json'),'utf8')):null;
const summary={generatedAt:new Date().toISOString(),sourceVariant,mode,rounds,questions:rows.length,plannedQuestions:231,
  complete:rows.length===231&&rounds.every(r=>r.complete)&&rounds.every(r=>r.errors.length===0),
  providerRequests:requests.length,localGuardRejections:rejections.length,
  upstreamRetriedRequests:requests.filter(r=>r.upstreamAttempts>1).length,
  unknownUsageRequests:requests.filter(r=>r.usageSource!=='provider'&&r.usageSource!=='fake').length,
  promptTokens:requests.reduce((n,r)=>n+(r.usage?.prompt_tokens??0),0),completionTokens:requests.reduce((n,r)=>n+(r.usage?.completion_tokens??0),0),
  providerReportedCostMicros:requests.reduce((n,r)=>n+(r.actualPeakTariffMicros??0),0),
  gatewayReportedCostMicros:rows.reduce((n,r)=>n+(r.gatewayUsage??[]).reduce((a,u)=>a+u.reportedCostMicros,0),0),
  cumulativeBudget:state&&{limitCny:state.limitCny,openingCny:state.openingAccountedAndReservedCny,accountedCny:state.accountedPeakOrReservedCny,pendingCny:state.pendingCny,halted:state.halted,requestCount:state.requestCount},
  amountKind:'provider-usage-at-conservative-peak-tariff-not-invoice',
  note:'real provider calls; token counts come from provider usage; gateway cost may stay 0 because prices are not configured (KI-12)'};
fs.writeFileSync(path.join(evidenceDir,'summary-live.json'),JSON.stringify(summary,null,2));
console.log(JSON.stringify({complete:summary.complete,questions:summary.questions,requests:summary.providerRequests,unknown:summary.unknownUsageRequests,rejected:summary.localGuardRejections,rounds:rounds.map(r=>({round:r.round,n:r.n,errors:r.errors.length,hit:r.documentHits,cit:r.citationDocumentHits,qP95:r.qaP95Ms,wallP95:r.includingJudgeP95Ms}))}));
