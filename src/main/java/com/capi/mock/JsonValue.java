package com.capi.mock;

import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

public final class JsonValue {
    private final Map<String, Object> values;

    private JsonValue(Map<String, Object> values) {
        this.values = values;
    }

    public static JsonValue parse(String json) {
        return new JsonValue(castObject(MinimalJson.parse(json)));
    }

    public String text(String key) {
        Object value = values.get(key);
        return value == null ? null : value.toString();
    }

    public Map<String, Object> object(String key) {
        Object value = values.get(key);
        return value instanceof Map ? castObject(value) : new LinkedHashMap<>();
    }

    public static String stringify(Object value) {
        return MinimalJson.stringify(value);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> castObject(Object value) {
        return (Map<String, Object>) value;
    }

    private static final class MinimalJson {
        private static final Pattern NUMBER = Pattern.compile("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?");

        static Object parse(String input) {
            Parser parser = new Parser(input);
            Object value = parser.parseValue();
            parser.skipWhitespace();
            if (!parser.done()) throw new IllegalArgumentException("Invalid JSON");
            return value;
        }

        static String stringify(Object value) {
            if (value == null) return "null";
            if (value instanceof String) return quote((String) value);
            if (value instanceof Number || value instanceof Boolean) return value.toString();
            if (value instanceof Map<?, ?> map) {
                StringBuilder out = new StringBuilder("{");
                boolean first = true;
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    if (!first) out.append(',');
                    first = false;
                    out.append(quote(String.valueOf(entry.getKey()))).append(':').append(stringify(entry.getValue()));
                }
                return out.append('}').toString();
            }
            if (value instanceof Collection<?> collection) {
                StringBuilder out = new StringBuilder("[");
                boolean first = true;
                for (Object item : collection) {
                    if (!first) out.append(',');
                    first = false;
                    out.append(stringify(item));
                }
                return out.append(']').toString();
            }
            if (value != null && value.getClass().isArray()) {
                List<Object> items = new ArrayList<>();
                for (int i = 0; i < Array.getLength(value); i++) items.add(Array.get(value, i));
                return stringify(items);
            }
            return quote(value.toString());
        }

        private static String quote(String value) {
            StringBuilder out = new StringBuilder("\"");
            for (char c : value.toCharArray()) {
                switch (c) {
                    case '"' -> out.append("\\\"");
                    case '\\' -> out.append("\\\\");
                    case '\b' -> out.append("\\b");
                    case '\f' -> out.append("\\f");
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

        private static final class Parser {
            private final String input;
            private int index;
            Parser(String input) { this.input = input == null ? "" : input; }
            boolean done() { return index >= input.length(); }
            void skipWhitespace() {
                while (index < input.length() && Character.isWhitespace(input.charAt(index))) index++;
            }
            Object parseValue() {
                skipWhitespace();
                if (done()) throw new IllegalArgumentException("Invalid JSON");
                char c = input.charAt(index);
                return switch (c) {
                    case '{' -> parseObject();
                    case '[' -> parseArray();
                    case '"' -> parseString();
                    case 't' -> { consume("true"); yield true; }
                    case 'f' -> { consume("false"); yield false; }
                    case 'n' -> { consume("null"); yield null; }
                    default -> parseNumber();
                };
            }
            private Map<String, Object> parseObject() {
                Map<String, Object> result = new LinkedHashMap<>();
                index++; skipWhitespace();
                if (consumeIf('}')) return result;
                while (true) {
                    skipWhitespace();
                    if (input.charAt(index) != '"') throw new IllegalArgumentException("Invalid JSON");
                    String key = parseString();
                    skipWhitespace();
                    if (!consumeIf(':')) throw new IllegalArgumentException("Invalid JSON");
                    result.put(key, parseValue());
                    skipWhitespace();
                    if (consumeIf('}')) return result;
                    if (!consumeIf(',')) throw new IllegalArgumentException("Invalid JSON");
                }
            }
            private List<Object> parseArray() {
                List<Object> result = new ArrayList<>();
                index++; skipWhitespace();
                if (consumeIf(']')) return result;
                while (true) {
                    result.add(parseValue());
                    skipWhitespace();
                    if (consumeIf(']')) return result;
                    if (!consumeIf(',')) throw new IllegalArgumentException("Invalid JSON");
                }
            }
            private String parseString() {
                index++; StringBuilder out = new StringBuilder();
                while (index < input.length()) {
                    char c = input.charAt(index++);
                    if (c == '"') return out.toString();
                    if (c != '\\') { out.append(c); continue; }
                    char escaped = input.charAt(index++);
                    switch (escaped) {
                        case '"' -> out.append('"');
                        case '\\' -> out.append('\\');
                        case '/' -> out.append('/');
                        case 'b' -> out.append('\b');
                        case 'f' -> out.append('\f');
                        case 'n' -> out.append('\n');
                        case 'r' -> out.append('\r');
                        case 't' -> out.append('\t');
                        case 'u' -> {
                            String hex = input.substring(index, index + 4); index += 4;
                            out.append((char) Integer.parseInt(hex, 16));
                        }
                        default -> throw new IllegalArgumentException("Invalid JSON");
                    }
                }
                throw new IllegalArgumentException("Invalid JSON");
            }
            private Number parseNumber() {
                int start = index;
                while (index < input.length()) {
                    char c = input.charAt(index);
                    if (!"-+0123456789.eE".contains(String.valueOf(c))) break;
                    index++;
                }
                String number = input.substring(start, index);
                if (!NUMBER.matcher(number).matches()) throw new IllegalArgumentException("Invalid JSON");
                return number.contains(".") || number.contains("e") || number.contains("E")
                    ? Double.parseDouble(number) : Long.parseLong(number);
            }
            private void consume(String expected) {
                if (!input.startsWith(expected, index)) throw new IllegalArgumentException("Invalid JSON");
                index += expected.length();
            }
            private boolean consumeIf(char expected) {
                if (index < input.length() && input.charAt(index) == expected) {
                    index++; return true;
                }
                return false;
            }
        }
    }
}
