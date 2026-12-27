import fs from 'node:fs';import path from 'node:path';import crypto from 'node:crypto';import {execFileSync} from 'node:child_process';
const root=path.resolve('.'),version=path.join(root,'docs/kbqa-optimization-v1');
const walk=dir=>fs.readdirSync(dir,{withFileTypes:true}).flatMap(x=>x.isDirectory()?walk(path.join(dir,x.name)):[path.join(dir,x.name)]);
const files=walk(version),errors=[];let links=0,jsonFiles=0,sourceHashes=0;
const hash=bytes=>crypto.createHash('sha256').update(bytes).digest('hex');
const secret=process.env.DEEPSEEK_API_KEY;
for(const file of files){
  const bytes=fs.readFileSync(file);
  if(secret&&secret.length>=8&&bytes.includes(Buffer.from(secret)))errors.push('PROVIDER_CREDENTIAL_IN_OUTPUT: '+path.relative(root,file));
  if(/\.(md|mjs|ps1|java|json|jsonl|sql|tsv|txt|tap)$/.test(file)){
    const text=bytes.toString('utf8').replace(/^\uFEFF/,'');
    if(/-----BEGIN (?:RSA |EC |OPENSSH )?PRIVATE KEY-----|sk-[A-Za-z0-9]{24,}/.test(text))errors.push('SENSITIVE_PATTERN: '+path.relative(root,file));
    if(file.endsWith('.md')){
      if(text.includes('\uFFFD'))errors.push('UTF8_REPLACEMENT: '+file);
      for(const match of text.matchAll(/\]\(([^)]+)\)/g)){
        const target=match[1];if(/^[a-z]+:\/\//i.test(target))continue;
        links++;const [name,anchor]=target.split('#');const dest=name?path.resolve(path.dirname(file),name):file;
        if(!fs.existsSync(dest)){errors.push('BROKEN_PATH: '+path.relative(root,file)+' -> '+target);continue;}
        if(anchor&&!fs.readFileSync(dest,'utf8').includes('id="'+anchor+'"'))errors.push('BROKEN_ANCHOR: '+target);
      }
    }
    if(file.endsWith('.json')){try{JSON.parse(text);jsonFiles++;}catch{errors.push('INVALID_JSON: '+path.relative(root,file));}}
    if(file.endsWith('.jsonl')){for(const [index,line]of text.trim().split(/\r?\n/).entries()){if(line)try{JSON.parse(line);}catch{errors.push('INVALID_JSONL: '+file+':'+(index+1));}}}
  }
}
const finalSnapshot=path.join(version,'repair/evidence/final/source-inputs.sha256');
const inputSnapshot=fs.existsSync(finalSnapshot)?finalSnapshot:path.join(version,'baseline/source-inputs.sha256');
for(const line of fs.readFileSync(inputSnapshot,'utf8').replace(/^\uFEFF/,'').trim().split(/\r?\n/)){
  const match=line.match(/^([a-f0-9]{64})  (.+)$/);if(!match){errors.push('BAD_SOURCE_HASH_LINE');continue;}
  if(hash(fs.readFileSync(path.join(root,match[2])))!==match[1])errors.push('SOURCE_INPUT_CHANGED: '+match[2]);sourceHashes++;
}
const git=args=>execFileSync('git',args,{encoding:'utf8',windowsHide:true}).trim();
const allowed=['docs/kbqa-optimization-v1/','src/main/java/com/kbqa/kb/KbQaController.java','src/main/java/com/kbqa/kb/KbQaService.java','src/main/java/com/kbqa/kb/KnowledgeBaseService.java','src/main/java/com/kbqa/kb/repository/DocumentRepository.java','src/main/java/com/kbqa/kb/repository/KbMessageRepository.java','src/test/java/com/kbqa/kb/KbQaServiceTest.java','src/test/java/com/kbqa/kb/KnowledgeBaseServiceTest.java','src/test/java/com/kbqa/kb/S0MinimalRepairTest.java'];
const changes=git(['diff','--name-only']).split(/\r?\n/).filter(Boolean);
if(changes.some(x=>!allowed.some(prefix=>x.startsWith(prefix))))errors.push('OUT_OF_SCOPE_TRACKED_CHANGE: '+changes.find(x=>!allowed.some(prefix=>x.startsWith(prefix))));
if(git(['diff','--cached','--name-only']))errors.push('UNEXPECTED_STAGED_FILES');
const result={at:new Date().toISOString(),markdownFiles:files.filter(x=>x.endsWith('.md')).length,linksChecked:links,jsonParsed:jsonFiles,sourceHashesVerified:sourceHashes,providerCredentialMatches:errors.filter(x=>x.startsWith('PROVIDER_CREDENTIAL')).length,errors};
if(process.argv.includes('--write'))fs.writeFileSync(path.join(version,'evidence/document-checks.json'),JSON.stringify(result,null,2));
console.log(JSON.stringify(result));if(errors.length)process.exitCode=1;
