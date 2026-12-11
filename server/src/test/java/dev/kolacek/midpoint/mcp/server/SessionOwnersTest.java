package dev.kolacek.midpoint.mcp.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import io.quarkus.security.runtime.QuarkusPrincipal;
import io.quarkus.security.runtime.QuarkusSecurityIdentity;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import org.eclipse.microprofile.jwt.JsonWebToken;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Who owns a session: never a key that several callers could share. */
class SessionOwnersTest {

    private static QuarkusSecurityIdentity identity(java.security.Principal principal) {
        return QuarkusSecurityIdentity.builder().setPrincipal(principal).build();
    }

    private static JsonWebToken jwt(String issuer, String subject) {
        Map<String, Object> claims = new HashMap<>();
        claims.put("iss", issuer);
        claims.put("sub", subject);
        claims.put("preferred_username", "jdoe");
        return new JsonWebToken() {
            @Override
            public String getName() {
                return "jdoe";
            }

            @Override
            public Set<String> getClaimNames() {
                return claims.keySet();
            }

            @Override
            @SuppressWarnings("unchecked")
            public <T> T getClaim(String claimName) {
                return (T) claims.get(claimName);
            }
        };
    }

    @Test
    void aJwtIsOwnedByItsIssuerAndSubject() {
        assertEquals(
                "https://sso.example.com\nf138", SessionOwners.owner(identity(jwt("https://sso.example.com", "f138"))));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " "})
    void aJwtWithoutASubjectOrIssuerOwnsNothing(String blank) {
        assertNull(SessionOwners.owner(identity(jwt("https://sso.example.com", blank))));
        assertNull(SessionOwners.owner(identity(jwt("https://sso.example.com", null))));
        assertNull(SessionOwners.owner(identity(jwt(blank, "f138"))));
        assertNull(SessionOwners.owner(identity(jwt(null, "f138"))));
    }

    @Test
    void anotherPrincipalIsOwnedByItsNameUnlessThatIsBlank() {
        assertEquals("jdoe", SessionOwners.owner(identity(new QuarkusPrincipal("jdoe"))));
        assertNull(SessionOwners.owner(identity(new QuarkusPrincipal(""))));
        assertNull(SessionOwners.owner(identity(new QuarkusPrincipal(" "))));
    }

    @Test
    void anonymousOwnsNothing() {
        assertNull(SessionOwners.owner(null));
        assertNull(SessionOwners.owner(
                QuarkusSecurityIdentity.builder().setAnonymous(true).build()));
    }
}
