// Post-repair normal flow: real MySQL + Redis, packaged application, local fake model only.
import fs from 'node:fs';import path from 'node:path';
import {spawn,execFileSync} from 'node:child_process';
import {browserFlow} from '../baseline/browser-flow.mjs';
const root=process.cwd(),version=path.join(root,'docs/kbqa-optimization-v1');
const read=file=>JSON.parse(fs.readFileSync(file,'utf8').replace(/^\uFEFF/,''));
const scratch=fs.readFileSync('D:/CodexData/kbqa-runs/last-post-scratch.txt','utf8').trim();
const resources=read(path.join(version,'repair/evidence/components-current/verified.json'));
const proxy=read(path.join(version,'repair/evidence/fake-proxy-post-flow/ready.json'));
const attempt=process.argv[2]??'attempt-1';
if(!/^attempt-[0-9]+$/.test(attempt))throw Error('Invalid attempt');
const out=path.join(version,'repair/evidence/post-flow',attempt);if(fs.existsSync(out))throw Error('Refuse overwriting evidence');fs.mkdirSync(out,{recursive:true});
const mysql=resources.components.find(x=>x.component==='mysql'),redis=resources.components.find(x=>x.component==='redis');
function readDocker(id){return JSON.parse(execFileSync('docker',['inspect','--format','{{json .}}',id],{encoding:'utf8',windowsHide:true}));}
for(const r of [mysql,redis]){
  const actual=readDocker(r.id);
  if(actual.Config.Labels['kbqa.s0.run']!==resources.owner||actual.State.Status!=='running')throw Error('Component ownership/state mismatch');
}
const mysqlPort=mysql.ports['3306/tcp'][0].HostPort,redisPort=redis.ports['6379/tcp'][0].HostPort;
const database='kbqa_s0_post';
execFileSync('docker',['exec','-e','MYSQL_PWD=s0-synthetic-root',mysql.id,'mysql','-uroot','--batch','-e',`CREATE DATABASE IF NOT EXISTS ${database}; GRANT ALL PRIVILEGES ON ${database}.* TO 's0user'@'%';`],{windowsHide:true});
const env={};for(const key of ['PATH','JAVA_HOME','USERPROFILE','TEMP','TMP','SystemRoot','SystemDrive'])if(process.env[key])env[key]=process.env[key];
Object.assign(env,{DEEPSEEK_API_KEY:'s0-fake-not-a-provider-key',SPRING_CONFIG_IMPORT:'',VECTOR_STORE_TYPE:'memory',MEMORY_TYPE:'redis',JWT_SECRET:'s0-component-synthetic-jwt-secret-at-least-32-characters',AGENT_API_KEY:'s0-http-key',ALLOW_CLIENT_MODEL_KEY:'false',BOOTSTRAP_ADMIN_USERNAME:'',BOOTSTRAP_ADMIN_PASSWORD:''});
const args=['-Xmx512m','-jar',path.join(scratch,'target/kbqa-platform-1.0.0-SNAPSHOT.jar'),
  '--server.address=127.0.0.1','--server.port=0','--spring.config.import=',
  `--spring.datasource.url=jdbc:mysql://127.0.0.1:${mysqlPort}/${database}?allowPublicKeyRetrieval=true&useSSL=false&serverTimezone=UTC`,
  '--spring.datasource.username=s0user','--spring.datasource.password=s0-synthetic-db','--spring.datasource.driver-class-name=com.mysql.cj.jdbc.Driver',
  '--spring.jpa.hibernate.ddl-auto=update','--spring.ai.openai.api-key=s0-fake-not-a-provider-key',`--spring.ai.openai.base-url=${proxy.baseUrl}`,
  '--agent.storage.vector-store=memory','--agent.storage.memory=redis','--agent.security.api-key=s0-http-key',
  '--agent.security.rate-limit-per-minute=10000','--agent.gateway.cache.enabled=false','--spring.ai.retry.max-attempts=1',
  '--spring.data.redis.host=127.0.0.1',`--spring.data.redis.port=${redisPort}`,'--spring.data.redis.password=',
  '--spring.autoconfigure.exclude=org.springframework.ai.vectorstore.qdrant.autoconfigure.QdrantVectorStoreAutoConfiguration',
  '--logging.level.com.kbqa=INFO','--logging.level.org.springframework.ai=WARN'];
