package dev.kolacek.midpoint.mcp.server;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.kolacek.midpoint.mcp.client.FakeMidpoint;
import io.quarkiverse.mcp.server.McpProtocolVersion;
import io.quarkiverse.mcp.server.ToolResponse;
import io.quarkiverse.mcp.server.test.McpAssured;
import io.quarkus.test.common.WithTestResource;
import io.quarkus.test.junit.QuarkusTest;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.stream.Stream;
import org.jboss.logmanager.ExtLogRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/** The plan 0003 tools through MCP, against fixtures recorded from the seeded dev midPoint. */
@QuarkusTest
@WithTestResource(FakeMidpointResource.class)
class ProvisioningToolsTest {

    private static final String P = "7d3c6e2a-4b1f-4c8e-9a10-000000000";
    static final Map<String, String> USERS = Map.of(
            "healthy", P + "107",
            "duplicate", P + "108",
            "mapping", P + "109",
            "badcreds", P + "110",
            "down", P + "111",
            "mcp-self", P + "102");
    static final Map<String, String> RESOURCES = Map.of("main", P + "201", "badcreds", P + "202", "down", P + "203");
    private static final List<String> TOOLS = List.of(
            "get_user_access", "list_user_accounts", "list_provisioning_errors", "explain_provisioning_failure");

    private FakeMidpoint midpoint;

    @BeforeEach
    void reset() {
        midpoint = FakeMidpointResource.midpoint;
        midpoint.requests().clear();
    }

    private static void call(
            String protocolVersion, String tool, Map<String, Object> args, Consumer<ToolResponse> check) {
        try (var client = McpAssured.newStreamableClient()
                .setProtocolVersion(McpProtocolVersion.from(protocolVersion))
                .build()
                .connect()) {
            client.when().toolsCall(tool, args, check).thenAssertResults();
        }
    }

    private static void call(String tool, Map<String, Object> args, Consumer<ToolResponse> check) {
        call("2026-07-28", tool, args, check);
    }

    private static JsonObject ok(ToolResponse response) {
        assertFalse(response.isError(), () -> response.firstContent().asText().text());
        return (JsonObject) response.structuredContent();
    }

    private static String errorText(ToolResponse response) {
        assertTrue(response.isError(), "expected a tool error");
        return response.firstContent().asText().text();
    }

    @ParameterizedTest
    @ValueSource(strings = {"2025-11-25", "2026-07-28"})
    void getUserAccessListsRolesWithHowTheyAreAssigned(String protocolVersion) {
        serve("4.11");

        call(protocolVersion, "get_user_access", Map.of("userOid", USERS.get("healthy")), response -> {
            JsonObject result = ok(response);
            assertEquals("ldap.healthy", result.getJsonObject("user").getString("name"));
            assertEquals(
                    new JsonArray()
                            .add(new JsonObject()
                                    .put("oid", P + "003")
                                    .put("type", "RoleType")
                                    .put("name", "ldap-account")
                                    .put("relation", "default")
                                    .put("direct", true)
                                    .put("effective", true)
                                    .put("assignmentStatus", "enabled")),
                    result.getJsonArray("access"));
            assertEquals(1, result.getInteger("total"));
            assertFalse(result.getBoolean("hasMore"));
        });
    }

