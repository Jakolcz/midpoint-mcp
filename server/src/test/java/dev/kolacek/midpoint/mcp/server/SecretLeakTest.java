package dev.kolacek.midpoint.mcp.server;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.kolacek.midpoint.mcp.client.FakeMidpoint;
import io.quarkiverse.mcp.server.ToolResponse;
import io.quarkiverse.mcp.server.test.McpAssured;
import io.quarkus.test.common.WithTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.jboss.logmanager.ExtLogRecord;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Plan 0003, D5: no secret midPoint holds reaches a tool result, a tool error or a log line. Every midPoint tool is
 * called for every seeded user, against fixtures that carry the encrypted forms of the seeded secrets: user passwords,
 * a security answer, cached account passwords, pending deltas and resource bind passwords. The real-midPoint variant,
 * which also checks the cleartext markers, is in the {@code *MidpointIT} tests.
 */
@QuarkusTest
@WithTestResource(FakeMidpointResource.class)
class SecretLeakTest {

    /** The cleartext secrets seeded in dev/ (Mkr.*) and the password this server logs in with. */
    static final List<String> MARKERS = List.of(
            "Mkr.",
            "Mkr.Bind.Main1",
            "Mkr.Bind.Bad1",
            "Mkr.Pw.Ok1",
            "Mkr.Pw.Dup1",
            "Mkr.Pw.Map1",
            "Mkr.Pw.Bad1",
            "Mkr.Pw.Dn1",
            "Mkr.Answer.1",
            FakeMidpointResource.PASSWORD);

    // Key names of midPoint's protected values; none belongs in any output.
    private static final List<String> PROTECTED_KEYS =
            List.of("encryptedData", "cipherValue", "hashedData", "digestValue", "clearValue");

    // Values of these keys in the responses are encrypted secrets or the keys' names.
    private static final Set<String> SECRET_FIELDS = Set.of("cipherValue", "digestValue", "clearValue", "keyName");

    private static final List<String> FIXTURES = List.of(
            "self.json",
            "search-users-failures.json",
            "user-healthy.json",
            "user-duplicate.json",
            "user-mapping.json",
            "user-badcreds.json",
            "user-down.json",
            "user-mcp-self.json",
            "shadow-healthy.json",
            "shadow-badcreds.json",
            "shadow-down.json",
            "shadow-mcp-self.json",
            "resource-main.json",
            "resource-badcreds.json",
            "resource-down.json");

    @ParameterizedTest
    @ValueSource(strings = {"4.8", "4.10", "4.11"})
    void noToolLetsASecretOut(String midpointVersion) {
        FakeMidpoint midpoint = FakeMidpointResource.midpoint;
        ProvisioningToolsTest.serve(midpoint, midpointVersion);
        midpoint.respondWithFixture("self", midpointVersion, "self.json");

        List<String> output = new ArrayList<>();
        List<String> logs = logLinesOf(() -> callEveryTool(McpAssured.newStreamableClient(), output));

        assertNoMidpointSecret(String.join("\n", output) + "\n" + String.join("\n", logs), logs, midpointVersion);
    }

    /** Calls every midPoint tool for every seeded user and resource; each call must succeed. Collects all output. */
    static void callEveryTool(McpAssured.McpStreamableTestClient.Builder builder, List<String> output) {
        try (var client = builder.build().connect()) {
            var calls = client.when();
            Consumer<ToolResponse> collect = response -> {
                // A tool that fails exercises none of its output.
                assertFalse(
                        response.isError(),
                        () -> response.firstContent().asText().text());
                output.add(String.valueOf(response.structuredContent()));
                response.content()
                        .forEach(content -> output.add(content.asText().text()));
            };
            calls.toolsCall("whoami", Map.of(), collect);
            // users/search answers with the failure users, full records included.
            calls.toolsCall("find_user", Map.of("query", "ldap"), collect);
            calls.toolsCall("list_provisioning_errors", Map.of("days", 90), collect);
            for (String user : ProvisioningToolsTest.USERS.values()) {
                for (String tool : List.of("get_user_access", "list_user_accounts", "explain_provisioning_failure")) {
                    calls.toolsCall(tool, Map.of("userOid", user), collect);
                }
            }
            for (String resource : ProvisioningToolsTest.RESOURCES.values()) {
                calls.toolsCall(
                        "explain_provisioning_failure",
                        Map.of("userOid", ProvisioningToolsTest.USERS.get("badcreds"), "resourceOid", resource),
                        collect);
            }
            calls.thenAssertResults();
        }
    }

    /** Checks that none of midPoint's secrets in the fixtures of {@code midpointVersion} is in {@code everything}. */
    static void assertNoMidpointSecret(String everything, List<String> logs, String midpointVersion) {
        // The calls worked and reached the data the secrets sit next to.
        assertTrue(everything.contains("ldap.badcreds") && everything.contains("invalidCredentials"), everything);
        assertTrue(logs.stream().anyMatch(line -> line.contains("tool=explain_provisioning_failure")), "audit lines");

        List<String> secrets = secretsIn(midpointVersion);
        assertTrue(secrets.size() >= 18, secrets.size() + " encrypted values in the fixtures");
        for (String secret : secrets) {
            assertFalse(everything.contains(secret), "an encrypted value from midPoint's responses got out");
        }
        for (String key : PROTECTED_KEYS) {
            assertFalse(everything.contains(key), key + " got out");
        }
        for (String marker : MARKERS) {
            assertFalse(everything.contains(marker), "a cleartext secret got out");
        }
    }

    private static List<String> secretsIn(String midpointVersion) {
        List<String> secrets = new ArrayList<>();
        for (String fixture : FIXTURES) {
            collect(new JsonObject(new String(FakeMidpoint.fixture(midpointVersion, fixture), UTF_8)), secrets);
        }
        return secrets;
    }

    private static void collect(Object node, List<String> secrets) {
        if (node instanceof JsonObject object) {
            object.forEach(entry -> {
                if (SECRET_FIELDS.contains(entry.getKey()) && entry.getValue() instanceof String value) {
                    secrets.add(value);
                }
                collect(entry.getValue(), secrets);
            });
        } else if (node instanceof JsonArray array) {
            array.forEach(item -> collect(item, secrets));
        }
    }

    /** Every log record any logger writes while {@code calls} runs, with stack traces. */
    static List<String> logLinesOf(Runnable calls) {
        List<String> lines = new ArrayList<>();
        Handler capture = new Handler() {
            @Override
            public void publish(LogRecord record) {
                String line = record instanceof ExtLogRecord ext ? ext.getFormattedMessage() : record.getMessage();
                if (record.getThrown() != null) {
                    StringWriter trace = new StringWriter();
                    record.getThrown().printStackTrace(new PrintWriter(trace));
                    line += "\n" + trace;
                }
                lines.add(line);
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        };
        Logger root = Logger.getLogger("");
        root.addHandler(capture);
        try {
            calls.run();
        } finally {
            root.removeHandler(capture);
        }
        return lines;
    }
}