const log=fs.openSync(path.join(out,'app.log'),'w');
const java=spawn('java',args,{cwd:scratch,env,windowsHide:true,stdio:['ignore',log,log]});
let exited=false;java.on('exit',()=>{exited=true;});
const checks=[],password='s0-synthetic-password';
let base;
function record(x){checks.push({...x,at:new Date().toISOString()});fs.writeFileSync(path.join(out,'checks.json'),JSON.stringify(checks,null,2));}
async function request(name,route,{method='GET',body,token,form,expected=200}={}){
  const headers={'X-API-Key':'s0-http-key'};if(token)headers.Authorization='Bearer '+token;
  if(body)headers['Content-Type']='application/json';
  const response=await fetch(base+route,{method,headers,body:form??(body?JSON.stringify(body):undefined),signal:AbortSignal.timeout(45000)});
  const value=await response.json();
  const safe={...value};delete safe.token;delete safe.password;delete safe.passwordHash;
  record({case:name,path:route,method,expectedStatus:expected,status:response.status,pass:response.status===expected,body:Array.isArray(value)?value:safe});
  return value;
}
try{
  for(let i=0;i<120;i++){
    const text=fs.readFileSync(path.join(out,'app.log'),'utf8'),match=text.match(/Tomcat started on port (\d+)/);
    if(match){base='http://127.0.0.1:'+match[1];break;}
    if(exited)throw Error('Application exited before readiness');
    await new Promise(resolve=>setTimeout(resolve,500));
  }
  if(!base)throw Error('Application readiness deadline');
  fs.writeFileSync(path.join(out,'runtime.json'),JSON.stringify({base,pid:java.pid,heapLimitMiB:512,model:'local fake only',mysqlOwner:mysql.owner,redisOwner:redis.owner,sourceVariant:'post-KI01-KI05-repair'},null,2));
  const owner=await request('register-owner','/api/auth/register',{method:'POST',body:{username:'s0owner',password}});
  const reader=await request('register-reader','/api/auth/register',{method:'POST',body:{username:'s0reader',password}});
  const space=await request('owner-create-space','/api/kb/spaces',{method:'POST',token:owner.token,body:{name:'S0 合成政策空间',description:'仅隔离审计，不是真实企业政策',visibility:'private'}});
  if(!owner.token||!reader.token||!space.id)throw Error('Fixture setup failed');
  await request('grant-reader',`/api/kb/spaces/${space.id}/members`,{method:'POST',token:owner.token,body:{userId:reader.userId,role:'reader'}});
  async function upload(text){const form=new FormData();form.append('file',new Blob([text],{type:'text/plain'}),'s0-policy.txt');return request('owner-upload',`/api/kb/spaces/${space.id}/documents`,{method:'POST',token:owner.token,form});}
  const doc=await upload('【明确模拟】合成政策第一版：退改需在出发前24小时提出；仅用于本地审计。');
  const ask=()=>request('reader-ask',`/api/kb/spaces/${space.id}/ask`,{method:'POST',token:reader.token,body:{question:'合成政策退改规则是什么？',conversationId:'s0-reader-policy'}});
  const first=await ask();record({case:'first-answer-citation',pass:first.citations?.length>0&&first.citations.every(c=>c.versionNo===1)});
  await upload('【明确模拟】合成政策第二版：退改需在出发前48小时提出；仅用于本地审计。');
  const second=await ask();record({case:'second-version-citation',pass:second.citations?.length>0&&second.citations.every(c=>c.versionNo===2)});
  await request('owner-rollback',`/api/kb/documents/${doc.id}/rollback/1`,{method:'POST',token:owner.token});
  const rolled=await ask();record({case:'rollback-citation',pass:rolled.citations?.length>0&&rolled.citations.every(c=>c.versionNo===1)});
  const readerHistory=await request('reader-reads-own-conversation',`/api/kb/spaces/${space.id}/conversations/s0-reader-policy/messages`,{token:reader.token});
  record({case:'reader-history-has-answer',pass:Array.isArray(readerHistory)&&readerHistory.some(m=>m.role==='assistant')});
  await request('admin-reads-same-space-conversation',`/api/kb/spaces/${space.id}/conversations/s0-reader-policy/messages`,{token:owner.token});
  await browserFlow(scratch,base,{readerUsername:'s0reader',password,spaceId:space.id},out);
  const forbiddenUpload=new FormData();forbiddenUpload.append('file',new Blob(['S0_SYNTHETIC_READER_UPLOAD']),'forbidden.txt');
  await request('reader-upload-forbidden',`/api/kb/spaces/${space.id}/documents`,{method:'POST',token:reader.token,form:forbiddenUpload,expected:403});
  await request('revoke-reader',`/api/kb/spaces/${space.id}/members/${reader.userId}`,{method:'DELETE',token:owner.token});
  await request('revoked-reader-ask',`/api/kb/spaces/${space.id}/ask`,{method:'POST',token:reader.token,body:{question:'合成政策退改规则？'},expected:403});
  await request('redis-chat','/api/chat/simple',{method:'POST',token:owner.token,body:{message:'S0_REDIS_SYNTHETIC_MARKER',conversationId:'s0-redis',model:'deepseek-v4-flash',useTools:'false'}});
  await request('redis-history','/api/chat/history/s0-redis',{token:owner.token});
  const redisKeys=execFileSync('docker',['exec',redis.id,'redis-cli','--scan','--pattern','chat:*'],{encoding:'utf8',windowsHide:true});fs.writeFileSync(path.join(out,'redis-keys.txt'),redisKeys);
  const sql=`SELECT VERSION(), DATABASE(), CURRENT_USER(), @@transaction_isolation; SHOW GRANTS FOR CURRENT_USER; SELECT TABLE_NAME, TABLE_ROWS FROM information_schema.TABLES WHERE TABLE_SCHEMA='${database}'; SELECT TABLE_NAME, CONSTRAINT_NAME, CONSTRAINT_TYPE FROM information_schema.TABLE_CONSTRAINTS WHERE TABLE_SCHEMA='${database}'; SELECT TABLE_NAME, INDEX_NAME, NON_UNIQUE, COLUMN_NAME FROM information_schema.STATISTICS WHERE TABLE_SCHEMA='${database}' ORDER BY TABLE_NAME, INDEX_NAME, SEQ_IN_INDEX; SELECT TRIGGER_NAME FROM information_schema.TRIGGERS WHERE TRIGGER_SCHEMA='${database}'; SELECT ROUTINE_NAME, ROUTINE_TYPE FROM information_schema.ROUTINES WHERE ROUTINE_SCHEMA='${database}'; SELECT COUNT(*) AS documents FROM kb_document; SELECT COUNT(*) AS versions FROM kb_document_version; SELECT COUNT(*) AS chunks FROM kb_chunk; SELECT document_id, COUNT(*) AS active_count FROM kb_document_version WHERE active=true GROUP BY document_id HAVING COUNT(*)>1;`;
  fs.writeFileSync(path.join(out,'mysql-preflight.sql'),sql);
  fs.writeFileSync(path.join(out,'mysql-catalog.tsv'),execFileSync('docker',['exec','-e','MYSQL_PWD=s0-synthetic-db',mysql.id,'mysql','-us0user','-D'+database,'--batch','-e',sql],{encoding:'utf8',windowsHide:true}));
  fs.writeFileSync(path.join(out,'mysql-schema.sql'),execFileSync('docker',['exec','-e','MYSQL_PWD=s0-synthetic-db',mysql.id,'mysqldump','-us0user','--no-data','--skip-comments','--skip-add-drop-table','--no-tablespaces',database],{encoding:'utf8',windowsHide:true}));
}catch(e){record({case:'component-flow-exception',pass:false,error:e.name,message:e.message});process.exitCode=1;}
finally{java.kill();fs.closeSync(log);record({case:'owned-app-stopped',pid:java.pid,pass:true});}
console.log(JSON.stringify({output:out,checks:checks.length,failed:checks.filter(x=>x.pass===false).length}));
