package dev.kolacek.midpoint.mcp.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkiverse.mcp.server.ToolResponse;
import io.quarkiverse.mcp.server.test.McpAssured;
import io.quarkiverse.mcp.server.test.McpAssured.McpStdioTestClient;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * The provisioning tools against a real midPoint started from dev/compose.yaml and seeded with dev/seed-failures.sh,
 * through the packaged jar over stdio. Run with {@code ./mvnw verify -Pmidpoint-it}; {@code MIDPOINT_IT_URL} defaults
 * to the compose URL.
 */
class ProvisioningToolsMidpointIT {

    private static final String URL =
            Objects.requireNonNullElse(System.getenv("MIDPOINT_IT_URL"), "http://localhost:8080/midpoint");
    // Public dev-only password of the seeded test users (dev/midpoint/post-initial-objects/020-users.xml).
    private static final String PASSWORD = "McpDev.2026";
    private static final String P = "7d3c6e2a-4b1f-4c8e-9a10-000000000";
    private static final Map<String, String> USERS = Map.of(
            "healthy", P + "107",
            "duplicate", P + "108",
            "mapping", P + "109",
            "badcreds", P + "110",
            "down", P + "111",
            "mcp-self", P + "102");

    private static McpStdioTestClient reader;
    private static McpStdioTestClient selfOnly;

    @BeforeAll
    static void start() {
        reader = connect("mcp.reader");
        selfOnly = connect("mcp.self");
    }

    @AfterAll
    static void stop() {
        // Null if start() failed part-way; an NPE here would hide that failure.
        if (reader != null) {
            reader.close();
        }
        if (selfOnly != null) {
            selfOnly.close();
        }
    }

    private static McpStdioTestClient connect(String username) {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        return McpAssured.newStdioClient()
                .setCommand(java, "-jar", "target/quarkus-app/quarkus-run.jar")
                .setEnvironment(
                        Map.of("MIDPOINT_URL", URL, "MIDPOINT_USERNAME", username, "MIDPOINT_PASSWORD", PASSWORD))
                .build()
                .connect();
    }

    private static ToolResponse call(McpStdioTestClient client, String tool, Map<String, Object> args) {
        var response = new AtomicReference<ToolResponse>();
        client.when().toolsCall(tool, args, response::set).thenAssertResults();
        return response.get();
    }

    private static JsonObject ok(McpStdioTestClient client, String tool, Map<String, Object> args) {
        ToolResponse response = call(client, tool, args);
        assertFalse(
                response.isError(),
                () -> tool + ": " + response.firstContent().asText().text());
        return (JsonObject) response.structuredContent();
    }

    private static List<String> names(JsonArray users) {
        return users.stream()
                .map(u -> ((JsonObject) u).getJsonObject("user").getString("name"))
                .toList();
    }

    @ParameterizedTest
    @CsvSource({
        "duplicate, account_already_exists, ldap-main",
        "badcreds, credentials_rejected, ldap-badcreds",
        "down, target_unreachable, ldap-down",
        "mapping, mapping_error, "
    })
    void eachSeededFailureGetsItsCategory(String user, String category, String resourceName) {
        JsonArray findings = ok(reader, "explain_provisioning_failure", Map.of("userOid", USERS.get(user)))
                .getJsonArray("findings");

        assertEquals(1, findings.size(), findings::encode);
        assertEquals(category, findings.getJsonObject(0).getString("category"));
        assertEquals(resourceName, findings.getJsonObject(0).getString("resourceName"));
    }

    @Test
    void theHealthyUserHasAnAccountAndNoFindings() {
        String healthy = USERS.get("healthy");
        assertEquals(
                new JsonArray(),
                ok(reader, "explain_provisioning_failure", Map.of("userOid", healthy))
                        .getJsonArray("findings"));
        JsonObject account = ok(reader, "list_user_accounts", Map.of("userOid", healthy))
                .getJsonArray("accounts")
                .getJsonObject(0);
        assertEquals("uid=ldap.healthy,ou=users,dc=example,dc=com", account.getString("name"));
        assertTrue(account.getBoolean("exists"));
        assertEquals("live", account.getString("lifecycleState"));
        JsonObject role = ok(reader, "get_user_access", Map.of("userOid", healthy))
                .getJsonArray("access")
                .getJsonObject(0);
        assertEquals("ldap-account", role.getString("name"));
        assertTrue(role.getBoolean("effective"));
    }

