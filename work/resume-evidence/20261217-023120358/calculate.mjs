import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
const root = process.argv[2] || path.dirname(fileURLToPath(import.meta.url));
const read = file => fs.readFileSync(path.join(root, file), 'utf8').replace(/^\uFEFF/, '');
const write = (file, value) => fs.writeFileSync(path.join(root, file), value, 'utf8');
const lines = file => read(file).split(/\r?\n/).filter(line => line.trim()).map(line => JSON.parse(line));
const raw = name => lines('raw/' + name + '.jsonl');
const count = (rows, test) => rows.filter(test).length;
const sum = (rows, value) => rows.reduce((total, row) => total + value(row), 0);
const p = (values, percentile) => values.length ?
  [...values].sort((a,b) => a-b)[Math.ceil(values.length * percentile) - 1] : null;
const percent = (n,d) => d ? (100*n/d).toFixed(2) + '%' : 'N/A';
const pair = (n,d) => n + '/' + d + ' (' + percent(n,d) + ')';
const fixed = n => n == null ? 'N/A' : Number(n.toFixed(2));
const timings = values => [fixed(p(values,.5)), fixed(p(values,.95))];
const found = (actual, expected) => actual.some(id => expected.includes(id));
const metrics = [];
function add(group, evidenceType, scenario, metric, num, den, repetitions, independent, evidence, value) {
  metrics.push({group,evidenceType,scenario,metric,numerator:num,denominator:den,
    value:value ?? (den === '' ? num : percent(num,den)), repetitions,independent,evidence});
}
const HIST = '历史重算', STUB = '本轮本地替身', REAL = '本轮真实中间件', SKIP = '未实测';
const inputs = lines('input/eval_set.jsonl');
const history = JSON.parse(read('input/eval-report-post-upgrade-v2.json')).cases;
const lookup = new Map(history.map(c => [c.id,c]));
const duplicates = values => [...new Set(values.filter((v,i) => values.indexOf(v) !== i))];
const refusalTalk = answer => /未找到|没有找到|没有相关|无法提供|无法确认|无法回答|请补充|上传相关文档/.test(answer)
  || (/历史版本|旧版本|1\.0 版|当前有效版本/.test(answer) && /无法|不能|不可|没有|只能/.test(answer));
const historical = inputs.map(i => {
  const r = lookup.get(i.id);
  return {...i, report:r, matched: r && i.space_id === r.spaceId && i.question === r.question &&
    i.tags.includes('no-answer') === r.refusalCase, first: !!r && r.expectedDocIds.includes(r.retrievedDocIds[0]),
    any: !!r && found(r.retrievedDocIds,r.expectedDocIds), previewRefusal: r && refusalTalk(r.answerPreview)};
});
write('raw/historical.jsonl', historical.map(r => JSON.stringify(r)).join('\n') + '\n');
const historyIntegrity = {input:inputs.length, report:history.length,
  duplicateInputIds:duplicates(inputs.map(x=>x.id)), duplicateReportIds:duplicates(history.map(x=>x.id)),
  duplicateInputQuestions:duplicates(inputs.map(x=>x.question)), duplicateReportQuestions:duplicates(history.map(x=>x.question)),
  unexpected:history.filter(r => !inputs.some(i => i.id === r.id)).map(r => r.id),
  mismatches:historical.filter(r => !r.matched).map(r=>r.id)};
