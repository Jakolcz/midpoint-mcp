package dev.kolacek.midpoint.mcp.client;

/**
 * Escaping for midPoint Query Language string values. Every caller-supplied value in a query goes through {@link
 * #quote}; paths, operators and matching rules are constants in this module.
 *
 * <p>Prism's lexer ({@code AxiomQueryLexer.g4}) reads a double-quoted string as {@code "} followed by {@code \"} or any
 * character except newline and {@code "}, then {@code "}; its unescaping only turns {@code \"} into {@code "}. A
 * backslash cannot itself be escaped, so values containing one are rejected, as are control characters.
 */
final class Mql {

    private Mql() {}

    /** Returns {@code value} as a double-quoted query literal that midPoint reads back as exactly {@code value}. */
    static String quote(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '\\' || Character.isISOControl(c)) {
                // The message must not echo the value: it is caller input.
                throw new IllegalArgumentException("Search values must not contain backslashes or control characters");
            }
        }
        return '"' + value.replace("\"", "\\\"") + '"';
    }
}
