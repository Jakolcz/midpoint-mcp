package dev.kolacek.midpoint.mcp.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.arc.ClientProxy;
import io.quarkus.test.common.ResourceArg;
import io.quarkus.test.common.WithTestResource;
import io.quarkus.test.common.http.TestHTTPResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.quarkus.test.oidc.server.OidcWiremockTestResource;
import io.vertx.core.json.JsonObject;
import jakarta.inject.Inject;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** Remote mode: an MCP session (2025-11-25) belongs to the user who opened it (plan 0004, D3). */
// A server-sent stream that should have been refused never ends: fail instead of hanging the build.
@Timeout(60)
@QuarkusTest
@TestProfile(RemoteModeTest.Remote.class)
@WithTestResource(OidcWiremockTestResource.class)
@WithTestResource(value = FakeMidpointResource.class, initArgs = @ResourceArg(name = "remote", value = "true"))
class SessionBindingTest {

    private static final String PING = new JsonObject()
            .put("jsonrpc", "2.0")
            .put("id", 2)
            .put("method", "ping")
            .encode();

    @Inject
    SessionOwners sessionOwners;

    @TestHTTPResource("/mcp")
    URI mcp;

    private final HttpClient http = HttpClient.newHttpClient();

    @AfterEach
    void close() {
        http.close();
    }

    private HttpResponse<String> send(String method, URI uri, String token, String session, String body)
            throws Exception {
        var request = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(10))
                .header("Authorization", "Bearer " + token)
                .header("Accept", "application/json, text/event-stream")
                .header("Content-Type", "application/json")
                .header("MCP-Protocol-Version", "2025-11-25")
                .method(
                        method,
                        body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        if (session != null) {
            request.header(SessionOwners.SESSION_HEADER, session);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    /** Opens a session as the token's user and returns its ID. */
    private String openSession(String token) throws Exception {
        var initialize = new JsonObject()
                .put("jsonrpc", "2.0")
                .put("id", 1)
                .put("method", "initialize")
                .put(
                        "params",
                        new JsonObject()
                                .put("protocolVersion", "2025-11-25")
                                .put("capabilities", new JsonObject())
                                .put(
                                        "clientInfo",
                                        new JsonObject().put("name", "t").put("version", "1")));
        var response = send("POST", mcp, token, null, initialize.encode());
        assertEquals(200, response.statusCode(), response.body());
        String session = response.headers()
                .firstValue(SessionOwners.SESSION_HEADER)
                .orElseThrow(() -> new AssertionError("no session ID"));
        String initialized = new JsonObject()
                .put("jsonrpc", "2.0")
                .put("method", "notifications/initialized")
                .encode();
        assertEquals(202, send("POST", mcp, token, session, initialized).statusCode());
        return session;
    }

    @Test
    void anotherUserGets404ForASessionOnEveryMethod() throws Exception {
        String reader = RemoteModeTest.token("mcp.reader");
        String other = RemoteModeTest.token("mcp.self");
        String session = openSession(reader);
        assertEquals(200, send("POST", mcp, reader, session, PING).statusCode());

        assertEquals(404, send("POST", mcp, other, session, PING).statusCode());
        assertEquals(404, send("GET", mcp, other, session, null).statusCode());
        assertEquals(404, send("DELETE", mcp, other, session, null).statusCode());

        // The owner's session survived all three.
        assertEquals(200, send("POST", mcp, reader, session, PING).statusCode());
        var owners = ClientProxy.unwrap(sessionOwners).owners;
        assertTrue(owners.containsKey(session));
        var deleted = send("DELETE", mcp, reader, session, null);
        assertFalse(owners.containsKey(session), "the owner's DELETE forgets the session");
        assertEquals(2, deleted.statusCode() / 100, "status " + deleted.statusCode());
        assertEquals(404, send("POST", mcp, reader, session, PING).statusCode());
    }

    @Test
    void theSameUserWithAFreshTokenKeepsTheSession() throws Exception {
        String session = openSession(RemoteModeTest.token("mcp.reader"));

        assertEquals(
                200,
                send("POST", mcp, RemoteModeTest.token("mcp.reader"), session, PING)
                        .statusCode());
    }

    @Test
    void anUnknownSessionIs404() throws Exception {
        assertEquals(
                404,
                send("POST", mcp, RemoteModeTest.token("mcp.reader"), "bm8tc3VjaC1zZXNzaW9u", PING)
                        .statusCode());
    }

    @Test
    void theLegacySseTransportIsNotServed() throws Exception {
        String token = RemoteModeTest.token("mcp.reader");

        assertEquals(
                404, send("GET", mcp.resolve("/mcp/sse"), token, null, null).statusCode());
        assertEquals(
                404,
                send("POST", mcp.resolve("/mcp/messages/abc"), token, null, PING)
                        .statusCode());
    }

    @Test
    void anEntryTheExtensionNoLongerKnowsIsForgottenOn404() throws Exception {
        // As if the extension had closed an idle session that SessionOwners still remembers.
        var owners = ClientProxy.unwrap(sessionOwners).owners;
        owners.put("Z2hvc3Q", new SessionOwners.Owner(RemoteModeTest.ISSUER + "\nsub-mcp.reader", System.nanoTime()));

        assertEquals(
                404,
                send("POST", mcp, RemoteModeTest.token("mcp.reader"), "Z2hvc3Q", PING)
                        .statusCode());
        assertFalse(owners.containsKey("Z2hvc3Q"));
    }
}