const hs = ['全量',...new Set(inputs.map(x=>x.space_id))].map(space => {
  const rows = historical.filter(x=> x.report && (space === '全量' || x.space_id === space));
  const ans = rows.filter(x=>!x.report.refusalCase), ref = rows.filter(x=>x.report.refusalCase);
  const a = count(ans,r=>r.first), b = count(ans,r=>r.any), c = count(ref,r=>r.report.refusalCorrect);
  const reviewed = count(ref,r=>r.previewRefusal), relevance = sum(rows,r=>r.report.relevance);
  const time = timings(rows.map(r=>r.report.latencyMs));
  const v = [a,b,c,reviewed];
  ['首文档命中','前5片段文档命中','历史拒答检测通过','预览可重跑拒答检测'].forEach((name,i)=>
    add(0,HIST,space,name,v[i],i<2?ans.length:ref.length,1,rows.length,'raw/historical.jsonl'));
  add(0,HIST,space,'裁判相关性均值',relevance,rows.length,1,rows.length,'raw/historical.jsonl',(relevance/rows.length).toFixed(3));
  time.forEach((v,i)=> add(0,HIST,space,i===0?'P50 ms':'P95 ms',v,'',1,rows.length,'raw/historical.jsonl'));
  return [space,rows.length,pair(a,ans.length),pair(b,ans.length),pair(c,ref.length),pair(reviewed,ref.length),
    (relevance/rows.length).toFixed(3),...time];
});
const ver = raw('version-queries'), switches = raw('version-switch'), identities = raw('version-identities');
const vs = [];
for (const [scenario,stage,planned] of [['normal','publish',36],['normal','update',36],['normal','rollback',36],
  ['delete','update',12],['write','update',12],['search','update',12]]) {
  const rows = ver.filter(r => r.scenario === scenario && r.stage === stage);
  const valid = rows.filter(r => r.error === null);
  const stale = count(valid,r=>r.stale), hit = count(valid,r=>r.evidenceHit);
  const empty = count(valid,r=>r.empty), errors = rows.length-valid.length;
  const prompt = count(valid,r=>r.candidates.length && r.candidates.length === r.sentChunkIds.length);
  const reps = scenario === 'normal' ? 3 : 1;
  for (const [name,n,d] of [['旧版本混入',stale,valid.length],['当前证据命中',hit,planned],
      ['空召回',empty,planned],['执行错误',errors,planned],['候选全部匹配实传提示词',prompt,planned]]) {
    add(1,STUB,scenario+'/'+stage,name,n,d,reps,12,'raw/version-queries.jsonl');
  }
  vs.push([scenario,stage,rows.length+'/'+planned,pair(stale,valid.length),pair(hit,planned),empty,errors,
    count(rows,r=>r.source==='vector'),count(rows,r=>r.source==='db'),prompt]);
}
for (const sw of switches.filter(r=>r.matched||r.timeout))
  add(1,STUB,sw.stage+' #'+sw.run,'切换首次可用 ms',fixed(sw.msFromAction),'',1,1,'raw/version-switch.jsonl');
