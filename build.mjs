// SPDX-License-Identifier: Apache-2.0
import {execFileSync} from "node:child_process";
import {join,delimiter,dirname,resolve} from "node:path";
import {fileURLToPath} from "node:url";
import {mkdirSync,writeFileSync,readFileSync,readdirSync,mkdtempSync} from "node:fs";
const base=dirname(fileURLToPath(import.meta.url));
if (!process.env.MI_HOME) throw Error('Set MI_HOME to the root of your WSO2 MI distribution.');
const target=join(base,"target"), dist=join(base,"dist"), name="mi-connector-genericha-1.0.0";
for(const d of [target,dist])mkdirSync(d,{recursive:true});
const tmp=mkdtempSync(join(target,'build-')), stage=join(tmp,name);
const save=(path,text)=>{mkdirSync(dirname(path),{recursive:true});writeFileSync(path,text.trim()+'\n','utf8')};
const write=(k,v)=>save(join(stage,k),v);
mkdirSync(stage,{recursive:true});
writeFileSync(join(stage,'LICENSE'),readFileSync(join(base,'LICENSE')));
const esc=s=>s.replaceAll('&','&amp;').replaceAll('"','&quot;').replaceAll('<','&lt;').replaceAll('>','&gt;');
const xml='<?xml version="1.0" encoding="UTF-8"?>\n';
const ns='http://ws.apache.org/ns/synapse';
const provider=['providerId','Provider ID','Unique provider identifier, for example A.',true];
const mappings=[
 provider,
 ['providerTemplate','Provider JSON template','Prefix JSON with json: for literal input, e.g. json:{"ref":"$id:string"}.',true],
 ['esbTemplate','Shared ESB JSON template','Specify once per mapping type. Use json:{"id":"$id:string"} for literal JSON.']
];
const operations={
 configureProviders:['Configure Providers','Add one named provider per step.',[
  provider,['endpointKey','Endpoint key','Existing MI address or HTTP endpoint key.',true],
  ['method','HTTP method','POST, PUT, PATCH or DELETE.',false,'POST'],
  ['path','Relative path','Optional relative path beginning with /.'],
  ['beforeCall','Before call sequence','Optional MI sequence key for authentication or outgoing logging.'],
  ['afterCall','After call sequence','Optional MI sequence key for the original provider response.'],
  ['callSequence','Call sequence','Optional MI sequence key to replace the native call. Must return a JSON body and HTTP_SC.'],
  ['onFault','Fault sequence hook','Optional MI sequence for a transport failure before recovery.']
 ]],
 configureRouting:['Configure Routing','Choose a single, load balance or failover endpoint by key.',[
  ['routeKey','Routing endpoint key','An existing MI endpoint key. Only configured provider destinations are allowed.',true,'','stringOrExpression'],
  ['maxAttempts','Maximum attempts','1 to 8, limited by distinct provider count.',false,'1'],
  ['replaySafe','Safe to repeat','Enable only when repeating this operation is safe.',false,'false'],
  ['http','Retry HTTP status codes','Comma separated, for example 502,503.'],
  ['transport','Retry transport error codes','Comma separated MI codes. Requires fault handling.'],
  ['forwardHeaders','Forward header names','Comma separated, for example X-Correlation-ID.'],
  ['onComplete','Completion sequence','Optional sequence key after final mapping.']
 ]],
 requestMapping:['Request Mapping','Map ESB JSON input to one provider request.',mappings],
 responseMapping:['Response Mapping','Map a successful provider response to ESB JSON.',[...mappings,
  ['successPointer','Success JSON pointer','Optional additional success check. For example /success.'],
  ['successEquals','Expected JSON value','JSON literal, for example true, 1 or "OK".']
 ]],
 errorMapping:['Error Mapping','Map provider errors and define an optional local fault format.',[...mappings,
  ['faultTemplate','Shared technical fault JSON','Optional json: template using $haStatus:integer, $haProvider:string, $haReason:string.']
 ]],
 execute:['Execute','Run configured routing and mappings, or supply a full Generic HA definition.',[
  ['definition','Full JSON definition','Optional alternative to form steps. Use json: before literal JSON or an expression returning JSON.',false,'','stringOrExpression'],
  ['routeAlias','Route alias','Optional route alias inside a full definition.',false,'','stringOrExpression'],
  ['resumeFault','Resume after failure','Set true only in the calling faultSequence for an active invocation.',false,'false']
 ]]
};
const step=t=>`<class name="community.mi.genericha.ConnectorStep"><property name="step" value="${t}"/></class>`;
const hook=(k,alt='',guard='')=>`<filter xpath="${guard}string-length(get-property('genericHa.${k}')) &gt; 0"><then><sequence key="{get-property('genericHa.${k}')}"/></then>${alt?'<else>'+alt+'</else>':''}</filter>`;
const attempt=`<filter source="get-property('genericHa.phase')" regex="ready">
        <then>
          ${hook('beforeCall')}
          <property name="genericHa.phase" value="calling"/>
          ${hook('callSequence','<call><endpoint key-expression="get-property(\'genericHa.endpoint\')"/></call>')}
          <property name="genericHa.phase" value="received"/>
          ${hook('afterCall')}
          ${step('received')}
        </then>
      </filter>`;
