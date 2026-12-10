package dev.kolacek.midpoint.mcp.client;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The reads behind the provisioning tools, against fixtures recorded from the seeded dev midPoint (plan 0003). */
class MidpointClientProvisioningTest {

    private static final String P = "7d3c6e2a-4b1f-4c8e-9a10-000000000";
    private static final String HEALTHY = P + "107", DUPLICATE = P + "108", MAPPING = P + "109";
    private static final String BADCREDS = P + "110", DOWN = P + "111";
    private static final String MAIN_RESOURCE = P + "201", DOWN_RESOURCE = P + "203";

    private final FakeMidpoint midpoint = new FakeMidpoint();
    private final MidpointClient client =
            new MidpointClient(new MidpointConfig(midpoint.baseUrl(), "mcp.reader", "McpDev.2026", null));

    @AfterEach
    void close() {
        client.close();
        midpoint.close();
    }

    @ParameterizedTest
    @ValueSource(strings = {"4.8", "4.10", "4.11"})
    void userCarriesAssignmentsMembershipsAndLinksWithResolvedNames(String version) {
        midpoint.respondWithFixture("users/" + HEALTHY, version, "user-healthy.json");

        UserDetail user = client.user(HEALTHY);

        assertEquals("ldap.healthy", user.user().name());
        var role = new ObjectRef(P + "003", "RoleType", "default", "ldap-account");
        assertEquals(List.of(new Assignment(role, null, null, null, "enabled", null, null)), user.assignments());
        assertEquals(List.of(role), user.memberships());
        assertEquals(
                List.of(new ObjectRef(
                        linkOf(version, "user-healthy.json"),
                        "ShadowType",
                        "default",
                        "uid=ldap.healthy,ou=users,dc=example,dc=com")),
                user.links());
        // 4.8 also keeps success records; nothing failed for this user.
        assertTrue(user.operations().stream().allMatch(r -> r.status().equals("success")), user.operations()::toString);

        var request = midpoint.requests().getFirst();
        assertEquals("GET", request.method());
        assertEquals("/midpoint/ws/rest/users/" + HEALTHY, request.uri().getPath());
        assertEquals("options=resolveNames&exclude=credentials", request.uri().getQuery());
    }

    @ParameterizedTest
    @ValueSource(strings = {"4.8", "4.10", "4.11"})
    void userWithADirectConstructionNamesTheResource(String version) {
        midpoint.respondWithFixture("users/" + DOWN, version, "user-down.json");

        assertEquals(
                List.of(new Assignment(
                        null,
                        new ObjectRef(DOWN_RESOURCE, "ResourceType", "default", "ldap-down"),
                        "account",
                        "default",
                        "enabled",
                        null,
                        null)),
                client.user(DOWN).assignments());
    }

    @ParameterizedTest
    @ValueSource(strings = {"4.8", "4.10", "4.11"})
    void aDuplicateAccountIsRecordedOnTheUserWithTheAccountsName(String version) {
        midpoint.respondWithFixture("users/" + DUPLICATE, version, "user-duplicate.json");

        OperationRecord failed = onlyFailed(client.user(DUPLICATE).operations());

        assertEquals("simple", failed.recordType());
        assertEquals("fatal_error", failed.status());
        assertNotNull(failed.timestamp());
        assertNull(failed.taskOid());
        assertTrue(failed.message().startsWith("Object already exists on the resource (ldap-main"), failed.message());
        assertTrue(failed.message().contains("entryAlreadyExists"), failed.message());
        assertTrue(
                failed.changes()
                        .contains(new OperationRecord.Change(
                                null,
                                "uid=ldap.duplicate,ou=users,dc=example,dc=com",
                                MAIN_RESOURCE,
                                "ldap-main",
                                "account",
                                "default",
                                "fatal_error")),
                failed.changes()::toString);
    }

    @ParameterizedTest
    @ValueSource(strings = {"4.8", "4.10", "4.11"})
    void aBrokenMappingIsRecordedByTheRecomputeTask(String version) {
        midpoint.respondWithFixture("users/" + MAPPING, version, "user-mapping.json");

        UserDetail user = client.user(MAPPING);
        OperationRecord failed = onlyFailed(user.operations());

        assertEquals("complex", failed.recordType());
        assertEquals("fatal_error", failed.status());
        assertEquals(P + "301", failed.taskOid());
        assertTrue(failed.message().contains("mapping"), failed.message());
        assertTrue(failed.message().contains("ldap-broken-mapping"), failed.message());
        assertEquals(List.of(), failed.changes());
        // The recompute failed, so midPoint never derived the membership or an account.
        assertEquals(List.of(), user.memberships());
        assertEquals(List.of(), user.links());
    }

