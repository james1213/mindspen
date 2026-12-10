package app.mindspen.server.sync;

import java.util.Iterator;
import java.util.Map;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.NullNode;
import tools.jackson.databind.node.ObjectNode;

/** Pomocnicze operacje na drzewie JSON. */
public final class Json {

    public static final JsonNodeFactory F = JsonNodeFactory.instance;

    private Json() {
    }

    /** Wartość pola albo JSON null, gdy pola brak. */
    public static JsonNode field(ObjectNode node, String name) {
        JsonNode v = node.get(name);
        return v == null ? NullNode.getInstance() : v;
    }

    /**
     * Porównanie wartości JSON: obiekty bez względu na kolejność kluczy, liczby po wartości
     * (1 == 1.0 == 1L), brak pola == null.
     */
    public static boolean same(JsonNode a, JsonNode b) {
        if (a == null || a.isMissingNode()) a = NullNode.getInstance();
        if (b == null || b.isMissingNode()) b = NullNode.getInstance();
        if (a.isNumber() && b.isNumber()) {
            return a.decimalValue().compareTo(b.decimalValue()) == 0;
        }
        if (a.isArray() && b.isArray()) {
            if (a.size() != b.size()) return false;
            for (int i = 0; i < a.size(); i++) {
                if (!same(a.get(i), b.get(i))) return false;
            }
            return true;
        }
        if (a.isObject() && b.isObject()) {
            for (Map.Entry<String, JsonNode> e : a.properties()) {
                if (!same(e.getValue(), b.get(e.getKey()))) return false;
            }
            for (Map.Entry<String, JsonNode> e : b.properties()) {
                if (!a.has(e.getKey()) && !same(NullNode.getInstance(), e.getValue())) return false;
            }
            return true;
        }
        return a.equals(b);
    }

    public static boolean isTrue(ObjectNode node, String name) {
        JsonNode v = node.get(name);
        return v != null && v.isBoolean() && v.booleanValue();
    }

    public static Iterable<String> names(ObjectNode node) {
        return () -> {
            Iterator<Map.Entry<String, JsonNode>> it = node.properties().iterator();
            return new Iterator<>() {
                public boolean hasNext() {
                    return it.hasNext();
                }

                public String next() {
                    return it.next().getKey();
                }
            };
        };
    }
}
