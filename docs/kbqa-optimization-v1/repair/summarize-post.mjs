// Summarizes the post-repair fake sampling (chain control only, never real quality).
import fs from 'node:fs';import path from 'node:path';
const version=path.resolve('docs/kbqa-optimization-v1');
const dir=path.join(version,'repair/evidence/fake-post-2');
const readRows=file=>fs.existsSync(file)?fs.readFileSync(file,'utf8').replace(/^\uFEFF/,'').trim().split(/\r?\n/).filter(Boolean).map(JSON.parse):[];
const percentile=(values,p)=>{const sorted=[...values].sort((a,b)=>a-b);return sorted.length?sorted[Math.ceil(p*sorted.length)-1]:null;};
const rows=readRows(path.join(dir,'cases.jsonl'));
const allRequests=readRows(path.join(version,'repair/evidence/fake-proxy-post/requests.jsonl'));
const attemptStart=Date.parse(JSON.parse(fs.readFileSync(path.join(dir,'command-result.json'),'utf8')).start);
const afterAttempt=r=>r.at&&Date.parse(r.at)>=attemptStart-2000;
const requests=allRequests.filter(r=>r.kind===undefined&&afterAttempt(r));
const rejections=allRequests.filter(r=>r.kind!==undefined&&afterAttempt(r));
const priorAttemptRequests=allRequests.filter(r=>r.kind===undefined&&!afterAttempt(r)).length;
const rounds=[];
for(const round of [...new Set(rows.map(r=>r.round))]){
  const batch=rows.filter(r=>r.round===round);
  const answerable=batch.filter(r=>r.originalCaseResult&&!r.originalCaseResult.refusalCase);
  const refusal=batch.filter(r=>r.originalCaseResult&&r.originalCaseResult.refusalCase);
  const errors=batch.filter(r=>r.error||r.answerFailureText||r.gatewayUsage?.some(u=>u.outcome!=='SUCCESS'));
  const latency=batch.filter(r=>r.originalCaseResult).map(r=>r.originalCaseResult.latencyMs);
  const wall=batch.map(r=>r.wallIncludingJudgeMs);
  const start=Date.parse(batch[0].resource.at)-batch[0].wallIncludingJudgeMs,end=Date.parse(batch.at(-1).resource.at),seconds=(end-start)/1000;
  rounds.push({round,n:batch.length,plannedN:77,complete:batch.length===77,answerable:answerable.length,refusal:refusal.length,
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
const summary={generatedAt:new Date().toISOString(),sourceVariant:'post-KI01-KI05-repair',mode:'fake',costKind:'fake; provider charge zero',
  metrics:'original document Hit@5/citation-hit and original heuristic refusal/Judge; no chunk-qrels Recall or human faithfulness',
  rounds,questions:rows.length,plannedQuestions:231,complete:rows.length===231&&rounds.every(r=>r.complete)&&rounds.every(r=>r.errors.length===0),
  fakeRequests:requests.length,localGuardRejections:rejections.length,unknownUsageRequests:requests.filter(r=>r.usageSource!=='fake').length,
  priorAttemptRequestsNotCounted:priorAttemptRequests,priorAttemptNote:'attempt 1 stopped on an observer-side transaction error; its round-1 requests are kept in the same proxy log but excluded from this summary',
  knownPromptTokens:requests.reduce((n,r)=>n+(r.usage?.prompt_tokens??0),0),knownCompletionTokens:requests.reduce((n,r)=>n+(r.usage?.completion_tokens??0),0),
  originalGatewayReportedCostMicros:rows.reduce((n,r)=>n+(r.gatewayUsage??[]).reduce((a,u)=>a+u.reportedCostMicros,0),0),
  providerInvoiceActualCny:0,warmupRequests:rounds.length,
  note:'fake fixed response; not real model quality, not a cost measurement, and does not replace the pre-repair LIVE baseline'};
fs.writeFileSync(path.join(dir,'summary-post.json'),JSON.stringify(summary,null,2));
console.log(JSON.stringify({complete:summary.complete,questions:summary.questions,requests:summary.fakeRequests,rounds:rounds.map(r=>({round:r.round,n:r.n,errors:r.errors.length,qP95:r.qaP95Ms,wallP95:r.includingJudgeP95Ms}))}));
