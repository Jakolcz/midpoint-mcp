package dev.kolacek.midpoint.mcp.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkiverse.mcp.server.McpProtocolVersion;
import io.quarkiverse.mcp.server.ToolResponse;
import io.quarkiverse.mcp.server.test.McpAssured;
import io.quarkiverse.mcp.server.test.McpAssured.McpStreamableTestClient;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Remote mode against the real thing (plan 0004, task 6): the packaged jar over HTTP, users logged in at the dev
 * Keycloak, their tokens exchanged there, midPoint accepting the exchanged ones. Needs the stack of dev/compose.yaml,
 * seeded with dev/seed-failures.sh. Run with {@code ./mvnw verify -Pmidpoint-it}; {@code MIDPOINT_IT_URL} and
 * {@code KEYCLOAK_IT_URL} default to the compose URLs.
 */
class RemoteModeMidpointIT {

    private static final String MIDPOINT =
            Objects.requireNonNullElse(System.getenv("MIDPOINT_IT_URL"), "http://localhost:8080/midpoint");
    private static final String REALM =
            Objects.requireNonNullElse(System.getenv("KEYCLOAK_IT_URL"), "http://localhost:8180") + "/realms/midpoint";
    // The dev realm's tokens for the MCP server carry this audience (dev/keycloak/midpoint-realm.json).
    private static final URI SERVER = URI.create("http://localhost:8081");
    private static final String PUBLIC_URL = SERVER + "/mcp";
    // Public dev-only secrets of the dev realm.
    private static final String PASSWORD = "McpDev.2026";
    private static final String CLIENT_SECRET = "Mkr.Kc.Client1";
    private static final String P = "7d3c6e2a-4b1f-4c8e-9a10-000000000";
    private static final String HEALTHY = P + "107";
    private static final String SELF = P + "102";

    private static Process server;
    private static File log;

    @BeforeAll
    static void start() throws Exception {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        log = File.createTempFile("remote-mode-it", ".log");
        log.deleteOnExit();
        var builder = new ProcessBuilder(
                        java,
                        "-Dquarkus.profile=remote",
                        "-Dquarkus.http.host=127.0.0.1",
                        "-Dquarkus.http.port=" + SERVER.getPort(),
                        // Plain HTTP here; behind a TLS proxy the default (https) is right.
                        "-Dquarkus.oidc.resource-metadata.force-https-scheme=false",
                        "-jar",
                        "target/quarkus-app/quarkus-run.jar")
                .redirectErrorStream(true)
                .redirectOutput(log);
        builder.environment()
                .keySet()
                .removeIf(name -> name.startsWith("MIDPOINT_") || name.startsWith("OIDC_") || name.startsWith("MCP_"));
        builder.environment()
                .putAll(Map.of(
                        "MIDPOINT_URL", MIDPOINT,
                        "OIDC_ISSUER_URL", REALM,
                        "OIDC_CLIENT_ID", "midpoint-mcp",
                        "OIDC_CLIENT_SECRET", CLIENT_SECRET,
                        "MCP_PUBLIC_URL", PUBLIC_URL,
                        "MIDPOINT_TOKEN_AUDIENCE", "midpoint"));
        server = builder.start();
        long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (!listening()) {
            if (!server.isAlive() || System.nanoTime() > deadline) {
                throw new AssertionError("remote mode did not start: " + Files.readString(log.toPath()));
            }
            Thread.sleep(250);
        }
    }

    @AfterAll
    static void stop() throws Exception {
        if (server != null) {
            server.destroy();
            if (!server.waitFor(10, TimeUnit.SECONDS)) {
                server.destroyForcibly();
            }
        }
    }

    private static HttpResponse<String> send(HttpRequest.Builder request) {
        try (var http = HttpClient.newHttpClient()) {
            return http.send(request.timeout(Duration.ofSeconds(10)).build(), HttpResponse.BodyHandlers.ofString());
        } catch (IOException | InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    private static boolean listening() {
        try {
            return metadata().statusCode() == 200;
        } catch (AssertionError notYet) {
            return false;
        }
    }

    private static HttpResponse<String> metadata() {
        return send(HttpRequest.newBuilder(SERVER.resolve("/.well-known/oauth-protected-resource/mcp")));
    }

    /** A user's access token from the dev realm, through {@code client}'s password grant. */
    static String token(String client, String username) {
        String form = "grant_type=password&client_id=" + client + "&username=" + username + "&password="
                + URLEncoder.encode(PASSWORD, StandardCharsets.UTF_8);
        var response = send(HttpRequest.newBuilder(URI.create(REALM + "/protocol/openid-connect/token"))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form)));
        assertEquals(200, response.statusCode(), response.body());
        return new JsonObject(response.body()).getString("access_token");
    }

    private static McpStreamableTestClient connect(String username, String protocolVersion) {
        return McpAssured.newStreamableClient()
                .setBaseUri(SERVER)
                .setProtocolVersion(McpProtocolVersion.from(protocolVersion))
                .setBearerToken(token("mcp-test", username))
                .build()
                .connect();
    }

    private static ToolResponse call(McpStreamableTestClient client, String tool, Map<String, Object> args) {
        var response = new AtomicReference<ToolResponse>();
        client.when().toolsCall(tool, args, response::set).thenAssertResults();
        return response.get();
    }

