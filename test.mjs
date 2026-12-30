// SPDX-License-Identifier: Apache-2.0
import {execFileSync} from "node:child_process";
import {join,delimiter,dirname,resolve} from "node:path";
import {fileURLToPath} from "node:url";
import {mkdirSync,readdirSync,mkdtempSync,existsSync} from "node:fs";
const base=dirname(fileURLToPath(import.meta.url));
if(!process.env.MI_HOME)throw Error('Set MI_HOME to the root of your WSO2 MI distribution.');
const jar=process.env.MI_LS_JAR?resolve(process.env.MI_LS_JAR):null, mi=resolve(process.env.MI_HOME);
const plugins=join(mi,'wso2','components','plugins'), lib=join(mi,'wso2','lib');
const zip=join(base,'dist','mi-connector-genericha-1.0.0.zip');
if(!existsSync(zip))throw Error('Run node build.mjs first.');
const root=join(base,'target');
mkdirSync(root,{recursive:true});
const tmp=mkdtempSync(join(root,'test-'));
const cc=readdirSync(plugins).filter(f=>/^(?:synapse-(?:core|commons)|axis2|axiom|handy-uri-templates|com\.fasterxml\.jackson\.core\.jackson-[\w-]+|org\.ops4j\.pax\.logging\.pax-logging-api|json|org\.apache\.ws\.commons\.axiom|org\.apache\.commons\.logging|jaxen|javax\.mail|jakarta\.mail)_.*\.jar$/.test(f)).map(f=>join(plugins,f)).concat(join(lib,'commons-logging-1.2.jar')).join(delimiter);
const cp=[join(plugins,'*'),join(lib,'*')].join(delimiter);
function jdk(command,...args){
 const flags=['-Xms8m','-Xmx112m','-XX:+UseSerialGC','-XX:ActiveProcessorCount=2','-XX:-UsePerfData','-Djava.io.tmpdir='+tmp,'-Dfile.encoding=UTF-8'];
 try{
  return execFileSync(process.env.JAVA_HOME?join(process.env.JAVA_HOME,'bin',command):command,[...flags.map(f=>command==='java'?f:'-J'+f),...args],{cwd:tmp,windowsHide:true,encoding:'utf8',maxBuffer:8*1024*1024});
 }catch(e){console.error((e.stdout||'').slice(-2000),(e.stderr||'').slice(-2000));process.exit(1);}
}
const jobs=[['RunConnector',cc,cp]];
if(jar)jobs.unshift(['ReadPalette',jar,jar]);
else console.log('SKIP: Set MI_LS_JAR to include VS Code palette checks.');
for(const [name,compile,runtime] of jobs){
 jdk('javac','-proc:none','-encoding','UTF-8','-cp',compile,'-d',tmp,join(base,'tests',name+'.java'));
 const out=jdk('java','-Dcarbon.home='+tmp,'-cp',tmp+delimiter+runtime,name,zip,join(base,'examples'));
 if(!out.includes('PASS:'))throw Error(name+' failed');
 console.log(out.split(/\r?\n/).filter(line=>/^(PASS:|NATIVE |ZIP name:|CHECK )/.test(line)).join('\n'));
}
