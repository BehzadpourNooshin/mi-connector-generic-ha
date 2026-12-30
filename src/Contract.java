// SPDX-License-Identifier: Apache-2.0
package community.mi.genericha;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

/** Capture explicitly named fields, then construct a fresh JSON tree. No expression evaluation. */
final class Contract {
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);

    static JsonNode parse(String text) {
        try {
            JsonNode n = JSON.readTree(text);
            if (n != null && !n.isMissingNode()) return n;
        } catch (IOException | IllegalArgumentException ignored) {
            // Parser errors may contain input values. Never expose them to client or log.
        }
        throw new IllegalArgumentException("Invalid JSON");
    }

    static Map<String,JsonNode> read(JsonNode template, JsonNode input) {
        Map<String,JsonNode> values = new HashMap<>();
        capture(template, input, values);
        return values;
    }

    private static String token(JsonNode t) {
        if (!t.isTextual()) return null;
        String s = t.asText();
        return s.startsWith("$") && !s.startsWith("$$") ? s : null;
    }

    private static JsonNode literal(JsonNode t) {
        return t.isTextual() && t.asText().startsWith("$$") ? TextNode.valueOf(t.asText().substring(1)) : t;
    }

    private static void validate(String token, JsonNode value) {
        String type = token.substring(token.indexOf(':') + 1);
        boolean nullable = type.endsWith("?");
        if (nullable && (value == null || value.isNull())) return;
        if (nullable) type = type.substring(0, type.length() - 1);
        if (value != null && !value.isNull()) {
            switch (type) {
                case "string": if (value.isTextual()) return; break;
                case "number": if (value.isNumber()) return; break;
                case "integer": if (value.isIntegralNumber()) return; break;
                case "boolean": if (value.isBoolean()) return; break;
                case "array": if (value.isArray()) return; break;
                case "object": if (value.isObject()) return; break;
                case "json": return;
                default: break;
            }
        }
        throw new IllegalArgumentException("Field does not match contract");
    }

    private static void capture(JsonNode t, JsonNode v, Map<String,JsonNode> vars) {
        String symbol = token(t);
        if (symbol != null) {
            validate(symbol, v);
            JsonNode old = vars.put(symbol, v == null ? JSON.nullNode() : v);
            if (old != null) throw new IllegalArgumentException("Duplicate binding");
        } else if (t.isObject() && v != null && v.isObject()) {
            t.fields().forEachRemaining(e -> capture(e.getValue(), v.get(e.getKey()), vars));
        } else if (t.isArray() && v != null && v.isArray() && t.size() == v.size()) {
            for (int i = 0; i < t.size(); i++) capture(t.get(i), v.get(i), vars);
        } else if (!literal(t).equals(v)) {
            throw new IllegalArgumentException("Unexpected contract structure");
        }
    }

    static JsonNode write(JsonNode t, Map<String,JsonNode> vars) {
        String symbol = token(t);
        if (symbol != null) {
            JsonNode value = vars.get(symbol);
            validate(symbol, value);
            if (value == null) throw new IllegalArgumentException("Missing binding");
            return value;
        }
        if (t.isObject()) {
            ObjectNode out = JSON.createObjectNode();
            t.fields().forEachRemaining(e -> out.set(e.getKey(), write(e.getValue(), vars)));
            return out;
        }
        if (t.isArray()) {
            ArrayNode out = JSON.createArrayNode();
            t.forEach(item -> out.add(write(item, vars)));
            return out;
        }
        return literal(t);
    }

    private Contract() {}
}