    @Test
    void anAccountWaitingForARetryIsShownAsSuch() {
        JsonObject account = ok(reader, "list_user_accounts", Map.of("userOid", USERS.get("down")))
                .getJsonArray("accounts")
                .getJsonObject(0);

        assertFalse(account.getBoolean("exists"));
        assertEquals("ldap-down", account.getString("resourceName"));
        assertEquals(
                "retry",
                account.getJsonArray("pendingOperations").getJsonObject(0).getString("type"));
    }

    @Test
    void listProvisioningErrorsFindsTheSeededFailures() {
        JsonObject result = ok(reader, "list_provisioning_errors", Map.of("days", 90));

        assertEquals(
                List.of("ldap.badcreds", "ldap.down", "ldap.duplicate", "ldap.mapping"),
                names(result.getJsonArray("users")));
    }

    @Test
    void midpointAuthorizationsLimitWhatTheSelfOnlyUserSees() {
        ToolResponse other = call(selfOnly, "explain_provisioning_failure", Map.of("userOid", USERS.get("badcreds")));
        assertTrue(other.isError());
        assertTrue(other.firstContent().asText().text().contains("HTTP 403"));

        assertEquals(
                new JsonArray(),
                ok(selfOnly, "list_provisioning_errors", Map.of("days", 90)).getJsonArray("users"));

        // Its own account and the resource's state (an item-limited read) are visible.
        JsonObject accounts = ok(selfOnly, "list_user_accounts", Map.of("userOid", USERS.get("mcp-self")));
        assertEquals(1, accounts.getJsonArray("accounts").size());
        assertEquals(
                "ldap-main", accounts.getJsonArray("accounts").getJsonObject(0).getString("resourceName"));
        assertEquals(
                new JsonArray(),
                ok(selfOnly, "explain_provisioning_failure", Map.of("userOid", USERS.get("mcp-self")))
                        .getJsonArray("findings"));
    }

    /** D5 against real data: the seeded cleartext markers, encrypted values and their keys never get out. */
    @Test
    void noSecretLeavesThroughAnyToolOrTheLog() throws InterruptedException {
        List<String> output = new ArrayList<>();
        // The clients are shared with the other tests: count only the audit lines of this test's calls.
        long readerBaseline = audited(reader);
        long selfBaseline = audited(selfOnly);
        int calls = 0;
        for (McpStdioTestClient client : List.of(reader, selfOnly)) {
            List<ToolResponse> responses = new ArrayList<>();
            responses.add(call(client, "whoami", Map.of()));
            responses.add(call(client, "find_user", Map.of("query", "ldap")));
            responses.add(call(client, "list_provisioning_errors", Map.of("days", 90)));
            for (String user : USERS.values()) {
                for (String tool : List.of("get_user_access", "list_user_accounts", "explain_provisioning_failure")) {
                    responses.add(call(client, tool, Map.of("userOid", user)));
                }
            }
            for (ToolResponse response : responses) {
                output.add(String.valueOf(response.structuredContent()));
                response.content()
                        .forEach(content -> output.add(content.asText().text()));
            }
            calls = responses.size();
        }
        // stderr is read on another thread: wait until each process has logged at least this test's calls.
        output.addAll(logOnceAudited(reader, readerBaseline + calls));
        output.addAll(logOnceAudited(selfOnly, selfBaseline + calls));
        String everything = String.join("\n", output);

        assertTrue(everything.contains("invalidCredentials"), "the calls reached the failure data");
        assertTrue(everything.contains("tool=explain_provisioning_failure"), "the log was read");
        for (String marker : SecretLeakTest.MARKERS) {
            assertFalse(everything.contains(marker), "a cleartext secret got out");
        }
        for (String key : List.of("encryptedData", "cipherValue", "hashedData", "digestValue", "clearValue")) {
            assertFalse(everything.contains(key), key + " got out");
        }
    }

    private static long audited(McpStdioTestClient client) {
        return client.stderrLines().stream()
                .filter(l -> l.contains(" outcome="))
                .count();
    }

    private static List<String> logOnceAudited(McpStdioTestClient client, long lines) throws InterruptedException {
        long deadline = System.nanoTime() + 10_000_000_000L;
        while (audited(client) < lines && System.nanoTime() < deadline) {
            Thread.sleep(100);
        }
        return client.stderrLines();
    }
}
