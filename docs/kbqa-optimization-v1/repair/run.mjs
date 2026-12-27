// Same Maven 3.9.16 distribution bootstrapped by mvnw; direct JVM avoids shell lifecycle ambiguity.
import fs from 'node:fs';import path from 'node:path';import {spawn} from 'node:child_process';
const [scratch,out,goal,...options]=process.argv.slice(2);
if(!scratch||!out||fs.existsSync(path.join(scratch,'.env'))||fs.existsSync(path.join(scratch,'.git')))throw Error('Expected isolated source copy');
const cache=path.join(process.env.USERPROFILE,'.m2/wrapper/dists/apache-maven-3.9.16');
const home=fs.readdirSync(cache).flatMap(d=>[path.join(cache,d),path.join(cache,d,'apache-maven-3.9.16')]).find(d=>fs.existsSync(path.join(d,'bin/m2.conf')));
if(!home)throw Error('Verified wrapper distribution missing');
const boot=fs.readdirSync(path.join(home,'boot')).find(f=>/^plexus-classworlds-.*\.jar$/.test(f));
const env={};for(const name of ['PATH','JAVA_HOME','USERPROFILE','TEMP','TMP','SystemRoot','SystemDrive','APPDATA','LOCALAPPDATA'])if(process.env[name])env[name]=process.env[name];
Object.assign(env,{DEEPSEEK_API_KEY:'s0-synthetic',SPRING_CONFIG_IMPORT:'',SPRING_AI_OPENAI_BASE_URL:'http://127.0.0.1:1',SPRING_DATASOURCE_URL:'jdbc:h2:mem:s0-repair-suite;DB_CLOSE_DELAY=-1',SPRING_DATASOURCE_USERNAME:'sa',SPRING_DATASOURCE_PASSWORD:'',SPRING_DATASOURCE_DRIVER_CLASS_NAME:'org.h2.Driver',VECTOR_STORE_TYPE:'memory',MEMORY_TYPE:'memory',JWT_SECRET:'s0-repair-only-synthetic-jwt-secret-at-least-32-characters',AGENT_API_KEY:'s0-repair-key',REDIS_HEALTH:'false',BOOTSTRAP_ADMIN_USERNAME:'',BOOTSTRAP_ADMIN_PASSWORD:'',ALLOW_CLIENT_MODEL_KEY:'false'});
const args=[`-Dmaven.multiModuleProjectDirectory=${scratch}`,`-Dmaven.home=${home}`,`-Dclassworlds.conf=${path.join(home,'bin/m2.conf')}`,'-classpath',path.join(home,'boot',boot),'org.codehaus.plexus.classworlds.launcher.Launcher','-B',goal,'--no-transfer-progress','-DargLine=-Xmx1024m','-Dprobe.provider.usage=false','-Dprobe.tool.trace=false','-Dqdrant.it=false',...options];
if(fs.existsSync(out))throw Error('Do not overwrite run evidence');fs.mkdirSync(out,{recursive:true});
const log=fs.openSync(path.join(out,'maven.log'),'w'),start=new Date().toISOString();
const child=spawn('java',args,{cwd:scratch,env,windowsHide:true,stdio:['ignore',log,log]});
child.on('error',e=>{throw e;});
child.on('close',(code,signal)=>{fs.closeSync(log);const text=fs.readFileSync(path.join(out,'maven.log'),'utf8');const complete=/BUILD SUCCESS/.test(text)&&code===0;fs.writeFileSync(path.join(out,'command-result.json'),JSON.stringify({start,end:new Date().toISOString(),mavenVersion:'3.9.16',launcher:'direct JVM, same wrapper distribution',args,code,signal,buildSuccessMarker:complete,credentials:'synthetic only'},null,2));console.log(JSON.stringify({code,complete,out}));process.exitCode=complete?0:1;});