const sync = raw('gateway-sync'), event = raw('gateway-events'), stream = raw('gateway-stream'), ledger = raw('usage');
const inBy = new Map();
for (const e of event) {
  const bucket = inBy.get(e.id) ?? [];
  bucket.push(e); inBy.set(e.id,bucket);
}
const met = sync.filter(r=>r.measured && r.id.startsWith('sync-'));
const gs = [], ss = [], trace = [];
const evs = ids => ids.flatMap(r=>inBy.get(r.id) ?? []);
for (const mode of ['A','B','C']) {
  for (const scenario of ['normal','primary-5xx','primary-timeout','both-5xx']) {
    const rows=met.filter(r=>r.mode===mode && r.scenario===scenario), e=evs(rows);
    const label=mode+'/'+scenario, good=rows.filter(r=>r.valid);
    const degraded=count(rows,r=>r.degraded), match=count(rows,r=>r.matchesExpected), thrown=count(rows,r=>r.exception);
    const attempted=count(e,r=>r.event==='stub-received'), r503=count(e,r=>r.event==='stub-5xx');
    const t=count(e,r=>r.event==='transport-timeout'), gt=count(e,r=>r.event==='breaker-ERROR' && r.detail==='GatewayTimeoutException');
    const rejected=count(e,r=>r.event==='breaker-NOT_PERMITTED'), limit=count(e,r=>r.event==='rate-reject'), retry=count(e,r=>r.event==='retry');
    const inFlight=count(rows,r=>r.activeAtReturn>0), time=timings(rows.map(r=>r.latencyMs)), success=timings(good.map(r=>r.latencyMs));
    for (const [name,n,d] of [['有效响应',good.length,rows.length],['固定降级',degraded,rows.length],
      ['结果符合场景断言',match,rows.length],['客户端抛错',thrown,rows.length],
      ['上游尝试/请求',attempted,rows.length],['替身503',r503,''],['替身传输超时',t,''],['网关超时',gt,''],
      ['熔断拒绝',rejected,''],['限流拒绝',limit,''],['重试事件',retry,''],['返回时仍有上游执行',inFlight,rows.length]])
      add(2,STUB,label,name,n,d,30,1,'raw/gateway-sync.jsonl;raw/gateway-events.jsonl',
        name==='上游尝试/请求'?fixed(n/d):undefined);
    [...time,...success].forEach((n,i)=>add(2,STUB,label,
      ['全量P50 ms','全量P95 ms','成功P50 ms','成功P95 ms'][i],n,'',30,1,'raw/gateway-sync.jsonl',n));
    if (mode!=='A' && scenario.startsWith('primary-')){
      const eligible=rows.filter(r=>(inBy.get(r.id)??[]).some(x=>x.model==='primary-local' && (
        ['stub-5xx','transport-timeout'].includes(x.event) || (x.event==='breaker-ERROR' && x.detail==='GatewayTimeoutException'))));
      const backups=count(rows,r=>r.valid&&r.route==='FALLBACK'), afterError=count(eligible,r=>r.valid&&r.route==='FALLBACK');
      add(2,STUB,label,'主故障或被拒时备用成功',backups,rows.length,30,1,'raw/gateway-sync.jsonl');
      add(2,STUB,label,'实际主调用出错时备用成功',afterError,eligible.length,30,1,'raw/gateway-events.jsonl');
    }
    gs.push([label,good.length+'/'+rows.length,degraded+'/'+rows.length,thrown,attempted+'/'+rows.length,r503,t,gt,
      rejected,limit,retry,inFlight,time.join('/'),success.join('/')]);
    const us = ledger.filter(u=>rows.some(r=>r.id===u.conversationId));
    const candidates = us.filter(u=>u.modelId!=='none');
    const expected = sum(rows,r=>r.route==='PRIMARY'?1:r.configuredCandidates.length);
    const complete = count(rows,r=>{
      const expectedModels=r.route==='PRIMARY'?r.configuredCandidates.slice(0,1):r.configuredCandidates;
      const recorded=us.filter(u=>u.conversationId===r.id && u.modelId!=='none');
      return recorded.length===expectedModels.length
        && new Set(recorded.map(u=>u.traceId)).size===1 && recorded.every(u=>u.traceId)
        && expectedModels.every((model,i)=>recorded.some(u=>u.modelId===model && u.routeType===(i?'FALLBACK':'PRIMARY')));
    });
    add(3,REAL,label,'候选记录完整请求',complete,rows.length,30,1,'raw/usage.jsonl;raw/gateway-sync.jsonl');
    trace.push([label,complete+'/'+rows.length,candidates.length+'/'+expected,attempted,us.length,us.length-attempted]);
  }
}
for(const scenario of ['before-first','after-first','cancel']){
  const rows=stream.filter(r=>r.scenario===scenario), e=evs(rows);
  const terminal=scenario==='before-first'?'ON_COMPLETE':scenario==='after-first'?'ON_ERROR':'CANCEL';
  const us=ledger.filter(u=>rows.some(r=>r.id===u.conversationId));
  const correct=count(us,u=>terminal==='ON_COMPLETE'?u.outcome==='SUCCESS' : u.outcome==='ERROR'&&u.errorCode===terminal);
  const valid=count(rows,r=>r.valid), subscribed=count(e,r=>r.event==='stream-subscribed');
  const matching=count(rows,r=>r.signal===terminal), dup=sum(rows,r=>r.duplicateCount);
  const t=timings(rows.map(r=>r.firstMs).filter(n=>n!==null));
  for(const [name,n,d,layer] of [['完整流',valid,rows.length,STUB],['终止信号符合预期',matching,rows.length,STUB],
    ['重复片段',dup,'',STUB],['上游订阅',subscribed,'',STUB],['终止用量记录匹配',correct,rows.length,REAL]])
    add(layer===STUB?2:3,layer,scenario,name,n,d,10,1,'raw/gateway-stream.jsonl;raw/gateway-events.jsonl;raw/usage.jsonl');
  ss.push([scenario,valid+'/'+rows.length,subscribed,matching+'/'+rows.length,dup,t.join('/'),correct+'/'+rows.length]);
}
const permissionRows=raw('permissions');
const auth = permissionRows.filter(r=>!['initial-ask','admin-b-fixture'].includes(r.operation));
const allow = auth.filter(r=>r.expected===200), deny = auth.filter(r=>r.expected===403);
const scope=auth.filter(r=>r.scopeMatches!==null);
const authData=[['应允许',count(allow,r=>r.status===200),allow.length],['应拒绝',count(deny,r=>r.status===403),deny.length],
  ['异常',count(auth,r=>r.exception||![200,403].includes(r.status)),35],['跳过',35-auth.length,35],
  ['历史与模型上下文范围匹配',count(scope,r=>r.scopeMatches),scope.length]];