    @ParameterizedTest
    @CsvSource({
        "4.8, badcreds, 202, ldap-badcreds, invalidCredentials",
        "4.10, badcreds, 202, ldap-badcreds, invalidCredentials",
        "4.11, badcreds, 202, ldap-badcreds, invalidCredentials",
        "4.8, down, 203, ldap-down, Connection refused",
        "4.10, down, 203, ldap-down, Connection refused",
        "4.11, down, 203, ldap-down, Connection refused"
    })
    void aRetriedAddLeavesAConceivedShadowWithAPendingOperation(
            String version, String user, String resource, String resourceName, String error) {
        String oid = linkOf(version, "user-" + user + ".json");
        midpoint.respondWithFixture("shadows/" + oid, version, "shadow-" + user + ".json");

        Shadow shadow = client.shadow(oid);

        assertEquals(oid, shadow.oid());
        assertEquals("uid=ldap." + user + ",ou=users,dc=example,dc=com", shadow.name());
        assertEquals(new ObjectRef(P + resource, "ResourceType", "default", resourceName), shadow.resource());
        assertEquals("account", shadow.kind());
        assertEquals("default", shadow.intent());
        assertFalse(shadow.exists());
        assertFalse(shadow.dead());
        assertEquals("conceived", shadow.lifecycleState());
        assertEquals("linked", shadow.situation());
        var pending = shadow.pendingOperations().getFirst();
        assertEquals(1, shadow.pendingOperations().size());
        assertEquals("retry", pending.type());
        assertEquals("executing", pending.executionStatus());
        assertEquals("fatal_error", pending.resultStatus());
        assertEquals(1, pending.attemptNumber());
        assertNotNull(pending.lastAttemptTimestamp());
        var record = onlyFailed(shadow.operations());
        assertEquals("in_progress", record.status());
        assertTrue(record.message().startsWith("Could not create object on the resource"), record.message());
        assertTrue(record.message().contains(error), record.message());

        var request = midpoint.requests().getFirst();
        assertEquals("/midpoint/ws/rest/shadows/" + oid, request.uri().getPath());
        assertEquals(
                "options=noFetch&options=resolveNames&exclude=credentials&exclude=attributes"
                        + "&exclude=pendingOperation/delta",
                request.uri().getQuery());
    }

