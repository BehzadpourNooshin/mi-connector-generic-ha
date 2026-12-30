// SPDX-License-Identifier: Apache-2.0
package community.mi.genericha;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.IntNode;
import com.fasterxml.jackson.databind.node.TextNode;
import org.apache.synapse.MessageContext;
import org.apache.synapse.SynapseException;
import org.apache.synapse.commons.json.JsonUtil;
import org.apache.synapse.core.axis2.Axis2MessageContext;
import org.apache.synapse.endpoints.Endpoint;
import org.apache.synapse.mediators.AbstractMediator;

import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Called by the generated Synapse sequences. Only the MI call mediator sends a request.
 * Contract and routing definitions are immutable after deployment. Each message owns its plan.
 */
public final class GenericHaMediator extends AbstractMediator {
    private final EndpointSelector selector = new EndpointSelector();
    private JsonNode spec;
    private String prefix;
    private Map<String,JsonNode> providers;

    public void setDefinition(String base64) {
        spec = Contract.parse(new String(Base64.getDecoder().decode(base64), StandardCharsets.UTF_8));
        prefix = spec.get("name").asText() + ".";
        Map<String,JsonNode> byKey = new HashMap<>();
        for (JsonNode p : spec.get("providers")) {
            if (byKey.put(p.get("endpoint").asText(), p) != null)
                throw new IllegalArgumentException("Duplicate endpoint");
        }
        providers = Collections.unmodifiableMap(byKey);
    }

    private static final class State {
        final Map<String,JsonNode> fields;
        final List<String> plan;
        final Map<String,Object> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        int index;
        int attempt;
        JsonNode provider;

        State(Map<String,JsonNode> fields, List<String> plan) {
            this.fields = fields;
            this.plan = plan;
        }
    }

    private static org.apache.axis2.context.MessageContext axis(MessageContext mc) {
        return ((Axis2MessageContext)mc).getAxis2MessageContext();
    }

    private static void remove(MessageContext mc, String key) {
        mc.getPropertyKeySet().remove(key);
    }

    private static void body(MessageContext mc, JsonNode data) {
        org.apache.axis2.context.MessageContext ax = axis(mc);
        ax.removeProperty("NO_ENTITY_BODY");
        ax.setProperty("messageType", "application/json");
        ax.setProperty("ContentType", "application/json");
        ax.setProperty("Content-Type", "application/json");
        try {
            JsonUtil.getNewJsonPayload(ax, data.toString(), true, true);
        } catch (Exception ex) {
            throw new SynapseException("HA JSON serialization failed");
        }
    }

    private static JsonNode readBody(MessageContext mc) {
        return Contract.parse(JsonUtil.jsonPayloadToString(axis(mc)));
    }

    private void begin(MessageContext mc) {
        if (mc.getProperty(prefix + "state") != null)
            throw new SynapseException("Reentrant use of same HA service");
        for (String item : Arrays.asList("provider","endpoint","address","status","attempt","reason","phase"))
            remove(mc, prefix + item);
        Object route = mc.getProperty(prefix + "route");
        String alias = route == null ? spec.get("defaultRoute").asText() : route.toString();
        JsonNode root = spec.get("routes").get(alias);
        if (root == null) {
            fault(mc, null, 503, "UNKNOWN_ROUTE");
            return;
        }
        Map<String,JsonNode> fields;
        try {
            fields = Contract.read(spec.get("esb").get("input"), readBody(mc));
        } catch (RuntimeException badInput) {
            fault(mc, null, 400, "INVALID_INPUT");
            return;
        }
        State s;
        try {
            s = new State(fields, selector.plan(mc, root.asText(), providers));
        } catch (RuntimeException configError) {
            fault(mc, null, 503, "ROUTE_CONFIGURATION");
            return;
        }
        Object incoming = axis(mc).getProperty("TRANSPORT_HEADERS");
        if (incoming instanceof Map) {
            Map<?,?> headers = (Map<?,?>)incoming;
            for (JsonNode name : spec.path("forwardHeaders"))
                for (Map.Entry<?,?> h : headers.entrySet())
                    if (name.asText().equalsIgnoreCase(String.valueOf(h.getKey())))
                        s.headers.put(name.asText(), h.getValue());
        }
        mc.setProperty(prefix + "state", s);
        if (!prepare(mc, s)) fault(mc, s, 503, "NO_READY_ENDPOINT");
    }

