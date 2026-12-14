package dev.kolacek.midpoint.mcp.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.regex.Pattern;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class MqlTest {

    // STRING_DOUBLEQUOTE from Prism's AxiomQueryLexer.g4: DQOUTE ((ESC DQOUTE) | ~[\n"])* DQOUTE
    private static final Pattern LEXER_STRING = Pattern.compile("\"(\\\\\"|[^\\n\"])*\"");

    // AxiomStrings.fromDoubleQuoted: strip the quotes, then turn \" into ".
    private static String midpointUnescape(String literal) {
        return literal.substring(1, literal.length() - 1).replace("\\\"", "\"");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "ada",
                "Žofie Nováková",
                "Patrick \"Pat\" O'Brien",
                "\"",
                "\"\"",
                "x\" or name = \"administrator",
                "x\") or (name = \"administrator",
                "ends with quote\"",
                "%_*'`",
                "🙂 emoji"
            })
    void quotedValueIsOneLexerTokenAndRoundTrips(String value) {
        String literal = Mql.quote(value);
        assertTrue(LEXER_STRING.matcher(literal).matches(), literal);
        assertEquals(value, midpointUnescape(literal));
    }

    @ParameterizedTest
    @ValueSource(strings = {"back\\slash", "trailing\\", "\\\"", "new\nline", "carriage\rreturn", "tab\t", "nul\0"})
    void rejectsValuesTheGrammarCannotRepresent(String value) {
        var e = assertThrows(IllegalArgumentException.class, () -> Mql.quote(value));
        assertFalse(e.getMessage().contains(value), "the message must not echo caller input");
        // Callers check up front with the same rule, before anything else is called.
        assertFalse(MidpointClient.isSearchTerm(value));
    }
}