    @ParameterizedTest
    @ValueSource(strings = {"4.8", "4.10", "4.11"})
    void aHealthyShadowIsLiveAndLinked(String version) {
        String oid = linkOf(version, "user-healthy.json");
        midpoint.respondWithFixture("shadows/" + oid, version, "shadow-healthy.json");

        Shadow shadow = client.shadow(oid);

        // 4.8 leaves "exists" out on live shadows.
        assertTrue(shadow.exists());
        assertFalse(shadow.dead());
        assertEquals("live", shadow.lifecycleState());
        assertEquals("linked", shadow.situation());
        assertEquals(List.of(), shadow.pendingOperations());
        assertTrue(shadow.operations().stream().allMatch(r -> r.status().equals("success")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"4.8", "4.10", "4.11"})
    void resourceStateShowsAvailabilityWithoutConfiguration(String version) {
        midpoint.respondWithFixture("resources/" + DOWN_RESOURCE, version, "resource-down.json");
        midpoint.respondWithFixture("resources/" + MAIN_RESOURCE, version, "resource-main.json");

        ResourceState down = client.resource(DOWN_RESOURCE);
        ResourceState main = client.resource(MAIN_RESOURCE);

        assertEquals(DOWN_RESOURCE, down.oid());
        assertEquals("ldap-down", down.name());
        assertEquals("down", down.availabilityStatus());
        assertTrue(down.availabilityMessage().contains("Connection refused"), down.availabilityMessage());
        assertNotNull(down.availabilityTimestamp());
        assertNull(down.administrativeStatus());
        assertEquals("up", main.availabilityStatus());
        assertEquals(
                "options=noFetch&exclude=connectorConfiguration&exclude=schema&exclude=schemaHandling"
                        + "&exclude=capabilities",
                midpoint.requests().getFirst().uri().getQuery());
    }

    @ParameterizedTest
    @ValueSource(strings = {"4.8", "4.10", "4.11"})
    void findUsersWithFailuresReturnsUsersByName(String version) {
        midpoint.respondWithFixture("users/search", version, "search-users-failures.json");

        List<UserDetail> users = client.findUsersWithFailures(Instant.parse("2026-12-03T10:15:30Z"), 0, 21);

        assertEquals(
                List.of("ldap.badcreds", "ldap.down", "ldap.duplicate", "ldap.mapping"),
                users.stream().map(u -> u.user().name()).toList());
        // Retried failures are on the shadows only; the user search found them through the links. 4.10 and 4.11 send
        // these references with prefixed keys ("t:oid").
        String shadowOid = JsonMapper.shared()
                .readTree(FakeMidpoint.fixture(version, "shadow-badcreds.json"))
                .path("shadow")
                .path("oid")
                .stringValue();
        assertEquals(
                List.of(new ObjectRef(
                        shadowOid, "ShadowType", "default", "uid=ldap.badcreds,ou=users,dc=example,dc=com")),
                users.getFirst().links());
        assertTrue(users.stream()
                .flatMap(u -> u.memberships().stream())
                .allMatch(r -> r.oid() != null && r.type() != null));
        assertEquals(P + "301", onlyFailed(users.getLast().operations()).taskOid());
    }

    @Test
    void findUsersWithFailuresSendsAQuotedTimeWithPaging() {
        midpoint.respondWithFixture("users/search", "4.11", "search-users-empty.json");

        client.findUsersWithFailures(Instant.parse("2026-12-03T10:15:30Z"), 20, 21);

        var request = midpoint.requests().getFirst();
        assertEquals("POST", request.method());
        assertEquals("options=resolveNames&exclude=credentials", request.uri().getQuery());
        String since = "timestamp > \"2026-12-03T10:15:30Z\"";
        var expected = JsonMapper.shared().createObjectNode();
        var query = expected.putObject("query");
        query.putObject("filter")
                .put(
                        "text",
                        "operationExecution matches (" + since
                                + " and (status = \"fatal_error\" or status = \"partial_error\"))"
                                + " or linkRef/@ matches (operationExecution matches (" + since
                                + " and (status = \"fatal_error\" or status = \"partial_error\""
                                + " or status = \"in_progress\")))");
        query.putObject("paging").put("offset", 20).put("maxSize", 21).put("orderBy", "name");
        assertEquals(expected, JsonMapper.shared().readTree(request.body()));
    }

    @Test
    void anyUserWithOwnFailuresSearchesWithoutLinks() {
        midpoint.respondWithFixture("users/search", "4.8", "search-users-failures.json");
        assertTrue(client.anyUserWithOwnFailures(Instant.parse("2026-12-03T10:15:30Z")));
        midpoint.respondWithFixture("users/search", "4.8", "search-users-empty.json");
        assertFalse(client.anyUserWithOwnFailures(Instant.parse("2026-12-03T10:15:30Z")));

        var request = midpoint.requests().getFirst();
        assertEquals("exclude=credentials", request.uri().getQuery());
        var query = JsonMapper.shared().readTree(request.body()).path("query");
        assertEquals(
                "operationExecution matches (timestamp > \"2026-12-03T10:15:30Z\""
                        + " and (status = \"fatal_error\" or status = \"partial_error\"))",
                query.path("filter").path("text").stringValue());
        assertEquals(1, query.path("paging").path("maxSize").intValue());
    }

    @ParameterizedTest
    @ValueSource(strings = {"4.8", "4.10", "4.11"})
    void noRecordCarriesAnEncryptedValueFromTheResponses(String version) {
        List<String> fixtures = new ArrayList<>();
        List<Object> records = new ArrayList<>();
        var users = Map.of(
                "healthy",
                HEALTHY,
                "duplicate",
                DUPLICATE,
                "mapping",
                MAPPING,
                "badcreds",
                BADCREDS,
                "down",
                DOWN,
                "mcp-self",
                P + "102");
        for (var entry : users.entrySet()) {
            String user = entry.getKey(), oid = entry.getValue();
            fixtures.add("user-" + user + ".json");
            midpoint.respondWithFixture("users/" + oid, version, "user-" + user + ".json");
            UserDetail detail = client.user(oid);
            records.add(detail);
            for (ObjectRef link : detail.links()) {
                fixtures.add("shadow-" + user + ".json");
                midpoint.respondWithFixture("shadows/" + link.oid(), version, "shadow-" + user + ".json");
                records.add(client.shadow(link.oid()));
            }
        }
        for (var entry : Map.of("main", MAIN_RESOURCE, "badcreds", P + "202", "down", DOWN_RESOURCE)
                .entrySet()) {
            String resource = entry.getKey(), oid = entry.getValue();
            fixtures.add("resource-" + resource + ".json");
            midpoint.respondWithFixture("resources/" + oid, version, "resource-" + resource + ".json");
            records.add(client.resource(oid));
        }
        fixtures.add("search-users-failures.json");
        midpoint.respondWithFixture("users/search", version, "search-users-failures.json");
        records.add(client.findUsersWithFailures(Instant.EPOCH, 0, 21));

        List<String> secrets = new ArrayList<>();
        for (String fixture : fixtures) {
            collect(JsonMapper.shared().readTree(FakeMidpoint.fixture(version, fixture)), secrets);
        }
        // Every user has a password, the resources a bind password: the fixtures must hold encrypted values to check.
        assertTrue(secrets.size() >= 15, secrets.size() + " encrypted values");
        String mapped = records.toString();
        for (String secret : secrets) {
            assertFalse(mapped.contains(secret), "an encrypted value from the responses reached a record");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "../self", "a/b", "a.b", "x?y=1", "x y", "%2e%2e", "#frag"})
    void implausibleOidsAreRejectedWithoutCallingMidpoint(String oid) {
        assertThrows(IllegalArgumentException.class, () -> client.user(oid));
        assertThrows(IllegalArgumentException.class, () -> client.shadow(oid));
        assertThrows(IllegalArgumentException.class, () -> client.resource(oid));
        assertTrue(midpoint.requests().isEmpty());
    }

    @Test
    void otherBadArgumentsAreRejectedWithoutCallingMidpoint() {
        assertThrows(IllegalArgumentException.class, () -> client.user("a".repeat(65)));
        assertThrows(NullPointerException.class, () -> client.shadow(null));
        assertThrows(NullPointerException.class, () -> client.findUsersWithFailures(null, 0, 21));
        assertThrows(IllegalArgumentException.class, () -> client.findUsersWithFailures(Instant.EPOCH, -1, 21));
        assertThrows(IllegalArgumentException.class, () -> client.findUsersWithFailures(Instant.EPOCH, 0, 0));
        assertTrue(midpoint.requests().isEmpty());
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "users/1   | {}",
                "users/1   | {\"user\": \"not an object\"}",
                "users/1   | {\"user\": {\"oid\": \"1\", \"assignment\": [1]}}",
                "users/1   | {\"user\": {\"oid\": \"1\", \"linkRef\": \"1\"}}",
                "users/1   | {\"user\": {\"oid\": \"1\", \"operationExecution\": {\"timestamp\": \"yesterday\"}}}",
                "shadows/1 | {\"shadow\": []}",
                "shadows/1 | {\"shadow\": {\"oid\": \"1\", \"pendingOperation\": [\"x\"]}}",
                "resources/1 | {\"resource\": null}",
                "resources/1 | {\"resource\": {\"oid\": \"1\", \"operationalState\": {\"timestamp\": \"soon\"}}}"
            })
    void malformedResponsesAreRejected(String path, String body) {
        midpoint.respond(path, 200, "application/json", body.getBytes(UTF_8));
        Supplier<Object> read = switch (path.substring(0, path.indexOf('/'))) {
            case "users" -> () -> client.user("1");
            case "shadows" -> () -> client.shadow("1");
            default -> () -> client.resource("1");
        };

        assertEquals(
                MidpointException.Kind.UNEXPECTED_RESPONSE,
                assertThrows(MidpointException.class, read::get).kind());
    }

