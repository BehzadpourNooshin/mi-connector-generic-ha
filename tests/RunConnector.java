// SPDX-License-Identifier: Apache-2.0
import org.apache.axiom.om.*;
import org.apache.axis2.context.ConfigurationContext;
import org.apache.axis2.engine.AxisConfiguration;
import org.apache.synapse.*;
import org.apache.synapse.commons.json.JsonUtil;
import org.apache.synapse.config.SynapseConfiguration;
import org.apache.synapse.config.xml.SequenceMediatorFactory;
import org.apache.synapse.config.xml.endpoints.EndpointFactory;
import org.apache.synapse.core.axis2.Axis2MessageContext;
import org.apache.synapse.core.axis2.Axis2SynapseEnvironment;
import org.apache.synapse.endpoints.*;
import org.apache.synapse.mediators.AbstractMediator;
import org.apache.synapse.libraries.imports.SynapseImport;
import org.apache.synapse.libraries.model.Library;
import org.apache.synapse.libraries.util.LibDeployerUtils;
import org.apache.synapse.mediators.template.TemplateMediator;
import com.fasterxml.jackson.databind.*;
import java.util.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.io.*;

public class RunConnector {
    static final ObjectMapper json=new ObjectMapper();
    static final SynapseConfiguration syn=new SynapseConfiguration();
    static final ConfigurationContext config=new ConfigurationContext(new AxisConfiguration());
    static final Axis2SynapseEnvironment env = new Axis2SynapseEnvironment(syn) {
        @Override public ConfigurationContext getAxis2ConfigurationContext(){ return config; }
        @Override public SynapseConfiguration getSynapseConfiguration(){ return syn; }
    };
    static int checks=0;
    static void check(boolean b,String label) {
        if (!b) throw new AssertionError(label);
        checks++;
    }
    static class Leaf extends AddressEndpoint {
        boolean ready=true;
        Leaf(Endpoint real) { setName(real.getName()); setDefinition(((AddressEndpoint)real).getDefinition()); }
        @Override public boolean readyToSend(){return ready;}
        @Override public void send(MessageContext mc){
            check("native".equals(mc.getProperty("mode")),"unexpected invocation");
            check(getName().equals(mc.getProperty("genericHa.endpoint")),"native physical key");
            System.out.println("NATIVE "+getName());
            seen=getName();
        }
    }
    static String seen;
    static OMElement element(String xml) {
        return OMXMLBuilderFactory.createOMBuilder(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8))).getDocumentElement();
    }
    static Mediator parse(String data){
        return new SequenceMediatorFactory().createSpecificMediator(element(data),new Properties());
    }
    static org.apache.axis2.context.MessageContext ax(MessageContext m) {
        return ((Axis2MessageContext)m).getAxis2MessageContext();
    }
    static JsonNode body(MessageContext m){
        try{return json.readTree(JsonUtil.jsonPayloadToString(ax(m)));}
        catch(Exception ex){throw new AssertionError(ex);}
    }
    static void put(MessageContext m,String value){
        try{JsonUtil.getNewJsonPayload(ax(m),value,true,true);}
        catch(Exception ex){throw new AssertionError(ex);}
    }
    static Axis2MessageContext request(String mode)throws Exception{
        org.apache.axis2.context.MessageContext a=new org.apache.axis2.context.MessageContext();
        a.setConfigurationContext(config);
        a.setEnvelope(OMAbstractFactory.getSOAP12Factory().getDefaultEnvelope());
        Axis2MessageContext m=new Axis2MessageContext(a,syn,env);
        m.setProperty("mode",mode);
        Map<String,Object> headers=new HashMap<>();
        headers.put("X-Correlation-ID","abc");headers.put("Authorization","example-only");
        a.setProperty("TRANSPORT_HEADERS",headers);
        put(m,"invalid".equals(mode)?"{}":"{\"itemId\":\"sample\",\"options\":[\"a\",false]}");
        return m;
    }
    public static class Stub extends AbstractMediator {
        public boolean mediate(MessageContext m){
            boolean a="A".equals(m.getProperty("genericHa.provider"));
            check(("Demo-Lookup-"+(a?"A":"B")).equals(m.getProperty("genericHa.endpoint")),"endpoint");
            check("sample".equals(body(m).at(a?"/itemRef":"/query/reference").asText()),"mapped request");
            Map<?,?> headers=(Map<?,?>)ax(m).getProperty("TRANSPORT_HEADERS");
            check("abc".equals(headers.get("X-Correlation-ID"))&&!headers.containsKey("Authorization"),"headers");
            String mode=(String)m.getProperty("mode");
            if("transport".equals(mode)&&a) {m.setProperty("ERROR_CODE",101503);return false;}
            int status="error".equals(mode)?422:"retry".equals(mode)&&a?503:200;
            ax(m).setProperty("HTTP_SC",status);
            put(m,"declined".equals(mode)?"{\"success\":false,\"error\":{\"id\":\"E2\",\"message\":\"Item unavailable\"}}":
                status>299?"{\"code\":\"E\",\"description\":\"Sample error\"}":
                "bad".equals(mode)?"{}":a?"{\"record\":{\"score\":1,\"enabled\":true}}":
                "{\"success\":true,\"result\":{\"rating\":2,\"isActive\":false}}");
            return true;
        }
    }
    static String read(Path p)throws Exception{return new String(Files.readAllBytes(p),StandardCharsets.UTF_8);}
    static String stub(String forms){return forms.replace("</endpointKey>","</endpointKey><callSequence>Stub</callSequence>");}
    static MessageContext run(Mediator seq,String mode,int status,String provider)throws Exception{
        MessageContext m=request(mode);
        boolean done=seq.mediate(m);
        if("transport".equals(mode)&&!done)done=fault.mediate(m);
        System.out.println("CHECK "+mode+" "+m.getProperty("genericHa.phase")+" "+body(m));
        check(done && "complete".equals(m.getProperty("genericHa.phase")),"complete: "+mode);
        check(String.valueOf(status).equals(String.valueOf(ax(m).getProperty("HTTP_SC"))),"status: "+mode);
        if(provider!=null)check(provider.equals(body(m).at("/data/provider").asText()),"provider: "+mode);
        if("error".equals(mode))check("Sample error".equals(body(m).at("/status/message").asText()),"original error");
        return m;
    }
    static Mediator fault;
    static void test(String[] args)throws Exception{
        config.getAxisConfiguration().addParameter("synapse.config",syn);
        config.getAxisConfiguration().addParameter("synapse.env",env);
        Library lib=LibDeployerUtils.createSynapseLibrary(new File(args[0]).getCanonicalPath());
        SynapseImport imp=new SynapseImport();
        imp.setLibName("genericha"); imp.setLibPackage("org.wso2.carbon.connector");imp.setStatus(true);
        String q=lib.getQName().toString();
        System.out.println("LIB "+q);
        syn.addSynapseLibrary(q,lib);syn.addSynapseImport(q,imp);
        SynapseConfiguration.addNewDeployedLib(q,lib);
        LibDeployerUtils.loadLibArtifacts(imp,lib);
        org.apache.synapse.config.xml.MediatorFactoryFinder.getInstance().setSynapseLibraryMap(Collections.singletonMap(q,lib));
        org.apache.synapse.config.xml.MediatorFactoryFinder.getInstance().setSynapseImportMap(syn.getSynapseImports());
        System.out.println("KEYS "+lib.getArtifacts().keySet());
        check(lib.getArtifacts().size()==6,"library actions");
        for(Map.Entry<String,Object> e:lib.getArtifacts().entrySet()){
            check(e.getValue() instanceof TemplateMediator,"template");
            syn.addSequenceTemplate(e.getKey(),(TemplateMediator)e.getValue());
            ((TemplateMediator)e.getValue()).init(env);
        }
        Path ex=Paths.get(args[1]);
        for(File f:ex.resolve("endpoints").toFile().listFiles()){
            Endpoint ep=EndpointFactory.getEndpointFromElement(element(read(f.toPath())),false,new Properties());
            if(ep instanceof AddressEndpoint)ep=new Leaf(ep);
            syn.addEndpoint(ep.getName(),ep);
        }
        syn.addSequence("Stub",parse("<sequence xmlns=\"http://ws.apache.org/ns/synapse\" name=\"Stub\"><class name=\"RunConnector$Stub\"/></sequence>"));
        Path offline=ex.resolve("offline");
        for(String suffix:new String[]{"A","B","Flow"}){
            String name="Demo-Local-"+suffix;
            Mediator step=parse(read(offline.resolve(name+".xml")));
            syn.addSequence(name,step);
            ((org.apache.synapse.mediators.base.SequenceMediator)step).init(env);
        }
        MessageContext example=request("offline");
        put(example,read(offline.resolve("request.json")));
        check(syn.getSequence("Demo-Local-Flow").mediate(example),"offline sequence");
        check("2".equals(example.getProperty("genericHa.attempt")),"offline example switched providers");
        check(body(example).equals(json.readTree(read(offline.resolve("expected.json")))),"offline example result");
        String forms=read(ex.resolve("GenericHA-Forms.xml"));
        check(parse(forms)!=null,"example XML");
        fault=parse(read(ex.resolve("GenericHA-Fault.xml")));
        Mediator seq=parse(stub(forms));
        ((org.apache.synapse.mediators.base.SequenceMediator)seq).init(env);
        ((org.apache.synapse.mediators.base.SequenceMediator)fault).init(env);
        run(seq,"ok",200,"A");
        run(parse(stub(forms).replaceAll("(?s)<genericha.execute>.*?</genericha.execute>","<genericha.execute/>")),"ok",200,"A");
        run(seq,"retry",200,"B");
        run(seq,"error",422,"A");
        run(seq,"bad",502,"A");
        run(seq,"invalid",400,null);
        run(seq,"transport",200,"B");
        Mediator once=parse(stub(forms).replace("<maxAttempts>2","<maxAttempts>1").replace("<replaySafe>true","<replaySafe>false"));
        check("1".equals(run(once,"retry",503,"A").getProperty("genericHa.attempt")),"no replay by default");
        Leaf first=(Leaf)syn.getEndpoint("Demo-Lookup-A");
        Leaf second=(Leaf)syn.getEndpoint("Demo-Lookup-B");
        first.ready=false;
        check("1".equals(run(seq,"ok",200,"B").getProperty("genericHa.attempt")),"skip suspended endpoint");
        second.ready=false;
        check("NO_READY_ENDPOINT".equals(run(seq,"ok",503,null).getProperty("genericHa.reason")),"no endpoints ready");
        first.ready=true;
        second.ready=true;
        Mediator single=parse(stub(forms).replace("Demo-Lookup-FO-A","Demo-Lookup-B"));
        run(single,"ok",200,"B");
        check("E2".equals(body(run(single,"declined",200,"B")).at("/status/code").asText()),"business error in HTTP 200");
        String compact=read(ex.resolve("GenericHA-SingleStep.xml"));
        check(parse(compact)!=null,"compact XML");
        Mediator lb=parse(compact.replace("&quot;endpoint&quot;:","&quot;callSequence&quot;:&quot;Stub&quot;,&quot;endpoint&quot;:"));
        int a=0;
        for(int i=0;i<8;i++)if("A".equals(run(lb,"ok",200,null).getProperty("genericHa.provider")))a++;
        check(a==4,"round robin");
        for(String route:new String[]{"Demo-Lookup-FO-A","Demo-Lookup-FO-B","Demo-Lookup-B"}){
            seen=null;
            Mediator nativeCall=parse(forms.replace("Demo-Lookup-FO-A",route));
            ((org.apache.synapse.mediators.base.SequenceMediator)nativeCall).init(env);
            MessageContext mc=request("native");
            check(!nativeCall.mediate(mc),"asynchronous call");
            check(("Demo-Lookup-"+route.substring(route.length()-1)).equals(seen),"native Call dispatched");
            new Stub().mediate(mc);
            mc.setResponse(true);
            ContinuationState state=org.apache.synapse.continuation.ContinuationStackManager.peakContinuationStateStack(mc);
            check(state!=null && state.hasChild(),"has continuation");
            if(route.equals("Demo-Lookup-FO-A")){
                ax(mc).setProperty("HTTP_SC",503);
                ((org.apache.synapse.mediators.base.SequenceMediator)nativeCall).mediate(mc,state);
                check("Demo-Lookup-B".equals(seen),"native HTTP failover");
                new Stub().mediate(mc);
                mc.setResponse(true);
                state=org.apache.synapse.continuation.ContinuationStackManager.peakContinuationStateStack(mc);
            }
            ((org.apache.synapse.mediators.base.SequenceMediator)nativeCall).mediate(mc,state);
            check("complete".equals(mc.getProperty("genericHa.phase")),"native response mapped");
            check(seen.endsWith(body(mc).at("/data/provider").asText("missing")),"native result");
        }
        System.out.println("PASS: "+checks+" connector checks, 6 imported templates, no network");
    }
    public static void main(String[] args){
        try{test(args);System.exit(0);}
        catch(Throwable ex){ex.printStackTrace();System.exit(1);}
    }
}
