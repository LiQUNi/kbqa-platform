// S0-only isolated runner. Never imports .env or forwards parent model credentials.
import fs from 'node:fs';
import path from 'node:path';
import {spawn} from 'node:child_process';
const [scratch, output, mode = 'verify', ...extra] = process.argv.slice(2);
if (!scratch || !output || !fs.existsSync(path.join(scratch, 'pom.xml'))) throw Error('Expected isolated project and evidence output');
if (fs.existsSync(path.join(scratch,'.env')) || fs.existsSync(path.join(scratch,'.git'))) throw Error('Refuse non-isolated project');
fs.mkdirSync(output,{recursive:true});
const env = {};
for(const key of ['PATH','JAVA_HOME','MAVEN_HOME','USERPROFILE','HOMEDRIVE','HOMEPATH','LOCALAPPDATA','APPDATA','TEMP','TMP','COMSPEC','SystemRoot','SystemDrive','PROCESSOR_ARCHITECTURE','NUMBER_OF_PROCESSORS']) {
  if(process.env[key]) env[key]=process.env[key];
}
Object.assign(env,{
  DEEPSEEK_API_KEY:'s0-fake-not-a-provider-key',SPRING_CONFIG_IMPORT:'',
  SPRING_DATASOURCE_URL:'jdbc:h2:mem:s0-isolated-tests;DB_CLOSE_DELAY=-1',
  SPRING_DATASOURCE_USERNAME:'sa',SPRING_DATASOURCE_PASSWORD:'',SPRING_DATASOURCE_DRIVER_CLASS_NAME:'org.h2.Driver',
  SPRING_AI_OPENAI_BASE_URL:'http://127.0.0.1:1',VECTOR_STORE_TYPE:'memory',MEMORY_TYPE:'memory',
  AGENT_API_KEY:'s0-synthetic-api-key',JWT_SECRET:'s0-isolated-synthetic-jwt-secret-at-least-32-characters',
  ADMIN_PASSWORD:'',REDIS_HEALTH:'false',LEGACY_RAG_ENABLED:'false',ALLOW_CLIENT_MODEL_KEY:'false',
  GATEWAY_PROMPT_STORE_ENABLED:'true',GATEWAY_TIMEOUT_SECONDS:'30',GATEWAY_RETRY_MAX_ATTEMPTS:'1',
  JPA_SHOW_SQL:'false',AI_LOG_LEVEL:'WARN',LOG_LEVEL:'WARN'
});
const args = ['-B',mode,'--no-transfer-progress','-Dprobe.provider.usage=false','-Dprobe.tool.trace=false','-Dqdrant.it=false','-DargLine=-Xmx1024m',...extra];
for(const arg of args) if(/[\s"&|<>]/.test(arg)) throw Error('Unsupported Maven argument');
const command='mvnw.cmd '+args.join(' ');
const start = new Date().toISOString();
const log=fs.openSync(path.join(output,'maven.log'),'w');
const child=spawn('cmd.exe',['/d','/s','/c',command],{cwd:scratch,env,windowsHide:true,windowsVerbatimArguments:true,stdio:['ignore',log,log]});
const samples=[];
const timer=setInterval(()=>samples.push({at:new Date().toISOString(),hostAvailableMemoryBytes:process.availableMemory?.()??null}),1000);
child.on('error',e=>{clearInterval(timer);fs.closeSync(log);throw e;});
child.on('exit',(code,signal)=>{
  clearInterval(timer);fs.closeSync(log);
  fs.writeFileSync(path.join(output,'command-result.json'),JSON.stringify({start,end:new Date().toISOString(),command,args,code,signal,scratch,credentials:'synthetic-only',heapLimitMiB:1024,samples},null,2));
  console.log(JSON.stringify({exitCode:code,signal,output}));process.exitCode=code??1;
});