// Keep Call in a Synapse continuation. Only the ready phase permits another attempt.
// The upper bound must match ConnectorStep.LIMIT.
const execute=[hook('onFault','','$func:resumeFault = "true" and '.replaceAll('"','&quot;')),step('begin'),...Array(8).fill(attempt),hook('onComplete')].join('\n      ');
write('connector.xml',xml+`<connector>
  <component name="genericha" package="org.wso2.carbon.connector">
    <dependency component="operations"/>
    <description>Generic HA routing with provider-specific JSON mappings for WSO2 MI.</description>
  </component>
  <displayName>Generic HA</displayName>
</connector>`);
const components=[];
for(const [op,[title,desc,fields]] of Object.entries(operations)){
 components.push(`<component name="${op}"><file>${op}.xml</file><description>${esc(desc)}</description><displayName>${title}</displayName></component>`);
 const attributes=fields.map(([name,displayName,helpTip,required=false,defaultValue='',inputType='string'])=>({type:'attribute',value:{name,displayName,inputType,defaultValue,required:String(required),helpTip}}));
 const schema={connectorName:'genericha',operationName:op,title,help:`<h1>${title}</h1><p>${desc}</p>`,elements:[{type:'attributeGroup',value:{groupName:'General',elements:attributes}}]};
 write('uischema/'+op+'.json',JSON.stringify(schema,null,2));
 const params=fields.map(([name,,hint,required=false])=>`  <parameter name="${name}" isMandatory="${required}" description="${esc(hint)}"/>`);
 write('operations/'+op+'.xml',xml+`<template xmlns="${ns}" name="${op}">
${params.join('\n')}
  <sequence>
      ${op==='execute'?execute:step(op)}
  </sequence>
</template>`);
}
write('operations/component.xml',xml+'<component name="operations" type="synapse/template">\n  <subComponents>\n    '+components.join('\n    ')+'\n  </subComponents>\n</component>');
const sample=JSON.parse(readFileSync(join(base,'examples','lookup.json'),'utf8'));
const literal=t=>'json:'+JSON.stringify(t);
const use=(op,params)=>`  <genericha.${op}>\n${Object.entries(params).filter(([,v])=>v!==undefined).map(([k,v])=>`    <${k}>${esc(String(v))}</${k}>`).join('\n')}\n  </genericha.${op}>`;
const actions=[];
for(const [i,p] of sample.providers.entries()){
 const providerId=p.id;
 actions.push(use('configureProviders',{providerId,endpointKey:p.endpoint,method:p.method,path:p.path}));
 for(const [op,key] of [['requestMapping','input'],['responseMapping','output'],['errorMapping','error']]){
  const params={providerId,providerTemplate:literal(p[key]),esbTemplate:i===0?literal(sample.esb[key]):undefined};
  if(key==='error'&&i===0)params.faultTemplate=literal(sample.esb.fault);
  if(key==='output'&&p.successWhen)Object.assign(params,{successPointer:p.successWhen.pointer,successEquals:JSON.stringify(p.successWhen.equals)});
  actions.push(use(op,params));
 }
}
actions.push(use('configureRouting',{routeKey:sample.routes.preferA.name,maxAttempts:2,replaySafe:true,http:'502,503',transport:'101503',forwardHeaders:'X-Correlation-ID'}),use('execute',{resumeFault:false}));
const offline=actions.join('\n').replace(/<endpointKey>Demo-Lookup-([AB])<\/endpointKey>/g,'$&\n    <callSequence>Demo-Local-$1</callSequence>');
save(join(base,'examples','offline','Demo-Local-Flow.xml'),xml+'<sequence xmlns="'+ns+'" name="Demo-Local-Flow">\n'+offline+'\n</sequence>');
for(const [label,body] of Object.entries({Forms:actions.join('\n'),SingleStep:use('execute',{definition:literal(sample),routeAlias:'balanced'}),Fault:use('execute',{resumeFault:true})}))
 save(join(base,'examples','GenericHA-'+label+'.xml'),xml+`<sequence xmlns="${ns}" name="GenericHA-${label}">\n${body}\n</sequence>`);
const mi=resolve(process.env.MI_HOME),plugins=join(mi,'wso2','components','plugins');
const compilerCp=readdirSync(plugins).filter(f=>/^(?:synapse-(?:core|commons)|axis2|axiom|handy-uri-templates|com\.fasterxml\.jackson\.core\.jackson-[\w-]+|org\.ops4j\.pax\.logging\.pax-logging-api|json|org\.apache\.ws\.commons\.axiom|org\.apache\.commons\.logging|jaxen|javax\.mail|jakarta\.mail)_.*\.jar$/.test(f)).map(f=>join(plugins,f)).concat(join(mi,'wso2','lib','commons-logging-1.2.jar')).join(delimiter);
function jdk(command,...args){
 const flags=['-Xms8m','-Xmx112m','-XX:+UseSerialGC','-XX:ActiveProcessorCount=2','-XX:-UsePerfData','-Djava.io.tmpdir='+tmp];
 execFileSync(process.env.JAVA_HOME?join(process.env.JAVA_HOME,'bin',command):command,[...flags.map(f=>command==='java'?f:'-J'+f),...args],{cwd:tmp,windowsHide:true,stdio:'inherit'});
}
mkdirSync(join(stage,'icon'),{recursive:true});
const files=readdirSync(join(base,'src')).filter(f=>f.endsWith('.java')&&f!=='Logo.java').map(f=>join(base,'src',f));
jdk('javac','--release','8','-proc:none','-encoding','UTF-8','-cp',compilerCp,'-d',stage,...files);
jdk('javac','--release','8','-proc:none','-d',tmp,join(base,'src','Logo.java'));
jdk('java','-Djava.awt.headless=true','-cp',tmp,'Logo',join(stage,'icon'));
const zip=join(dist,name+'.zip');
jdk('jar','--create','--file',zip,'--no-manifest','--date=2024-01-01T00:00:00Z','-C',stage,'.');
console.log(zip);
