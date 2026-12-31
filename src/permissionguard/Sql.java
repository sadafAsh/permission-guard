package permissionguard;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Decides whether SQL text writes. */
final class Sql {

    private static final int FLAGS = Pattern.CASE_INSENSITIVE | Pattern.DOTALL;

    private static final Pattern ROW_LOCK = Pattern.compile("\\bfor\\s+(no\\s+key\\s+)?update\\b", FLAGS);
    private static final Pattern FIRST_WORD = Pattern.compile("[a-z]+", FLAGS);

    private static final Set<String> READS = Set.of("select", "with", "values", "table", "show", "explain",
            "describe", "desc", "fetch", "set", "reset", "use", "begin", "start", "commit", "rollback");

    /** A write nested in a statement that starts like a read, such as WITH x AS (DELETE FROM ...). */
    private static final Pattern NESTED_WRITE = Pattern.compile(
            "\\b(into|delete\\s+from|update\\s+\\S+.*?\\bset)\\b", FLAGS);

    /** How a string constant must start to be taken for a write statement rather than ordinary text. */
    private static final Pattern WRITE_CONSTANT = Pattern.compile("[\\s(]*("
            + "insert\\s+into|delete\\s+from|merge\\s+into|update\\s+\\S+(\\s+\\S+){0,3}?\\s+set|"
            + "truncate\\s+\\S+|(create|drop|alter)\\s+(\\w+\\s+){0,3}?"
            + "(table|schema|index|view|sequence|database|type|function|procedure|trigger|role|user)"
            + ")\\b.*", FLAGS);
    private static final Pattern WITH_CONSTANT = Pattern.compile("\\s*with\\s.*\\bas\\b.*", FLAGS);

    private Sql() {
    }

    /** For text known to be SQL. Statements that are not recognised as reads count as writes. */
    static boolean isWrite(String sql) {
        Stripped standard = strip(sql, false);
        if (sql.indexOf('\\') < 0) {
            return standard.unclear() || writes(standard.text());
        }
        // A reading that leaves a quote open is a syntax error, so nothing would run.
        Stripped escaped = strip(sql, true);
        return standard.unclear() || escaped.unclear() || standard.closed() && writes(standard.text()) || escaped.closed() && writes(escaped.text())
                || !standard.closed() && !escaped.closed();
    }

    private static boolean writes(String stripped) {
        for (String statement : ROW_LOCK.matcher(stripped).replaceAll(" ").split(";")) {
            Matcher first = FIRST_WORD.matcher(statement);
            if (first.find() && (!READS.contains(first.group().toLowerCase(Locale.ROOT))
                    || NESTED_WRITE.matcher(statement).find())) {
                return true;
            }
        }
        return false;
    }

    /** For any string constant, which may not be SQL at all. */
    static boolean looksLikeWrite(String constant) {
        String text = normalize(constant);
        return WRITE_CONSTANT.matcher(text).matches()
                || WITH_CONSTANT.matcher(text).matches() && NESTED_WRITE.matcher(text).find();
    }

    static String summary(String sql) {
        String line = sql.replace('\u0001', '?').strip().replaceAll("\\s+", " ");
        return line.length() <= 80 ? line : line.substring(0, 77) + "...";
    }

    private static String normalize(String sql) {
        return ROW_LOCK.matcher(strip(sql, false).text()).replaceAll(" ");
    }

    /**
     * SQL without its comments and with ? for quoted text, whether every quote and comment is closed, and
     * whether it has a comment that databases read differently: a nested one, or one that MySQL executes.
     */
    private record Stripped(String text, boolean closed, boolean unclear) {
    }

    /**
     * Databases disagree on whether a backslash escapes a quote in an ordinary string. If the SQL has one,
     * the caller reads it both ways.
     */
    private static Stripped strip(String sql, boolean backslashEscapes) {
        StringBuilder text = new StringBuilder(sql.length());
        int length = sql.length();
        boolean unclear = false;
        int i = 0;
        while (i < length) {
            char c = sql.charAt(i);
            int end;
            if (isWordStart(c)) {
                end = i + 1;
                while (end < length && (isWordStart(sql.charAt(end)) || isDigit(sql.charAt(end))
                        || sql.charAt(end) == '$')) {
                    end++;
                }
                boolean escapeString = end == i + 1 && (c == 'e' || c == 'E') && end < length && sql.charAt(end) == '\'';
                if (!escapeString) {
                    text.append(sql, i, end);
                    i = end;
                    continue;
                }
                end = endOfQuoted(sql, end, true); // PostgreSQL's E'...', which may continue on the next line
                for (int next = continuation(sql, end); next >= 0; next = continuation(sql, end)) {
                    end = endOfQuoted(sql, next, true);
                }
                text.append(" ? ");
            } else if (c == '\'' || c == '"' || c == '`') {
                end = endOfQuoted(sql, i, backslashEscapes && c != '`');
                text.append(" ? ");
            } else if (sql.startsWith("--", i)) {
                end = i;
                while (end < length && sql.charAt(end) != '\n' && sql.charAt(end) != '\r') {
                    end++;
                }
                text.append(' ');
            } else if (sql.startsWith("/*", i)) {
                end = sql.indexOf("*/", i + 2);
                end = end < 0 ? -1 : end + 2;
                int nested = sql.indexOf("/*", i + 2);
                unclear |= sql.startsWith("!", i + 2) || sql.startsWith("M!", i + 2)
                        || nested >= 0 && nested < end;
                text.append(' ');
            } else if (c == '$' && dollarQuote(sql, i) != null) { // PostgreSQL's $$...$$ and $tag$...$tag$
                String quote = dollarQuote(sql, i);
                end = sql.indexOf(quote, i + quote.length());
                end = end < 0 ? -1 : end + quote.length();
                text.append(" ? ");
            } else {
                text.append(c);
                end = i + 1;
            }
            if (end < 0) {
                return new Stripped(text.append(sql, i, length).toString(), false, unclear);
            }
            i = end;
        }
        return new Stripped(text.toString(), true, unclear);
    }

    /** The index after the closing quote, or -1. A doubled quote does not close. */
    private static int endOfQuoted(String sql, int start, boolean backslashEscapes) {
        char quote = sql.charAt(start);
        for (int i = start + 1; i < sql.length(); i++) {
            char c = sql.charAt(i);
            if (c == '\\' && backslashEscapes) {
                i++;
            } else if (c == quote) {
                if (i + 1 == sql.length() || sql.charAt(i + 1) != quote) {
                    return i + 1;
                }
                i++;
            }
        }
        return -1;
    }

    /** The next quote, if only white space with a line break is before it, or -1. */
    private static int continuation(String sql, int end) {
        int next = end;
        while (next >= 0 && next < sql.length() && Character.isWhitespace(sql.charAt(next))) {
            next++;
        }
        return next > end && sql.startsWith("'", next) && sql.substring(end, next).matches("(?s).*[\\n\\r].*") ? next : -1;
    }

    /** The opening $$ or $tag$ at the index, or null. */
    private static String dollarQuote(String sql, int start) {
        for (int i = start + 1; i < sql.length(); i++) {
            char c = sql.charAt(i);
            if (c == '$') {
                return sql.substring(start, i + 1);
            }
            if (!isWordStart(c) && !(isDigit(c) && i > start + 1)) {
                return null;
            }
        }
        return null;
    }

    private static boolean isWordStart(char c) {
        return c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c == '_' || c >= 0x80;
    }

    private static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }
}
