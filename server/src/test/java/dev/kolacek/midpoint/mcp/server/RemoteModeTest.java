package dev.kolacek.midpoint.mcp.server;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.tomakehurst.wiremock.WireMockServer;
import dev.kolacek.midpoint.mcp.client.FakeMidpoint;
import io.quarkiverse.mcp.server.McpProtocolVersion;
import io.quarkiverse.mcp.server.test.McpAssured;
import io.quarkus.test.common.ResourceArg;
import io.quarkus.test.common.WithTestResource;
import io.quarkus.test.common.http.TestHTTPResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import io.quarkus.test.oidc.server.OidcWireMock;
import io.quarkus.test.oidc.server.OidcWiremockTestResource;
import io.smallrye.jwt.build.Jwt;
import io.vertx.core.json.JsonObject;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.stream.Collectors;
import org.jboss.logmanager.ExtLogRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Remote mode (plan 0004): every request needs a valid token for this server; each midPoint tool call exchanges it for
 * a midPoint token and acts as the caller with that one. The caller's own token never reaches midPoint.
 */
@QuarkusTest
@TestProfile(RemoteModeTest.Remote.class)
@WithTestResource(OidcWiremockTestResource.class)
@WithTestResource(value = FakeMidpointResource.class, initArgs = @ResourceArg(name = "remote", value = "true"))
class RemoteModeTest {

    static final String PUBLIC_URL = "https://mcp.example.com/mcp";
    static final String ISSUER = "https://server.example.com"; // OidcWiremockTestResource's
    static final String CLIENT_SECRET = "Mkr.Test.Client1";
    private static final String P = "7d3c6e2a-4b1f-4c8e-9a10-000000000";

