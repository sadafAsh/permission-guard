package permissionguard;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Reads JSON into maps, lists, strings, booleans, numbers as Double, and null. */
final class Json {

    private final String text;
    private int position;

    private Json(String text) {
        this.text = text;
    }

    static Object parse(String text) {
        Json json = new Json(text);
        Object value = json.value();
        json.skipSpace();
        if (json.position != text.length()) {
            throw json.error();
        }
        return value;
    }

    private Object value() {
        skipSpace();
        char c = peek();
        if (c == '{') {
            Map<String, Object> object = new LinkedHashMap<>();
            position++;
            while (!closes('}', object.isEmpty())) {
                skipSpace();
                String key = string();
                skipSpace();
                expect(':');
                object.put(key, value());
            }
            return object;
        }
        if (c == '[') {
            List<Object> list = new ArrayList<>();
            position++;
            while (!closes(']', list.isEmpty())) {
                list.add(value());
            }
            return list;
        }
        if (c == '"') {
            return string();
        }
        int start = position;
        while (position < text.length() && ",]} \t\r\n".indexOf(text.charAt(position)) < 0) {
            position++;
        }
        String word = text.substring(start, position);
        try {
            return switch (word) {
                case "true" -> true;
                case "false" -> false;
                case "null" -> null;
                default -> Double.valueOf(word);
            };
        } catch (NumberFormatException e) {
            throw error();
        }
    }

    /** Whether the object or list ends here. If not, passes the comma before the next element. */
    private boolean closes(char end, boolean first) {
        skipSpace();
        if (peek() == end) {
            position++;
            return true;
        }
        if (!first) {
            expect(',');
        }
        return false;
    }

    private String string() {
        expect('"');
        StringBuilder result = new StringBuilder();
        while (peek() != '"') {
            char c = text.charAt(position++);
            if (c != '\\') {
                result.append(c);
                continue;
            }
            char escaped = peek();
            position++;
            switch (escaped) {
                case 'n' -> result.append('\n');
                case 't' -> result.append('\t');
                case 'r' -> result.append('\r');
                case 'b' -> result.append('\b');
                case 'f' -> result.append('\f');
                case 'u' -> {
                    if (position + 4 > text.length()) {
                        throw error();
                    }
                    try {
                        result.append((char) Integer.parseInt(text, position, position + 4, 16));
                    } catch (NumberFormatException e) {
                        throw error();
                    }
                    position += 4;
                }
                case '"', '\\', '/' -> result.append(escaped);
                default -> throw error();
            }
        }
        position++;
        return result.toString();
    }

    private void expect(char c) {
        if (peek() != c) {
            throw error();
        }
        position++;
    }

    private char peek() {
        if (position >= text.length()) {
            throw error();
        }
        return text.charAt(position);
    }

    private void skipSpace() {
        while (position < text.length() && " \t\r\n".indexOf(text.charAt(position)) >= 0) {
            position++;
        }
    }

    private IllegalArgumentException error() {
        return new IllegalArgumentException("not valid JSON at character " + position);
    }
}