for (const [name,n,d] of authData) add(4,STUB,'双私有空间',name,n,d,1,35,'raw/permissions.jsonl');
for(const [group,item] of [[1,'Qdrant'],[1,'真实语义缓存'],[3,'Prometheus实际抓取'],[4,'Compose业务启动']])
  add(group,SKIP,item,'执行',0,0,0,0,'raw/docker-engine.txt','N/A');
const provider=ledger.filter(u=>u.usageSource?.toUpperCase()==='PROVIDER' && u.outcome==='SUCCESS' &&
 ['primary-local','backup-local'].includes(u.modelId) && u.promptTokens===7 && u.completionTokens===3);
const priced=count(provider,u=>u.costMicros===16&&u.promptUnitPrice===1250000&&u.completionUnitPrice===2750000);
const missing=ledger.filter(u=>u.conversationId==='trace-missing');
const missingGood=count(missing,u=>u.usageSource?.toUpperCase()==='ESTIMATED'&&u.promptTokens===Math.round('本地模型探针问题'.length/3.5)&&u.completionTokens===0);
add(3,REAL,'固定7/3','定价匹配',priced,provider.length,1,1,'raw/usage.jsonl');
add(3,REAL,'usage缺失','估算标记及值匹配',missingGood,1,1,1,'raw/usage.jsonl');
for (const r of raw('transaction')) add(3,REAL,r.id,'回滚后新增用量行',r.usageRowsAfterRollbackDelta,1,1,1,'raw/transaction.jsonl');
const meters=raw('meters');
const meterSum=(name,stat)=>sum(meters.filter(m=>m.name===name),m=>sum(m.measurements.filter(x=>x.stat===stat),x=>x.value));
const metricChecks = [
 ['调用计数',meterSum('llm_call_total','COUNT'),ledger.length],
 ['时长计数',meterSum('llm_call_duration','COUNT'),ledger.length],
 ['token',meterSum('llm_token_total','COUNT'),sum(ledger,u=>u.promptTokens+u.completionTokens)],
 ['费用微元',meterSum('llm_cost_micros_total','COUNT'),sum(ledger,u=>u.costMicros)],
 ['备用候选计数',meterSum('llm_fallback_total','COUNT'),count(ledger,u=>u.routeType==='FALLBACK')]
];
for (const [name, actual, expected] of metricChecks)
  add(3,REAL,'Micrometer SimpleMeterRegistry',name,actual,expected,1,1,'raw/meters.jsonl;raw/usage.jsonl',actual);
const fields=Object.keys(metrics[0]);
const csv=rows=>rows.map(row=>row.map(v=>'"'+String(v??'').replaceAll('"','""')+'"').join(',')).join('\n')+'\n';
write('metrics.csv','\uFEFF'+csv([fields,...metrics.map(r=>fields.map(k=>r[k]))]));
write('raw/aggregates.json',JSON.stringify({historyIntegrity,hs,vs,gs,ss,trace,authData,metricChecks,
  sourceCounts:{ver:ver.length,sync:sync.length,events:event.length,stream:stream.length,ledger:ledger.length,auth:auth.length},
  identities,switches:switches.filter(r=>r.matched||r.timeout),
  firstMiss:historical.filter(r=>r.report&&!r.report.refusalCase&&!r.first).map(r=>r.id),
  examples:historical.filter(r=>['hb-013','rel-009','hard-002'].includes(r.id)),
  missing,missingGood,priced,provider:provider.length,unknown:ledger.filter(u=>u.conversationId==='trace-unknown'),
  transaction:raw('transaction')},null,2)+'\n');