    private static JsonObject ok(McpStreamableTestClient client, String tool, Map<String, Object> args) {
        ToolResponse response = call(client, tool, args);
        assertFalse(
                response.isError(),
                () -> tool + ": " + response.firstContent().asText().text());
        return (JsonObject) response.structuredContent();
    }

    private static List<String> names(JsonArray items, String field) {
        return items.stream()
                .map(item -> {
                    JsonObject object = (JsonObject) item;
                    return object.containsKey("user")
                            ? object.getJsonObject("user").getString(field)
                            : object.getString(field);
                })
                .toList();
    }

    @ParameterizedTest
    @ValueSource(strings = {"2025-11-25", "2026-07-28"})
    void eachUserActsAsThemselfThroughEveryTool(String protocolVersion) {
        try (var reader = connect("mcp.reader", protocolVersion);
                var self = connect("mcp.self", protocolVersion)) {
            assertEquals("mcp.reader", ok(reader, "whoami", Map.of()).getString("name"));
            assertEquals("mcp.self", ok(self, "whoami", Map.of()).getString("name"));

            assertEquals(
                    List.of("ldap.badcreds", "ldap.down", "ldap.duplicate", "ldap.healthy", "ldap.mapping"),
                    names(ok(reader, "find_user", Map.of("query", "ldap")).getJsonArray("users"), "name"));
            assertEquals(
                    new JsonArray(),
                    ok(self, "find_user", Map.of("query", "ldap")).getJsonArray("users"));

            assertEquals(
                    List.of("ldap.badcreds", "ldap.down", "ldap.duplicate", "ldap.mapping"),
                    names(
                            ok(reader, "list_provisioning_errors", Map.of("days", 90))
                                    .getJsonArray("users"),
                            "name"));
            assertEquals(
                    new JsonArray(),
                    ok(self, "list_provisioning_errors", Map.of("days", 90)).getJsonArray("users"));

            for (String tool : List.of("get_user_access", "list_user_accounts", "explain_provisioning_failure")) {
                ok(reader, tool, Map.of("userOid", HEALTHY));
                ToolResponse refused = call(self, tool, Map.of("userOid", HEALTHY));
                assertTrue(refused.isError(), tool);
                assertTrue(refused.firstContent().asText().text().contains("HTTP 403"), tool);
                ok(self, tool, Map.of("userOid", SELF));
            }
            assertEquals(
                    "ldap-main",
                    ok(self, "list_user_accounts", Map.of("userOid", SELF))
                            .getJsonArray("accounts")
                            .getJsonObject(0)
                            .getString("resourceName"));
        }
    }

    @Test
    void tokensForOtherApplicationsAndMissingTokensAre401() {
        var initialize = HttpRequest.newBuilder(SERVER.resolve("/mcp"))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}"));

        var anonymous = send(initialize.copy());
        assertEquals(401, anonymous.statusCode());
        assertTrue(
                anonymous
                        .headers()
                        .firstValue("WWW-Authenticate")
                        .orElse("")
                        .contains("resource_metadata=\"" + SERVER + "/.well-known/oauth-protected-resource/mcp\""),
                anonymous.headers().map().toString());

        // The same user, but a token Keycloak issued to another client: midPoint would take it, this server must not.
        var foreign = send(initialize.copy().header("Authorization", "Bearer " + token("other-app", "mcp.reader")));
        assertEquals(401, foreign.statusCode());
    }

    @Test
    void theMetadataNamesThisServerAndTheRealm() {
        var body = new JsonObject(metadata().body());

        assertEquals(PUBLIC_URL, body.getString("resource"));
        assertEquals(new JsonArray().add(REALM), body.getJsonArray("authorization_servers"));
    }

    /**
     * No token, client secret or seeded secret gets into a result or the server's log, also when midPoint refuses the
     * exchanged token of a user it doesn't know ({@code kc.only} exists in Keycloak only).
     */
    @Test
    void noTokenOrSecretLeaves() throws Exception {
        List<String> output = new ArrayList<>();
        try (var unknown = connect("kc.only", "2025-11-25")) {
            ToolResponse refused = call(unknown, "whoami", Map.of());
            assertTrue(refused.isError());
            String text = refused.firstContent().asText().text();
            assertTrue(text.contains("HTTP 401") && text.contains("OIDC module"), text);
            output.add(text);
        }
        try (var reader = connect("mcp.reader", "2025-11-25")) {
            for (var response : List.of(
                    call(reader, "whoami", Map.of()),
                    call(reader, "list_provisioning_errors", Map.of("days", 90)),
                    call(reader, "explain_provisioning_failure", Map.of("userOid", P + "110")))) {
                output.add(String.valueOf(response.structuredContent()));
                response.content()
                        .forEach(content -> output.add(content.asText().text()));
            }
        }
        output.add(Files.readString(log.toPath()));
        String everything = String.join("\n", output);

        assertTrue(everything.contains("invalidCredentials"), "the calls reached the failure data");
        assertTrue(everything.contains("tool=explain_provisioning_failure user=mcp.reader"), "the log was read");
        assertTrue(everything.contains("tool=whoami user=kc.only target=- outcome=midpoint-unauthorized"), "kc.only");
        // Every JWT starts with a base64url JSON header, "eyJ".
        assertFalse(everything.contains("eyJ"), "a token got out");
        for (String marker : SecretLeakTest.MARKERS) {
            assertFalse(everything.contains(marker), "a cleartext secret got out");
        }
    }
}