    public static class Remote implements QuarkusTestProfile {
        @Override
        public String getConfigProfile() {
            return "remote";
        }

        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of(
                    "oidc.issuer-url", "${keycloak.url}/realms/quarkus",
                    "oidc.client-id", "midpoint-mcp",
                    "oidc.client-secret", CLIENT_SECRET,
                    "mcp.public-url", PUBLIC_URL,
                    "midpoint.token-audience", "midpoint");
        }
    }

    @OidcWireMock
    WireMockServer idp;

    @TestHTTPResource("/mcp")
    URI mcp;

    private FakeMidpoint midpoint;

    @BeforeEach
    void reset() {
        midpoint = FakeMidpointResource.midpoint;
        midpoint.requests().clear();
        idp.resetRequests();
    }

    static String token(String user, String issuer, String audience, Instant expires) {
        return Jwt.preferredUserName(user)
                .subject("sub-" + user)
                .issuer(issuer)
                .audience(audience)
                .issuedAt(expires.minusSeconds(300))
                .expiresAt(expires)
                .jws()
                .keyId("1")
                .sign("privateKey.jwk");
    }

    static String token(String user) {
        return token(user, ISSUER, PUBLIC_URL, Instant.now().plusSeconds(300));
    }

    /** The identity provider exchanges {@code callerToken} for {@code midpointToken}, for midPoint's audience. */
    static void exchanges(WireMockServer idp, String callerToken, String midpointToken) {
        idp.stubFor(post(urlEqualTo("/auth/realms/quarkus/token"))
                .withHeader(
                        "Authorization",
                        equalTo("Basic "
                                + Base64.getEncoder()
                                        .encodeToString(("midpoint-mcp:" + CLIENT_SECRET).getBytes(UTF_8))))
                .withRequestBody(containing("grant_type=urn%3Aietf%3Aparams%3Aoauth%3Agrant-type%3Atoken-exchange"))
                .withRequestBody(
                        containing("subject_token_type=urn%3Aietf%3Aparams%3Aoauth%3Atoken-type%3Aaccess_token"))
                .withRequestBody(containing("audience=midpoint"))
                .withRequestBody(containing("subject_token=" + callerToken))
                .willReturn(aResponse()
                        .withHeader("Content-Type", "application/json")
                        .withBody(new JsonObject()
                                .put("access_token", midpointToken)
                                .put("token_type", "Bearer")
                                .put("expires_in", 300)
                                .encode())));
    }

    private HttpResponse<String> initialize(String token) throws Exception {
        var request = HttpRequest.newBuilder(mcp)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(new JsonObject()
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
                                                new JsonObject()
                                                        .put("name", "t")
                                                        .put("version", "1")))
                        .encode()));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        try (var http = HttpClient.newHttpClient()) {
            return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        }
    }

    @Test
    void withoutATokenTheServerAnswers401AndNamesItsMetadata() throws Exception {
        var response = initialize(null);

        assertEquals(401, response.statusCode());
        String challenge = response.headers().firstValue("WWW-Authenticate").orElse("");
        assertTrue(challenge.startsWith("Bearer"), challenge);
        assertTrue(
                challenge.contains("resource_metadata=\"https://" + mcp.getAuthority()
                        + "/.well-known/oauth-protected-resource/mcp\""),
                challenge);
        assertTrue(midpoint.requests().isEmpty());
    }

    @Test
    void theMetadataNamesThisServerAndItsIdentityProvider() throws Exception {
        URI metadata = mcp.resolve("/.well-known/oauth-protected-resource/mcp");
        try (var http = HttpClient.newHttpClient()) {
            var response =
                    http.send(HttpRequest.newBuilder(metadata).GET().build(), HttpResponse.BodyHandlers.ofString());

            assertEquals(200, response.statusCode());
            var body = new JsonObject(response.body());
            assertEquals(PUBLIC_URL, body.getString("resource"));
            assertEquals(1, body.getJsonArray("authorization_servers").size());
            assertTrue(body.getJsonArray("authorization_servers").getString(0).endsWith("/auth/realms/quarkus"));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"expired", "other issuer", "other audience", "not a JWT"})
    void tokensNotValidForThisServerAre401(String kind) throws Exception {
        Instant soon = Instant.now().plusSeconds(300);
        String token = switch (kind) {
            case "expired" ->
                token("mcp.reader", ISSUER, PUBLIC_URL, Instant.now().minusSeconds(600));
            case "other issuer" -> token("mcp.reader", "https://idp.example.org", PUBLIC_URL, soon);
            case "other audience" -> token("mcp.reader", ISSUER, "https://other.example.com", soon);
            default -> "not-a-jwt";
        };

        assertEquals(401, initialize(token).statusCode());
        assertTrue(midpoint.requests().isEmpty());
        assertTrue(idp.findAll(postRequestedFor(urlEqualTo("/auth/realms/quarkus/token")))
                .isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"2025-11-25", "2026-07-28"})
    void everyMidpointToolActsAsTheCallerWithAnExchangedToken(String protocolVersion) {
        String callerToken = token("mcp.reader");
        exchanges(idp, callerToken, "midpoint-token-for-reader");
        midpoint.respondWithFixture("self", "4.11", "self.json");
        String user = P + "107";
        Map<String, Map<String, Object>> tools = Map.of(
                "whoami", Map.of(),
                "find_user", Map.of("query", "ldap"),
                "get_user_access", Map.of("userOid", user),
                "list_user_accounts", Map.of("userOid", user),
                "list_provisioning_errors", Map.of(),
                "explain_provisioning_failure", Map.of("userOid", user));
        try (var client = McpAssured.newStreamableClient()
                .setProtocolVersion(McpProtocolVersion.from(protocolVersion))
                .setBearerToken(callerToken)
                .build()
                .connect()) {
            // Every tool but ping talks to midPoint, so every other tool must be in the list above.
            client.when()
                    .toolsList(page -> assertEquals(
                            new TreeSet<>(tools.keySet()),
                            page.tools().stream()
                                    .map(tool -> tool.name())
                                    .filter(name -> !name.equals("ping"))
                                    .collect(Collectors.toCollection(TreeSet::new))))
                    .toolsCall("whoami", Map.of(), response -> {
                        assertFalse(response.isError());
                        assertEquals("mcp.reader", ((JsonObject) response.structuredContent()).getString("name"));
                    })
                    .thenAssertResults();
            var calls = client.when();
            // The fake midPoint has no fixtures for these, so they fail there; what matters is how they called it.
            tools.forEach((tool, args) -> calls.toolsCall(tool, args, response -> {}));
            calls.thenAssertResults();
        }

        // One exchange per tool call (whoami twice), and midPoint only ever saw the exchanged token.
        assertEquals(
                tools.size() + 1,
                idp.findAll(postRequestedFor(urlEqualTo("/auth/realms/quarkus/token")))
                        .size());
        assertFalse(midpoint.requests().isEmpty());
        for (var request : midpoint.requests()) {
            assertEquals(
                    List.of("Bearer midpoint-token-for-reader"),
                    request.headers().get("Authorization"));
            assertFalse(new String(request.body(), UTF_8).contains(callerToken));
        }
    }

    @Test
    void eachUserActsAsThemselfAndTheAuditLineNamesThem() {
        String reader = token("mcp.reader");
        String self = token("mcp.self");
        exchanges(idp, reader, "midpoint-token-for-reader");
        exchanges(idp, self, "midpoint-token-for-self");
        midpoint.respondWithFixture("self", "4.11", "self.json");
        List<String> lines = new ArrayList<>();
        Handler capture = new Handler() {
            @Override
            public void publish(LogRecord record) {
                lines.add(((ExtLogRecord) record).getFormattedMessage());
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        };
        Logger audit = Logger.getLogger(ToolCalls.AUDIT_CATEGORY);
        audit.addHandler(capture);
        try {
            for (String token : List.of(reader, self)) {
                try (var client = McpAssured.newStreamableClient()
                        .setBearerToken(token)
                        .build()
                        .connect()) {
                    client.when()
                            .toolsCall("whoami", Map.of(), response -> assertFalse(response.isError()))
                            .thenAssertResults();
                }
            }
        } finally {
            audit.removeHandler(capture);
        }

        assertEquals(
                List.of("Bearer midpoint-token-for-reader", "Bearer midpoint-token-for-self"),
                midpoint.requests().stream()
                        .map(request -> request.headers().getFirst("Authorization"))
                        .toList());
        assertEquals(2, lines.size(), lines.toString());
        assertTrue(lines.get(0).startsWith("tool=whoami user=mcp.reader "), lines.get(0));
        assertTrue(lines.get(1).startsWith("tool=whoami user=mcp.self "), lines.get(1));
    }

    @Test
    void aRefusedExchangeStopsTheCallBeforeMidpoint() {
        String token = token("mcp.reader");
        idp.stubFor(post(urlEqualTo("/auth/realms/quarkus/token"))
                .withRequestBody(containing("subject_token=" + token))
                .willReturn(aResponse()
                        .withStatus(400)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"error\":\"access_denied\",\"error_description\":\"Client is not within the"
                                + " token audience\"}")));
        try (var client =
                McpAssured.newStreamableClient().setBearerToken(token).build().connect()) {
            client.when()
                    .toolsCall("whoami", Map.of(), response -> {
                        assertTrue(response.isError());
                        String text = response.firstContent().asText().text();
                        assertTrue(text.contains("did not exchange"), text);
                        assertFalse(text.contains("Client is not within"), text);
                    })
                    .thenAssertResults();
        }
        assertTrue(midpoint.requests().isEmpty());
    }

    @Test
    void midpointRejectingTheExchangedTokenPointsAtItsOidcModule() {
        String token = token("mcp.reader");
        exchanges(idp, token, "midpoint-token-for-reader");
        midpoint.respond("self", 401, null, new byte[0]);
        try (var client =
                McpAssured.newStreamableClient().setBearerToken(token).build().connect()) {
            client.when()
                    .toolsCall("whoami", Map.of(), response -> {
                        assertTrue(response.isError());
                        String text = response.firstContent().asText().text();
                        assertTrue(text.contains("OIDC module"), text);
                        assertFalse(text.contains("MIDPOINT_USERNAME"), text);
                    })
                    .thenAssertResults();
        }
    }

    @Test
    void pingNeedsATokenToo() throws Exception {
        assertEquals(401, initialize(null).statusCode());
        try (var client = McpAssured.newStreamableClient()
                .setBearerToken(token("mcp.reader"))
                .build()
                .connect()) {
            client.when()
                    .toolsCall("ping", Map.of(), response -> assertFalse(response.isError()))
                    .thenAssertResults();
        }
        assertTrue(idp.findAll(postRequestedFor(urlEqualTo("/auth/realms/quarkus/token")))
                .isEmpty());
    }

    @Test
    void aTokenWithoutASubjectIs401() throws Exception {
        String noSubject = Jwt.preferredUserName("mcp.reader")
                .issuer(ISSUER)
                .audience(PUBLIC_URL)
                .expiresAt(Instant.now().plusSeconds(300))
                .jws()
                .keyId("1")
                .sign("privateKey.jwk");

        assertEquals(401, initialize(noSubject).statusCode());
    }

    @Test
    void argumentsAreCheckedBeforeTheIdentityProviderIsAsked() {
        String token = token("mcp.reader");
        exchanges(idp, token, "midpoint-token-for-reader");
        List<Map.Entry<String, Map<String, Object>>> rejected = List.of(
                Map.entry("find_user", Map.of("query", " ")),
                Map.entry("find_user", Map.of("query", "a\\b")),
                Map.entry("find_user", Map.of("query", "a\tb")),
                Map.entry("get_user_access", Map.of("userOid", "x y")),
                Map.entry("list_user_accounts", Map.of("userOid", P + "107", "limit", 0)),
                Map.entry("list_provisioning_errors", Map.of("days", 0)),
                Map.entry("explain_provisioning_failure", Map.of("userOid", P + "107", "resourceOid", "a b")));
        try (var client =
                McpAssured.newStreamableClient().setBearerToken(token).build().connect()) {
            var calls = client.when();
            rejected.forEach(call ->
                    calls.toolsCall(call.getKey(), call.getValue(), response -> assertTrue(response.isError())));
            calls.thenAssertResults();
        }

        assertTrue(idp.findAll(postRequestedFor(urlEqualTo("/auth/realms/quarkus/token")))
                .isEmpty());
        assertTrue(midpoint.requests().isEmpty());
    }

    @Test
    void aFailedExchangeStillNamesTheTargetInTheAuditLine() {
        String token = token("mcp.reader"); // no exchange stub: the provider answers 404
        List<String> lines = new ArrayList<>();
        Handler capture = new Handler() {
            @Override
            public void publish(LogRecord record) {
                lines.add(((ExtLogRecord) record).getFormattedMessage());
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        };
        Logger audit = Logger.getLogger(ToolCalls.AUDIT_CATEGORY);
        audit.addHandler(capture);
        try (var client =
                McpAssured.newStreamableClient().setBearerToken(token).build().connect()) {
            client.when()
                    .toolsCall(
                            "get_user_access", Map.of("userOid", P + "107"), response -> assertTrue(response.isError()))
                    .thenAssertResults();
        } finally {
            audit.removeHandler(capture);
        }

        assertEquals(1, lines.size(), lines.toString());
        assertTrue(lines.getFirst().contains("target=" + P + "107 outcome=exchange-failed"), lines.getFirst());
    }
}