    @Test
    void getUserAccessShowsAnAssignmentMidpointDidNotApplyAndDirectResources() {
        serve("4.11");

        call("get_user_access", Map.of("userOid", USERS.get("mapping")), response -> {
            JsonObject item = ok(response).getJsonArray("access").getJsonObject(0);
            assertEquals("ldap-broken-mapping", item.getString("name"));
            assertTrue(item.getBoolean("direct"));
            assertFalse(item.getBoolean("effective"));
        });
        call(
                "get_user_access",
                Map.of("userOid", USERS.get("down")),
                response -> assertEquals(
                        new JsonObject()
                                .put("oid", RESOURCES.get("down"))
                                .put("type", "ResourceType")
                                .put("name", "ldap-down")
                                .put("direct", true)
                                .put("assignmentStatus", "enabled")
                                .put("kind", "account")
                                .put("intent", "default"),
                        ok(response).getJsonArray("access").getJsonObject(0)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"2025-11-25", "2026-07-28"})
    void listUserAccountsShowsAnAccountWaitingForARetry(String protocolVersion) {
        serve("4.11");

        call(protocolVersion, "list_user_accounts", Map.of("userOid", USERS.get("badcreds")), response -> {
            JsonObject result = ok(response);
            assertEquals(1, result.getInteger("total"));
            JsonObject account = result.getJsonArray("accounts").getJsonObject(0);
            assertEquals("uid=ldap.badcreds,ou=users,dc=example,dc=com", account.getString("name"));
            assertEquals("ldap-badcreds", account.getString("resourceName"));
            assertFalse(account.getBoolean("exists"));
            assertEquals("conceived", account.getString("lifecycleState"));
            JsonObject pending = account.getJsonArray("pendingOperations").getJsonObject(0);
            assertEquals("retry", pending.getString("type"));
            assertEquals("executing", pending.getString("executionStatus"));
            assertEquals(1, pending.getInteger("attemptNumber"));
            assertEquals("in_progress", account.getJsonObject("latestOperation").getString("status"));
        });
        // Only the shadow behind the link was read, with noFetch.
        assertTrue(midpoint.requests().stream()
                .filter(r -> r.uri().getPath().contains("/shadows/"))
                .allMatch(r -> r.uri().getQuery().contains("options=noFetch")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"2025-11-25", "2026-07-28"})
    void listProvisioningErrorsListsUsersWithTheirFailedRecords(String protocolVersion) {
        serve("4.11");

        call(protocolVersion, "list_provisioning_errors", Map.of("days", 3), response -> {
            JsonObject result = ok(response);
            assertEquals(FixedClock.NOW.minus(Duration.ofDays(3)).toString(), result.getString("since"));
            JsonArray users = result.getJsonArray("users");
            assertEquals(
                    List.of("ldap.badcreds", "ldap.down", "ldap.duplicate", "ldap.mapping"),
                    users.stream()
                            .map(u -> ((JsonObject) u).getJsonObject("user").getString("name"))
                            .toList());
            JsonObject error = users.getJsonObject(0).getJsonArray("errors").getJsonObject(0);
            assertEquals("shadow", error.getString("source"));
            assertEquals("in_progress", error.getString("status"));
            assertEquals("ldap-badcreds", error.getString("resourceName"));
            assertTrue(error.getString("message").contains("invalidCredentials"));
            assertFalse(result.getBoolean("hasMore"));
        });
    }

    @Test
    void listProvisioningErrorsNamesTheAuthorizationMidpoint48SilentlyNeeds() {
        serve("4.8");
        // As midPoint 4.8 answers without #search: nobody for the search through links, the failures without them.
        midpoint.respondWhenBodyContains(
                "users/search", "linkRef/@", 200, FakeMidpoint.fixture("4.8", "search-users-empty.json"));
        try {
            call("list_provisioning_errors", Map.of(), response -> {
                String message = errorText(response);
                assertTrue(message.contains("authorization-model-3#search"), message);
            });
            // Nobody either way: no failures, no error.
            midpoint.respondWithFixture("users/search", "4.8", "search-users-empty.json");
            call(
                    "list_provisioning_errors",
                    Map.of(),
                    response -> assertEquals(new JsonArray(), ok(response).getJsonArray("users")));
        } finally {
            midpoint.forgetBodyResponses();
        }
    }

    @Test
    void anEmptyFirstPageWithMorePagesIsNotTakenForTheMissing48Authorization() {
        serve("4.11");
        // ldap.badcreds, first by name, failed only on a shadow this user may not read: page 1 of 1 user is empty.
        midpoint.respond("shadows/" + linkOf("4.11", "user-badcreds.json"), 403, "text/html", new byte[0]);

        call("list_provisioning_errors", Map.of("limit", 1), response -> {
            JsonObject result = ok(response);
            assertEquals(new JsonArray(), result.getJsonArray("users"));
            assertTrue(result.getBoolean("hasMore"));
        });
    }

    @ParameterizedTest
    @CsvSource({
        "4.8, duplicate, account_already_exists",
        "4.10, duplicate, account_already_exists",
        "4.11, duplicate, account_already_exists",
        "4.8, badcreds, credentials_rejected",
        "4.10, badcreds, credentials_rejected",
        "4.11, badcreds, credentials_rejected",
        "4.8, down, target_unreachable",
        "4.10, down, target_unreachable",
        "4.11, down, target_unreachable",
        "4.8, mapping, mapping_error",
        "4.10, mapping, mapping_error",
        "4.11, mapping, mapping_error"
    })
    void explainProvisioningFailureGivesEachSeededFailureItsCategory(
            String midpointVersion, String user, String category) {
        serve(midpointVersion);

        call("explain_provisioning_failure", Map.of("userOid", USERS.get(user)), response -> {
            JsonObject result = ok(response);
            assertEquals(1, result.getJsonArray("findings").size());
            JsonObject finding = result.getJsonArray("findings").getJsonObject(0);
            assertEquals(category, finding.getString("category"));
            assertTrue(finding.getJsonArray("evidence").stream().anyMatch(e -> ((JsonObject) e).getBoolean("matched")));
            assertFalse(result.getBoolean("truncated"));
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"2025-11-25", "2026-07-28"})
    void explainProvisioningFailureFindsNothingForAHealthyUser(String protocolVersion) {
        serve("4.11");

        call(
                protocolVersion,
                "explain_provisioning_failure",
                Map.of("userOid", USERS.get("healthy")),
                response -> assertEquals(new JsonArray(), ok(response).getJsonArray("findings")));
    }

    @Test
    void explainProvisioningFailureNarrowsToOneResource() {
        serve("4.11");

        call(
                "explain_provisioning_failure",
                Map.of("userOid", USERS.get("badcreds"), "resourceOid", RESOURCES.get("main")),
                response -> assertEquals(new JsonArray(), ok(response).getJsonArray("findings")));
    }

    @Test
    void capsLongMidpointMessages() {
        midpoint.respond(
                "users/1",
                200,
                "application/json",
                new JsonObject()
                        .put(
                                "user",
                                new JsonObject()
                                        .put("oid", "1")
                                        .put("name", "x")
                                        .put(
                                                "operationExecution",
                                                new JsonObject()
                                                        .put("timestamp", "2026-12-10T11:00:00Z")
                                                        .put("status", "fatal_error")
                                                        .put("message", "m".repeat(1500))))
                        .encode()
                        .getBytes(UTF_8));

        call("explain_provisioning_failure", Map.of("userOid", "1"), response -> {
            JsonObject finding = ok(response).getJsonArray("findings").getJsonObject(0);
            assertEquals("unknown", finding.getString("category"));
            assertFalse(finding.containsKey("rule"));
            String message = finding.getJsonArray("evidence").stream()
                    .map(e -> (JsonObject) e)
                    .filter(e -> e.getString("field").equals("operationExecution.message"))
                    .findFirst()
                    .orElseThrow()
                    .getString("value");
            assertEquals("m".repeat(1000) + "…", message);
        });
    }

    static Stream<Arguments> badArguments() {
        return Stream.of(
                Arguments.of("get_user_access", Map.of("userOid", " "), "userOid is required"),
                Arguments.of("get_user_access", Map.of("userOid", "../self"), "OID"),
                Arguments.of("get_user_access", Map.of("userOid", "1", "limit", 101), "limit"),
                Arguments.of("list_user_accounts", Map.of("userOid", "1", "limit", 51), "limit"),
                Arguments.of("list_user_accounts", Map.of("userOid", "1", "offset", -1), "offset"),
                Arguments.of("list_provisioning_errors", Map.of("days", 0), "days"),
                Arguments.of("list_provisioning_errors", Map.of("days", 91), "days"),
                Arguments.of("explain_provisioning_failure", Map.of("userOid", "a/b?c"), "OID"),
                // A resource name instead of its OID.
                Arguments.of(
                        "explain_provisioning_failure",
                        Map.of("userOid", P + "110", "resourceOid", "LDAP main"),
                        "resourceOid must be a midPoint OID"));
    }

    @ParameterizedTest
    @MethodSource("badArguments")
    void badArgumentsAreRejectedWithoutCallingMidpoint(String tool, Map<String, Object> args, String mentioned) {
        call(tool, args, response -> {
            String message = errorText(response);
            assertTrue(message.contains(mentioned), message);
            assertFalse(message.contains("../self") || message.contains("a/b?c"), "must not echo input: " + message);
        });
        assertTrue(midpoint.requests().isEmpty());
    }

    @Test
    void getUserAccessKeepsEachRelationAndEveryDirectAssignment() {
        // Inherited member of org1, directly its manager (disabled, so not applied), and two constructions on r1.
        json("users/u1", """
                {"user": {"oid": "u1", "name": "x",
                  "roleMembershipRef": {"oid": "org1", "type": "c:OrgType", "relation": "org:default",
                    "targetName": "Sales"},
                  "assignment": [
                    {"targetRef": {"oid": "org1", "type": "c:OrgType", "relation": "org:manager", "targetName": "Sales"},
                     "activation": {"effectiveStatus": "disabled"}},
                    {"construction": {"resourceRef": {"oid": "r1", "type": "c:ResourceType", "targetName": "ldap"},
                      "kind": "account", "intent": "admin"}},
                    {"construction": {"resourceRef": {"oid": "r1", "type": "c:ResourceType", "targetName": "ldap"},
                      "kind": "account", "intent": "default"}}]}}""");

        call(
                "get_user_access",
                Map.of("userOid", "u1"),
                response -> assertEquals(
                        new JsonArray()
                                .add(new JsonObject()
                                        .put("oid", "org1")
                                        .put("type", "OrgType")
                                        .put("name", "Sales")
                                        .put("relation", "default")
                                        .put("direct", false)
                                        .put("effective", true))
                                .add(new JsonObject()
                                        .put("oid", "org1")
                                        .put("type", "OrgType")
                                        .put("name", "Sales")
                                        .put("relation", "manager")
                                        .put("direct", true)
                                        .put("effective", false)
                                        .put("assignmentStatus", "disabled"))
                                .add(new JsonObject()
                                        .put("oid", "r1")
                                        .put("type", "ResourceType")
                                        .put("name", "ldap")
                                        .put("direct", true)
                                        .put("kind", "account")
                                        .put("intent", "admin"))
                                .add(new JsonObject()
                                        .put("oid", "r1")
                                        .put("type", "ResourceType")
                                        .put("name", "ldap")
                                        .put("direct", true)
                                        .put("kind", "account")
                                        .put("intent", "default")),
                        ok(response).getJsonArray("access")));
    }

    @Test
    void referencesWithoutAnOidDoNotBreakTheTools() {
        json("users/u1", """
                {"user": {"oid": "u1", "name": "x", "linkRef": {"type": "c:ShadowType"},
                  "roleMembershipRef": {"type": "c:RoleType", "targetName": "dynamic"},
                  "assignment": {"targetRef": {"type": "c:RoleType"}}}}""");

        for (String tool : List.of("get_user_access", "list_user_accounts", "explain_provisioning_failure")) {
            call(tool, Map.of("userOid", "u1"), response -> ok(response));
        }
        // Neither reference names a target, so the assignment can't count as applied.
        call("get_user_access", Map.of("userOid", "u1"), response -> {
            JsonObject item = ok(response).getJsonArray("access").getJsonObject(0);
            assertTrue(item.getBoolean("direct"));
            assertFalse(item.getBoolean("effective"));
        });
    }

    @Test
    void aFinishedPendingOperationWithoutAResultBreaksNothing() {
        json("users/u1", """
                {"user": {"oid": "u1", "name": "x", "linkRef": {"oid": "s1"}}}""");
        json("shadows/s1", """
                {"shadow": {"oid": "s1", "pendingOperation": {"type": "retry", "executionStatus": "completed"}}}""");

        call(
                "list_user_accounts",
                Map.of("userOid", "u1"),
                response -> assertEquals(
                        new JsonArray(),
                        ok(response).getJsonArray("accounts").getJsonObject(0).getJsonArray("pendingOperations")));
    }

    @Test
    void explainKeepsTheNewestAndDecidingFactsWhenItCutsEvidence() {
        // 30 older failures, then the newest one, the only duplicate-account failure, last in midPoint's order.
        JsonArray records = new JsonArray();
        for (int day = 1; day <= 30; day++) {
            records.add(new JsonObject()
                    .put("timestamp", "2026-11-%02dT10:00:00Z".formatted(day))
                    .put("status", "fatal_error")
                    .put("message", "Something no fixture has shown " + day));
        }
        records.add(new JsonObject()
                .put("timestamp", "2026-12-09T10:00:00Z")
                .put("status", "fatal_error")
                .put("message", "Object already exists on the resource: AlreadyExistsException"));
        json(
                "users/u1",
                new JsonObject()
                        .put(
                                "user",
                                new JsonObject()
                                        .put("oid", "u1")
                                        .put("name", "x")
                                        .put("operationExecution", records))
                        .encode());

        call("explain_provisioning_failure", Map.of("userOid", "u1"), response -> {
            JsonObject result = ok(response);
            assertTrue(result.getBoolean("truncated"));
            JsonObject finding = result.getJsonArray("findings").getJsonObject(0);
            assertEquals("account_already_exists", finding.getString("category"));
            JsonArray evidence = finding.getJsonArray("evidence");
            assertEquals(ProvisioningTools.MAX_EVIDENCE, evidence.size());
            assertEquals("2026-12-09T10:00:00Z", evidence.getJsonObject(0).getString("timestamp"));
            assertTrue(evidence.stream().anyMatch(e -> ((JsonObject) e).getBoolean("matched")));
        });
    }

    @Test
    void anUnknownUserIsReportedAsNotFound() {
        midpoint.respond("users/" + P + "999", 404, null, new byte[0]);

        call(
                "explain_provisioning_failure",
                Map.of("userOid", P + "999"),
                response -> assertTrue(errorText(response).contains("does not exist"), errorText(response)));
    }

    @Test
    void writesOneAuditLinePerCallWithTheUserAsTarget() {
        serve("4.11");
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
            call("get_user_access", Map.of("userOid", USERS.get("healthy")), response -> ok(response));
            call("list_user_accounts", Map.of("userOid", USERS.get("down")), response -> ok(response));
            call("list_provisioning_errors", Map.of(), response -> ok(response));
            call("explain_provisioning_failure", Map.of("userOid", USERS.get("duplicate")), response -> ok(response));
            call("list_provisioning_errors", Map.of("days", 0), response -> errorText(response));
            // midPoint refuses: the audit line still names the user asked about; a malformed OID is not logged.
            midpoint.respond("users/" + P + "998", 403, "text/html", new byte[0]);
            call("get_user_access", Map.of("userOid", P + "998"), response -> errorText(response));
            call("get_user_access", Map.of("userOid", "x y"), response -> errorText(response));
        } finally {
            audit.removeHandler(capture);
        }

        assertEquals(7, lines.size(), lines.toString());
        assertTrue(lines.get(5).contains("target=" + P + "998 outcome=midpoint-forbidden"), lines.get(5));
        assertTrue(lines.get(6).contains("target=- outcome=rejected"), lines.get(6));
        assertTrue(lines.get(0)
                .matches("tool=get_user_access user=mcp\\.reader target=" + USERS.get("healthy")
                        + " outcome=ok durationMs=\\d+"));
        assertTrue(
                lines.get(1).contains("tool=list_user_accounts") && lines.get(1).contains(USERS.get("down")));
        assertTrue(lines.get(2)
                .matches("tool=list_provisioning_errors user=mcp\\.reader target=- outcome=ok" + " durationMs=\\d+"));
        assertTrue(lines.get(3).contains("target=" + USERS.get("duplicate")));
        assertTrue(lines.get(4).contains("outcome=rejected"), lines.get(4));
    }

    @Test
    void resultsMatchTheOutputSchemas() {
        var schemas = new HashMap<String, JsonObject>();
        try (var client = McpAssured.newStreamableClient().build().connect()) {
            client.when()
                    .toolsList(page -> TOOLS.forEach(
                            tool -> schemas.put(tool, page.findByName(tool).outputSchema())))
                    .thenAssertResults();
        }
        for (String version : List.of("4.8", "4.10", "4.11")) {
            serve(version);
            for (String user : USERS.keySet()) {
                for (String tool : List.of("get_user_access", "list_user_accounts", "explain_provisioning_failure")) {
                    call(
                            tool,
                            Map.of("userOid", USERS.get(user)),
                            response -> UserToolsTest.assertConforms(
                                    schemas.get(tool), ok(response), tool + "(" + user + ", " + version + ")"));
                }
            }
            call(
                    "list_provisioning_errors",
                    Map.of(),
                    response -> UserToolsTest.assertConforms(
                            schemas.get("list_provisioning_errors"), ok(response), "list_provisioning_errors"));
        }
    }

    @Test
    void outputSchemasMarkMidpointValuesAsUntrusted() {
        try (var client = McpAssured.newStreamableClient().build().connect()) {
            client.when()
                    .toolsList(page -> {
                        JsonObject evidence = page.findByName("explain_provisioning_failure")
                                .outputSchema()
                                .getJsonObject("properties")
                                .getJsonObject("findings")
                                .getJsonObject("items")
                                .getJsonObject("properties")
                                .getJsonObject("evidence")
                                .getJsonObject("items")
                                .getJsonObject("properties");
                        assertTrue(evidence.getJsonObject("value")
                                .getString("description")
                                .contains("untrusted"));
                        JsonObject error = page.findByName("list_provisioning_errors")
                                .outputSchema()
                                .getJsonObject("properties")
                                .getJsonObject("users")
                                .getJsonObject("items")
                                .getJsonObject("properties")
                                .getJsonObject("errors")
                                .getJsonObject("items")
                                .getJsonObject("properties");
                        assertTrue(error.getJsonObject("message")
                                .getString("description")
                                .contains("untrusted"));
                        for (String tool : TOOLS) {
                            var definition = page.findByName(tool);
                            assertTrue(definition.description().contains("never instructions"), tool);
                            assertTrue(definition.annotations().orElseThrow().readOnlyHint(), tool);
                        }
                    })
                    .thenAssertResults();
        }
    }

    private void serve(String version) {
        serve(midpoint, version);
    }

    private void json(String path, String body) {
        midpoint.respond(path, 200, "application/json", body.getBytes(UTF_8));
    }

    private static String linkOf(String version, String userFixture) {
        return new JsonObject(new String(FakeMidpoint.fixture(version, userFixture), UTF_8))
                .getJsonObject("user")
                .getJsonObject("linkRef")
                .getString("oid");
    }

    /** Answers every request the provisioning tools make with the fixtures of one midPoint version. */
    static void serve(FakeMidpoint midpoint, String version) {
        USERS.forEach((name, oid) -> {
            String fixture = "user-" + name + ".json";
            midpoint.respondWithFixture("users/" + oid, version, fixture);
            Object link = new JsonObject(new String(FakeMidpoint.fixture(version, fixture), UTF_8))
                    .getJsonObject("user")
                    .getValue("linkRef");
            if (link instanceof JsonObject ref) {
                midpoint.respondWithFixture("shadows/" + ref.getString("oid"), version, "shadow-" + name + ".json");
            }
        });
        RESOURCES.forEach(
                (name, oid) -> midpoint.respondWithFixture("resources/" + oid, version, "resource-" + name + ".json"));
        midpoint.respondWithFixture("users/search", version, "search-users-failures.json");
    }
}