    private boolean prepare(MessageContext mc, State s) {
        while (s.index < s.plan.size()) {
            String key = s.plan.get(s.index++);
            Endpoint selected = EndpointSelector.ready(mc, key);
            if (selected == null) continue;
            JsonNode p = providers.get(key);
            JsonNode mapped = Contract.write(p.get("input"), s.fields);
            s.provider = p;
            s.attempt++;
            org.apache.axis2.context.MessageContext ax = axis(mc);
            if (s.attempt > 1) {
                for (String prop : Arrays.asList("ERROR_CODE","ERROR_MESSAGE","ERROR_DETAIL","ERROR_EXCEPTION",
                        "last_endpoint","endpoint_log")) remove(mc, prop);
                mc.setResponse(false);
                mc.setFaultResponse(false);
            }
            ax.setProperty("TRANSPORT_HEADERS", new TreeMap<>(s.headers));
            for (String prop : Arrays.asList("HTTP_SC","HTTP_SC_DESC","REST_URL_POSTFIX","TRANSFER_ENCODING",
                    "EXCESS_TRANSPORT_HEADERS","TRANSPORT_HEADERS_JSON","DISABLE_CHUNKING"))
                ax.removeProperty(prop);
            ax.setProperty("HTTP_METHOD", p.path("method").asText("POST"));
            if (p.has("path")) ax.setProperty("REST_URL_POSTFIX", p.get("path").asText());
            mc.setProperty(prefix + "provider", p.get("id").asText());
            mc.setProperty(prefix + "endpoint", key);
            String address = EndpointSelector.address(selected);
            mc.setProperty(prefix + "address", address == null ? "" : address);
            mc.setProperty(prefix + "attempt", String.valueOf(s.attempt));
            remove(mc, prefix + "status");
            body(mc, mapped);
            mc.setProperty(prefix + "phase", "ready");
            return true;
        }
        return false;
    }

    private boolean canReplay(State s, String field, String code) {
        JsonNode policy = spec.path("retry");
        if (!policy.path("replaySafe").asBoolean(false)
                || s.attempt >= policy.path("maxAttempts").asInt(1)) return false;
        for (JsonNode item : policy.path(field)) if (code.equals(item.asText())) return true;
        return false;
    }

    private Map<String,JsonNode> meta(State s, int status, String reason) {
        Map<String,JsonNode> values = new HashMap<>();
        values.put("$haProvider:string", TextNode.valueOf(s == null || s.provider == null
                ? "" : s.provider.get("id").asText()));
        values.put("$haStatus:integer", IntNode.valueOf(status));
        values.put("$haReason:string", TextNode.valueOf(reason));
        values.put("$haAttempt:integer", IntNode.valueOf(s == null ? 0 : s.attempt));
        return values;
    }

    private void received(MessageContext mc, State s) {
        String raw = String.valueOf(axis(mc).getProperty("HTTP_SC"));
        if (!raw.matches("[2-5][0-9][0-9]")) {
            fault(mc, s, 502, "INVALID_HTTP_STATUS");
            return;
        }
        int status = Integer.parseInt(raw);
        if (canReplay(s, "http", raw) && prepare(mc, s)) return;
        JsonNode document;
        try {
            JsonNode upstream = readBody(mc);
            boolean success = status < 300;
            if (success && s.provider.has("successWhen")) {
                JsonNode rule = s.provider.get("successWhen");
                JsonNode actual = upstream.at(rule.get("pointer").asText());
                if (actual.isMissingNode()) throw new IllegalArgumentException("Absent discriminator");
                success = actual.equals(rule.get("equals"));
            }
            String slot = success ? "output" : "error";
            Map<String,JsonNode> fields = Contract.read(s.provider.get(slot), upstream);
            fields.putAll(meta(s, status, ""));
            document = Contract.write(spec.get("esb").get(slot), fields);
        } catch (RuntimeException invalid) {
            fault(mc, s, 502, "INVALID_UPSTREAM_BODY");
            return;
        }
        complete(mc, status, document, "");
    }

    private void fault(MessageContext mc, State s, int status, String reason) {
        JsonNode out = Contract.write(spec.get("esb").get("fault"), meta(s, status, reason));
        complete(mc, status, out, reason);
    }

    private void complete(MessageContext mc, int status, JsonNode data, String reason) {
        org.apache.axis2.context.MessageContext ax = axis(mc);
        ax.setProperty("TRANSPORT_HEADERS", new TreeMap<String,Object>(String.CASE_INSENSITIVE_ORDER));
        ax.removeProperty("REST_URL_POSTFIX");
        ax.removeProperty("HTTP_SC_DESC");
        ax.setProperty("HTTP_SC", status);
        body(mc, data);
        mc.setProperty(prefix + "status", String.valueOf(status));
        mc.setProperty(prefix + "reason", reason);
        mc.setProperty(prefix + "phase", "complete");
        remove(mc, prefix + "state");
    }

    @Override public boolean isContentAware() { return true; }

    @Override public boolean mediate(MessageContext mc) {
        String action = String.valueOf(mc.getProperty(prefix + "action"));
        State s = (State)mc.getProperty(prefix + "state");
        if ("start".equals(action)) {
            begin(mc);
        } else if (s == null || s.provider == null) {
            throw new SynapseException("HA action has no active request");
        } else if ("response".equals(action)) {
            received(mc, s);
        } else if ("fault".equals(action)) {
            String code = String.valueOf(mc.getProperty("ERROR_CODE"));
            boolean transport = "calling".equals(mc.getProperty(prefix + "phase"));
            if (!transport || !canReplay(s, "transport", code) || !prepare(mc, s)) {
                fault(mc, s, 502, transport ? "TRANSPORT_FAILURE" : "ADAPTER_FAILURE");
            }
        } else {
            throw new SynapseException("Invalid HA action");
        }
        return true;
    }
}
