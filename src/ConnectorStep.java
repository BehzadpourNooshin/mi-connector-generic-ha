// SPDX-License-Identifier: Apache-2.0
package community.mi.genericha;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.apache.synapse.MessageContext;
import org.apache.synapse.SynapseConstants;
import org.apache.synapse.SynapseException;
import org.apache.synapse.mediators.AbstractMediator;
import org.apache.synapse.mediators.template.TemplateContext;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** WSO2 template adapter for the Generic HA engine. Only routing definitions are cached. */
public final class ConnectorStep extends AbstractMediator {
    private static final String P = "genericHa.";
    private static final String DRAFT = P+"draft", ACTIVE = P+"active";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int LIMIT = 8;
    private static final Map<String, Engine> ENGINES = new LinkedHashMap<String, Engine>(16,.75f,true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String,Engine> e) {return size()>64;}
    };
    private String step;
    public void setStep(String s) {step=s;}
    @Override public boolean isContentAware() {return true;}

    private static final class Engine {
        final GenericHaMediator runtime = new GenericHaMediator();
        final JsonNode config;
        final Map<String,JsonNode> providers = new HashMap<>();
        Engine(ObjectNode c, String serialized) {
            config=c;
            if (!c.path("providers").isArray() || c.path("providers").size()==0) fail("Missing providers");
            if (!c.path("routes").isObject() || !c.get("routes").has(c.path("defaultRoute").asText()))
                fail("Missing default route");
            c.get("routes").fields().forEachRemaining(e -> {
                id(e.getKey()); id(e.getValue().asText());
            });
            Set<String> names=new HashSet<>();
            for(JsonNode p:c.get("providers")) {
                if (!p.isObject() || !names.add(id(p.path("id").asText())) ||
                        providers.put(id(p.path("endpoint").asText()),p)!=null) fail("Duplicate provider or endpoint");
                if (!p.path("method").asText("POST").matches("POST|PUT|PATCH|DELETE"))
                    fail("Unsupported request method");
                if(p.has("path") && !p.get("path").asText().matches("/(?!/)[^?#\\s\\\\]*"))
                    fail("Expected a relative path starting with one slash");
                for(String hook:HOOKS) if(p.has(hook)) id(p.get(hook).asText());
                if (p.has("successWhen")) {
                    JsonNode rule=p.get("successWhen");
                    if (!rule.path("pointer").asText().startsWith("/") || !rule.hasNonNull("equals")
                            || !rule.get("equals").isValueNode()) fail("Invalid success rule");
                }
                checkPair(c.path("esb").get("input"),p.get("input"),false);
                checkPair(p.get("output"),c.path("esb").get("output"),true);
                checkPair(p.get("error"),c.path("esb").get("error"),true);
            }
            checkPair(JSON.createObjectNode(),c.path("esb").get("fault"),true);
            if(c.has("onComplete")) id(c.get("onComplete").asText());
            if(c.has("forwardHeaders")&&!c.get("forwardHeaders").isArray())fail("Expected header list");
            for(JsonNode v:c.path("forwardHeaders")) {
                if (!v.asText().matches("[A-Za-z0-9-]+") || v.asText().matches(
                    "(?i)host|content-.*|authorization|cookie|set-cookie|transfer-encoding|connection|proxy-.*|upgrade|te|trailer"))
                    fail("Unsupported header in forwardHeaders");
            }
            JsonNode policy=c.path("retry");
            int max=policy.path("maxAttempts").asInt(1);
            if(max<1||max>LIMIT||max>providers.size() || (policy.has("maxAttempts")&&!policy.get("maxAttempts").isInt()))
                fail("Max attempts must be 1..8 and at most the provider count");
            if(max>1 && (!policy.path("replaySafe").isBoolean() || !policy.path("replaySafe").asBoolean()
                    || (policy.path("http").size()==0&&policy.path("transport").size()==0)))
                fail("Replays require replaySafe and explicit codes");
            for(JsonNode n:policy.path("http")) if(!n.isInt()||n.asInt()<400||n.asInt()>599) fail("Invalid HTTP retry code");
            for(JsonNode n:policy.path("transport")) if(!n.asText().matches("[0-9]{1,9}")) fail("Invalid transport code");
            runtime.setDefinition(Base64.getEncoder().encodeToString(serialized.getBytes(StandardCharsets.UTF_8)));
        }
        void run(MessageContext m,String action) {
            m.setProperty(P+"action",action);
            runtime.mediate(m);
            if ("ready".equals(m.getProperty(P+"phase"))) {
                JsonNode p=providers.get(String.valueOf(m.getProperty(P+"endpoint")));
                if (p==null) fail("Unconfigured destination");
                for (String hook:HOOKS) m.setProperty(P+hook,p.path(hook).asText(""));
            } else {
                for (String hook:HOOKS) remove(m,P+hook);
                remove(m,ACTIVE);
                remove(m,P+"route");
                remove(m,P+"action");
            }
        }
    }

    private static final String[] HOOKS={"beforeCall","afterCall","callSequence","onFault"};
    private static void fail(String msg) {throw new SynapseException("Generic HA: "+msg);}
    private static void remove(MessageContext m,String key){ m.getPropertyKeySet().remove(key); }
    private static String id(String name){
        if(!name.matches("[A-Za-z][A-Za-z0-9._-]{0,99}")) fail("Invalid provider, route or sequence key");
        return name;
    }
    private static void tokens(JsonNode t, Set<String> out, boolean source){
        if(t.isContainerNode()) {for(JsonNode v:t)tokens(v,out,source);return;}
        if(!t.isTextual())return;
        String s=t.asText();
        if(!s.startsWith("$") || s.startsWith("$$"))return;
        if(!s.matches("\\$[A-Za-z_][A-Za-z0-9_]*:(string|integer|number|boolean|object|array|json)\\??"))
            fail("Invalid mapping variable");
        if(source) { if(!out.add(s)) fail("Duplicate or reserved mapping variable"); }
        else if(!out.contains(s))fail("Unbound variable in destination mapping");
    }
    private static void checkPair(JsonNode source,JsonNode target,boolean metadata){
        if(source==null || target==null || !source.isContainerNode() || !target.isContainerNode())
            fail("Missing request, response or error mapping");
        Set<String> vars=new HashSet<>();
        if(metadata)Collections.addAll(vars,"$haProvider:string","$haStatus:integer","$haAttempt:integer","$haReason:string");
        tokens(source,vars,true);tokens(target,vars,false);
    }
    private static String arg(MessageContext m,String key) {
        Stack<?> stack=(Stack<?>)m.getProperty(SynapseConstants.SYNAPSE__FUNCTION__STACK);
        if(stack==null||stack.isEmpty()) fail("Template context missing");
        Object v=((TemplateContext)stack.peek()).getParameterValue(key);
        return v==null?"":v.toString().trim();
    }
    private static String opt(MessageContext m,String key,String fallback){
        String s=arg(m,key); return s.isEmpty()?fallback:s;
    }
    private static JsonNode parse(String v) {
        try{return Contract.parse(v.startsWith("json:")?v.substring(5):v);}
        catch(IllegalArgumentException ex){fail("Invalid JSON in connector settings");return null;}
    }
    private static ObjectNode draft(MessageContext m){
        ObjectNode c=(ObjectNode)m.getProperty(DRAFT);
        if(c==null) {
            c=JSON.createObjectNode();
            c.putArray("providers"); c.putObject("routes");
            c.putObject("esb").set("fault", parse("{\"code\":\"$haStatus:integer\",\"message\":\"$haReason:string\"}"));
            m.setProperty(DRAFT,c);
        }
        return c;
    }
    private static ObjectNode provider(ObjectNode c,String name) {
        for(JsonNode p:c.path("providers"))if(p.path("id").asText().equals(name))return (ObjectNode)p;
        fail("Configure the provider before its mapping");return null;
    }

    private void configure(MessageContext m){
        if(m.getProperty(ACTIVE)!=null) fail("Cannot reconfigure an active invocation");
        ObjectNode c=draft(m);
        if ("configureProviders".equals(step)) {
            String name=id(arg(m,"providerId"));
            ObjectNode p=c.withArray("providers").addObject();
            p.put("id",name).put("endpoint",id(arg(m,"endpointKey"))).put("method",opt(m,"method","POST"));
            for(String k:new String[]{"path","beforeCall","afterCall","callSequence","onFault"})
                if(!arg(m,k).isEmpty())p.put(k,arg(m,k));
        } else if ("configureRouting".equals(step)) {
            c.putObject("routes").put("current",id(arg(m,"routeKey")));
            c.put("defaultRoute","current");
            String count=opt(m,"maxAttempts","1");
            if(!count.matches("[1-8]"))fail("Expected attempt count 1..8");
            ObjectNode retry=c.putObject("retry");
            retry.put("maxAttempts",Integer.parseInt(count)).put("replaySafe","true".equalsIgnoreCase(arg(m,"replaySafe")));
            for(String k:new String[]{"http","transport","forwardHeaders"}){
                String list=arg(m,k);
                if(list.isEmpty())continue;
                for(String v:list.split("\\s*,\\s*")){
                    if(k.equals("http")) {
                        if(!v.matches("[45][0-9]{2}"))fail("Invalid HTTP retry code");
                        retry.withArray(k).add(Integer.parseInt(v));
                    } else (k.equals("transport")?retry:c).withArray(k).add(v);
                }
            }
            if(!arg(m,"onComplete").isEmpty()) c.put("onComplete",id(arg(m,"onComplete")));
        } else {
            String slot="requestMapping".equals(step)?"input":"responseMapping".equals(step)?"output":"error";
            ObjectNode p=provider(c,id(arg(m,"providerId")));
            ObjectNode esb=(ObjectNode)c.get("esb");
            if(p.has(slot))fail("Repeated mapping for provider");
            p.set(slot,parse(arg(m,"providerTemplate")));
            String common=arg(m,"esbTemplate");
            if(!common.isEmpty()){
                JsonNode t=parse(common);
                if(esb.has(slot)&&!t.equals(esb.get(slot)))fail("Conflicting ESB mappings");
                esb.set(slot,t);
            }
            if(slot.equals("error")&&!arg(m,"faultTemplate").isEmpty())esb.set("fault",parse(arg(m,"faultTemplate")));
            if(slot.equals("output")&&!arg(m,"successPointer").isEmpty())
                p.putObject("successWhen").put("pointer",arg(m,"successPointer")).set("equals",parse(arg(m,"successEquals")));
        }
    }

    private static Engine engine(ObjectNode c) {
        c.put("name","genericHa");
        String serialized=c.toString();
        if(serialized.length()>131072) fail("Definition exceeds 128 Ki characters");
        synchronized(ENGINES) {
            Engine hit=ENGINES.get(serialized);
            if(hit!=null)return hit;
        }
        Engine built=new Engine(c,serialized);
        synchronized(ENGINES){return ENGINES.computeIfAbsent(serialized, k->built);}
    }

    private static void start(MessageContext m) {
        String definition=arg(m,"definition");
        ObjectNode cfg=(ObjectNode)m.getProperty(DRAFT);
        remove(m,DRAFT);
        if(!definition.isEmpty()){
            if(cfg!=null)fail("Use either the forms or a definition");
            JsonNode value=parse(definition);
            if(!value.isObject()||!value.path("routes").isObject())fail("Invalid service definition");
            cfg=(ObjectNode)value;
            ObjectNode routes=(ObjectNode)cfg.get("routes");
            routes.fields().forEachRemaining(e -> {
                if(e.getValue().isObject()) e.setValue(e.getValue().path("name"));
            });
        }
        if(cfg==null)fail("Add configuration steps or supply a definition");
        Engine engine=engine(cfg);
        m.setProperty(ACTIVE,engine);
        String route=opt(m,"routeAlias",engine.config.path("defaultRoute").asText());
        m.setProperty(P+"route",route);
        m.setProperty(P+"onComplete",engine.config.path("onComplete").asText(""));
        engine.run(m,"start");
    }

    @Override public boolean mediate(MessageContext m) {
        Engine active=(Engine)m.getProperty(ACTIVE);
        if("begin".equals(step)){
            if("true".equalsIgnoreCase(arg(m,"resumeFault"))){
                if(active==null)fail("No failed invocation to resume");
                active.run(m,"fault");
            } else {
                if(active!=null)fail("Another invocation is active");
                start(m);
            }
        } else if("received".equals(step)) {
            if(active==null) fail("Missing response context");
            active.run(m,"response");
        } else configure(m);
        return true;
    }
}
