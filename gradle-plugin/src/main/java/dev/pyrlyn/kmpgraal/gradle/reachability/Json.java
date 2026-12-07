package dev.pyrlyn.kmpgraal.gradle.reachability;

import java.util.List;
import java.util.Map;

import groovy.json.JsonSlurper;

/**
 * JSON reading through the Groovy parser that ships with Gradle (no extra plugin dependency), and
 * a writer of our own because report bytes must not change with the Groovy version of the running
 * Gradle: reports are compared, hashed and cached.
 */
final class Json {
    private Json() {}

    /** Maps, lists, strings, numbers, booleans and null, as produced by {@link JsonSlurper}. */
    static Object parse(String text) {
        return new JsonSlurper().parseText(text);
    }

    /** Two-space indentation, map entries in the given iteration order, trailing newline. */
    static String write(Object value) {
        var out = new StringBuilder();
        write(out, value, 0);
        return out.append('\n').toString();
    }

    private static void write(StringBuilder out, Object value, int depth) {
        if (value instanceof Map<?, ?> map) {
            if (map.isEmpty()) { out.append("{}"); return; }
            boolean inline = isFlat(map.values());
            out.append('{');
            boolean first = true;
            for (var entry : map.entrySet()) {
                separate(out, first, inline, depth + 1);
                first = false;
                out.append(quote(String.valueOf(entry.getKey()))).append(": ");
                write(out, entry.getValue(), depth + 1);
            }
            close(out, inline, depth, '}');
        } else if (value instanceof Iterable<?> items) {
            if (!items.iterator().hasNext()) { out.append("[]"); return; }
            boolean inline = isScalars(items);
            out.append('[');
            boolean first = true;
            for (Object item : items) {
                separate(out, first, inline, depth + 1);
                first = false;
                write(out, item, depth + 1);
            }
            close(out, inline, depth, ']');
        } else if (value instanceof CharSequence text) {
            out.append(quote(text.toString()));
        } else if (value instanceof java.math.BigDecimal decimal) {
            // The Groovy parser yields BigDecimal for fractions; toString may switch to an exponent.
            out.append(decimal.toPlainString());
        } else if (value == null || value instanceof Boolean || value instanceof Number) {
            out.append(value);
        } else {
            throw new IllegalArgumentException("Not a JSON value: " + value.getClass().getName());
        }
    }

    private static void separate(StringBuilder out, boolean first, boolean inline, int depth) {
        if (inline) {
            if (!first) out.append(", ");
        } else {
            out.append(first ? "\n" : ",\n").append("  ".repeat(depth));
        }
    }

    private static void close(StringBuilder out, boolean inline, int depth, char bracket) {
        if (!inline) out.append('\n').append("  ".repeat(depth));
        out.append(bracket);
    }

    /** One record per line keeps large rule lists diffable without one line per scalar. */
    private static boolean isFlat(Iterable<?> values) {
        for (Object value : values) {
            if (value instanceof Map) return false;
            if (value instanceof Iterable<?> items && !isScalars(items)) return false;
        }
        return true;
    }

    private static boolean isScalars(Iterable<?> items) {
        for (Object item : items) {
            if (item instanceof Map || item instanceof Iterable) return false;
        }
        return true;
    }

    static String quote(String value) {
        var out = new StringBuilder(value.length() + 2).append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) out.append(String.format("\\u%04x", (int) c));
                    else out.append(c);
                }
            }
        }
        return out.append('"').toString();
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> object(Object value) {
        return value instanceof Map ? (Map<String, Object>) value : null;
    }

    @SuppressWarnings("unchecked")
    static List<Object> array(Object value) {
        return value instanceof List ? (List<Object>) value : null;
    }
}