    @Test
    void qualifiedTypesAndRelationsAreShortened() {
        midpoint.respond(
                "users/1",
                200,
                "application/json",
                ("{\"user\": {\"oid\": \"1\", \"roleMembershipRef\": {\"oid\": \"2\","
                                + " \"type\": \"{http://midpoint.evolveum.com/xml/ns/public/common/common-3}OrgType\","
                                + " \"relation\": \"org:manager\", \"targetName\": {\"orig\": \"Šéf\"}}}}")
                        .getBytes(UTF_8));

        assertEquals(
                List.of(new ObjectRef("2", "OrgType", "manager", "Šéf")),
                client.user("1").memberships());
    }

    private static OperationRecord onlyFailed(List<OperationRecord> records) {
        List<OperationRecord> failed =
                records.stream().filter(r -> !r.status().equals("success")).toList();
        assertEquals(1, failed.size(), records::toString);
        return failed.getFirst();
    }

    private static String linkOf(String version, String userFixture) {
        JsonNode link = JsonMapper.shared()
                .readTree(FakeMidpoint.fixture(version, userFixture))
                .path("user")
                .path("linkRef");
        return (link.isArray() ? link.get(0) : link).path("oid").stringValue();
    }

    private static void collect(JsonNode node, List<String> cipherValues) {
        if (node.isObject()) {
            node.properties().forEach(e -> {
                if (e.getKey().equals("cipherValue") && e.getValue().isString()) {
                    cipherValues.add(e.getValue().stringValue());
                }
                collect(e.getValue(), cipherValues);
            });
        } else if (node.isArray()) {
            node.values().forEach(value -> collect(value, cipherValues));
        }
    }
}
