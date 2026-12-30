// SPDX-License-Identifier: Apache-2.0
package community.mi.genericha;

import org.apache.synapse.MessageContext;
import org.apache.synapse.core.axis2.Axis2MessageContext;
import org.apache.synapse.endpoints.*;
import org.apache.synapse.endpoints.algorithms.AlgorithmContext;
import org.apache.synapse.endpoints.algorithms.RoundRobin;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** One instance per routing definition. No network I/O and no shared request state. */
final class EndpointSelector {
    private static final class Cursor {
        final Endpoint group;
        final AlgorithmContext context;
        Cursor(Endpoint group, MessageContext mc, String id) {
            this.group = group;
            context = new AlgorithmContext(false,
                    ((Axis2MessageContext)mc).getAxis2MessageContext().getConfigurationContext(), id);
        }
    }

    private final Map<String,Cursor> cursors = new ConcurrentHashMap<>();

    private static void require(boolean valid) {
        if (!valid) throw new IllegalArgumentException("Invalid endpoint definition");
    }

    private static boolean leaf(Endpoint ep) {
        return ep instanceof AddressEndpoint || ep instanceof HTTPEndpoint;
    }

    private static String key(Endpoint e) {
        return e instanceof IndirectEndpoint ? ((IndirectEndpoint)e).getKey() : e.getName();
    }

    static String address(Endpoint ep) {
        if (ep instanceof HTTPEndpoint) {
            HTTPEndpoint http = (HTTPEndpoint) ep;
            if (http.getUriTemplate() != null) return http.getUriTemplate().getTemplate();
        }
        AbstractEndpoint endpoint = (AbstractEndpoint)ep;
        return endpoint.getDefinition() == null ? null : endpoint.getDefinition().getAddress();
    }

    // The plan always contains physical keys, never a group that could select another member.
    List<String> plan(MessageContext mc, String root, Map<String,?> permitted) {
        Endpoint group = mc.getEndpoint(root);
        require(group != null && root.equals(group.getName()));
        if (leaf(group)) {
            require(permitted.containsKey(root));
            return Collections.singletonList(root);
        }

        boolean lb = group instanceof LoadbalanceEndpoint;
        require(lb || (group instanceof FailoverEndpoint && ((FailoverEndpoint)group).isDynamic()));
        if (group.getContext() != null && group.getContext().isState(EndpointContext.ST_OFF))
            return Collections.emptyList();
        List<Endpoint> children = group.getChildren();
        require(children != null && !children.isEmpty());
        List<String> result = new ArrayList<>();
        for (Endpoint member : children) {
            String name = key(member);
            require(member instanceof IndirectEndpoint && name != null &&
                    permitted.containsKey(name) && !result.contains(name));
            Endpoint physical = ((IndirectEndpoint)member).getRealEndpoint(mc);
            require(leaf(physical) && name.equals(physical.getName()) && physical == mc.getEndpoint(name));
            result.add(name);
        }
        if (lb) {
            LoadbalanceEndpoint pool = (LoadbalanceEndpoint)group;
            require(pool.getAlgorithm() instanceof RoundRobin);
            Cursor cursor = cursors.compute(root, (k, old) ->
                    old != null && old.group == pool ? old : new Cursor(pool, mc, root));
            Endpoint pick = pool.getAlgorithm().getNextEndpoint(mc, cursor.context);
            if (pick == null) return Collections.emptyList();
            int first = result.indexOf(key(pick));
            require(first >= 0);
            Collections.rotate(result, -first);
            if (!pool.isFailover()) return Collections.singletonList(result.get(0));
        }
        return result;
    }

    static Endpoint ready(MessageContext mc, String key) {
        Endpoint e = mc.getEndpoint(key);
        require(leaf(e) && key.equals(e.getName()));
        return e.readyToSend() ? e : null;
    }
}
