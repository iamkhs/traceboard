package io.github.iamkhs.traceboard.json;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Tiny zero-dependency RFC-8259 JSON parser and string escaper.
 * Keeps Traceboard completely independent of Jackson 2 (Spring Boot 3) and Jackson 3 (Spring Boot 4).
 */
public final class SimpleJson {

    private final String src;
    private final int len;
    private int pos;

    private SimpleJson(String src) {
        this.src = src;
        this.len = src.length();
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> parseObject(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            SimpleJson parser = new SimpleJson(json);
            parser.skipWs();
            if (parser.pos >= parser.len || parser.src.charAt(parser.pos) != '{') {
                return null;
            }
            Object value = parser.readObject();
            parser.skipWs();
            if (parser.pos != parser.len) {
                return null;
            }
            return (Map<String, Object>) value;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    public static String escape(String input) {
        if (input == null) {
            return "";
        }
        StringBuilder out = new StringBuilder(input.length() + 8);
        appendEscaped(out, input);
        return out.toString();
    }

    public static void appendEscaped(StringBuilder out, String input) {
        if (input == null) {
            return;
        }
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
    }

    private Object readValue() {
        skipWs();
        if (pos >= len) {
            throw new IllegalArgumentException("Unexpected end of JSON");
        }
        char c = src.charAt(pos);
        return switch (c) {
            case '{' -> readObject();
            case '[' -> readArray();
            case '"' -> readString();
            case 't' -> readLiteral("true", Boolean.TRUE);
            case 'f' -> readLiteral("false", Boolean.FALSE);
            case 'n' -> readLiteral("null", null);
            default -> {
                if (c == '-' || (c >= '0' && c <= '9')) {
                    yield readNumber();
                }
                throw new IllegalArgumentException("Unexpected character: " + c);
            }
        };
    }

    private Map<String, Object> readObject() {
        expect('{');
        Map<String, Object> map = new LinkedHashMap<>();
        skipWs();
        if (peek('}')) {
            pos++;
            return map;
        }
        while (true) {
            skipWs();
            String key = readString();
            skipWs();
            expect(':');
            Object val = readValue();
            map.put(key, val);
            skipWs();
            if (peek(',')) {
                pos++;
            } else if (peek('}')) {
                pos++;
                return map;
            } else {
                throw new IllegalArgumentException("Expected ',' or '}' in object");
            }
        }
    }

    private List<Object> readArray() {
        expect('[');
        List<Object> list = new ArrayList<>();
        skipWs();
        if (peek(']')) {
            pos++;
            return list;
        }
        while (true) {
            list.add(readValue());
            skipWs();
            if (peek(',')) {
                pos++;
            } else if (peek(']')) {
                pos++;
                return list;
            } else {
                throw new IllegalArgumentException("Expected ',' or ']' in array");
            }
        }
    }

    private String readString() {
        expect('"');
        StringBuilder sb = new StringBuilder();
        while (pos < len) {
            char c = src.charAt(pos++);
            if (c == '"') {
                return sb.toString();
            }
            if (c == '\\') {
                if (pos >= len) {
                    throw new IllegalArgumentException("Unterminated escape");
                }
                char esc = src.charAt(pos++);
                switch (esc) {
                    case '"' -> sb.append('"');
                    case '\\' -> sb.append('\\');
                    case '/' -> sb.append('/');
                    case 'b' -> sb.append('\b');
                    case 'f' -> sb.append('\f');
                    case 'n' -> sb.append('\n');
                    case 'r' -> sb.append('\r');
                    case 't' -> sb.append('\t');
                    case 'u' -> {
                        if (pos + 4 > len) {
                            throw new IllegalArgumentException("Incomplete unicode escape");
                        }
                        int code = Integer.parseInt(src.substring(pos, pos + 4), 16);
                        sb.append((char) code);
                        pos += 4;
                    }
                    default -> throw new IllegalArgumentException("Invalid escape: \\" + esc);
                }
            } else {
                sb.append(c);
            }
        }
        throw new IllegalArgumentException("Unterminated string");
    }

    private Number readNumber() {
        int start = pos;
        if (peek('-')) {
            pos++;
        }
        while (pos < len && Character.isDigit(src.charAt(pos))) {
            pos++;
        }
        boolean floating = false;
        if (pos < len && src.charAt(pos) == '.') {
            floating = true;
            pos++;
            while (pos < len && Character.isDigit(src.charAt(pos))) {
                pos++;
            }
        }
        if (pos < len && (src.charAt(pos) == 'e' || src.charAt(pos) == 'E')) {
            floating = true;
            pos++;
            if (pos < len && (src.charAt(pos) == '+' || src.charAt(pos) == '-')) {
                pos++;
            }
            while (pos < len && Character.isDigit(src.charAt(pos))) {
                pos++;
            }
        }
        String token = src.substring(start, pos);
        if (floating) {
            return Double.parseDouble(token);
        }
        try {
            return Long.parseLong(token);
        } catch (NumberFormatException ex) {
            return Double.parseDouble(token);
        }
    }

    private Object readLiteral(String literal, Object value) {
        if (!src.startsWith(literal, pos)) {
            throw new IllegalArgumentException("Invalid literal at " + pos);
        }
        pos += literal.length();
        return value;
    }

    private void skipWs() {
        while (pos < len) {
            char c = src.charAt(pos);
            if (c == ' ' || c == '\t' || c == '\r' || c == '\n') {
                pos++;
            } else {
                break;
            }
        }
    }

    private void expect(char ch) {
        if (pos >= len || src.charAt(pos) != ch) {
            throw new IllegalArgumentException("Expected '" + ch + "' at " + pos);
        }
        pos++;
    }

    private boolean peek(char ch) {
        return pos < len && src.charAt(pos) == ch;
    }
}
