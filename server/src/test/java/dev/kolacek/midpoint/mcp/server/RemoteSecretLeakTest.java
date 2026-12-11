package dev.kolacek.midpoint.mcp.server;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.tomakehurst.wiremock.WireMockServer;
import dev.kolacek.midpoint.mcp.client.FakeMidpoint;
import io.quarkiverse.mcp.server.test.McpAssured;
import io.quarkus.test.common.ResourceArg;
import io.quarkus.test.common.WithTestResource;
import io.quarkus.test.common.http.TestHTTPResource;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.quarkus.test.oidc.server.OidcWireMock;
import io.quarkus.test.oidc.server.OidcWiremockTestResource;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Plan 0004, task 5: in remote mode, neither the caller's token, the exchanged midPoint token nor the server's client
 * secret reaches a tool result, a tool error or a log line, on the way that works and on the ways that fail; and
 * midPoint's own secrets stay in as in local mode ({@link SecretLeakTest}).
 */
@QuarkusTest
@TestProfile(RemoteModeTest.Remote.class)
@WithTestResource(OidcWiremockTestResource.class)
@WithTestResource(value = FakeMidpointResource.class, initArgs = @ResourceArg(name = "remote", value = "true"))
class RemoteSecretLeakTest {

    // A b64token, as midPoint tokens are; "Mkr." also makes SecretLeakTest.MARKERS catch it.
    private static final String MIDPOINT_TOKEN = "Mkr.Exchanged.Token1";

    @OidcWireMock
    WireMockServer idp;

    @TestHTTPResource("/mcp")
    URI mcp;

    @Test
    void noTokenAndNoClientSecretGetsOut() {
        FakeMidpoint midpoint = FakeMidpointResource.midpoint;
        ProvisioningToolsTest.serve(midpoint, "4.11");
        midpoint.respondWithFixture("self", "4.11", "self.json");
        String caller = RemoteModeTest.token("mcp.reader");
        RemoteModeTest.exchanges(idp, caller, MIDPOINT_TOKEN);
        // A provider that echoes the subject token in its error, which the server must not pass on.
        String refused = RemoteModeTest.token("mcp.self");
        idp.stubFor(post(urlEqualTo("/auth/realms/quarkus/token"))
                .withRequestBody(containing("subject_token=" + refused))
                .willReturn(aResponse()
                        .withStatus(400)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"error\":\"invalid_request\",\"error_description\":\"Bad subject token " + refused
                                + "\"}")));
        String expired = RemoteModeTest.token(
                "mcp.reader",
                RemoteModeTest.ISSUER,
                RemoteModeTest.PUBLIC_URL,
                Instant.now().minusSeconds(600));
        String foreign = RemoteModeTest.token(
                "mcp.reader",
                RemoteModeTest.ISSUER,
                "https://other.example.com",
                Instant.now().plusSeconds(300));

        List<String> output = new ArrayList<>();
        List<String> logs = SecretLeakTest.logLinesOf(() -> {
            SecretLeakTest.callEveryTool(McpAssured.newStreamableClient().setBearerToken(caller), output);
            try (var client = McpAssured.newStreamableClient()
                    .setBearerToken(refused)
                    .build()
                    .connect()) {
                client.when()
                        .toolsCall("whoami", Map.of(), response -> {
                            assertTrue(response.isError());
                            output.add(response.firstContent().asText().text());
                        })
                        .thenAssertResults();
            }
            midpoint.respond("self", 401, null, new byte[0]);
            try (var client = McpAssured.newStreamableClient()
                    .setBearerToken(caller)
                    .build()
                    .connect()) {
                client.when()
                        .toolsCall("whoami", Map.of(), response -> {
                            assertTrue(response.isError());
                            output.add(response.firstContent().asText().text());
                        })
                        .thenAssertResults();
            }
            for (String token : List.of(expired, foreign)) {
                var response = postPing(token);
                assertEquals(401, response.statusCode());
                output.add(response.headers().map() + response.body());
            }
        });

        String everything = String.join("\n", output) + "\n" + String.join("\n", logs);
        SecretLeakTest.assertNoMidpointSecret(everything, logs, "4.11");
        String basic =
                Base64.getEncoder().encodeToString(("midpoint-mcp:" + RemoteModeTest.CLIENT_SECRET).getBytes(UTF_8));
        for (String secret :
                List.of(caller, refused, expired, foreign, MIDPOINT_TOKEN, RemoteModeTest.CLIENT_SECRET, basic)) {
            assertFalse(everything.contains(secret), "a token or the client secret got out");
        }
        // Not even a JWT's signature alone.
        for (String token : List.of(caller, refused, expired, foreign)) {
            assertFalse(
                    everything.contains(token.substring(token.lastIndexOf('.') + 1)), "a token's signature got out");
        }
    }

    private HttpResponse<String> postPing(String token) {
        try (var http = HttpClient.newHttpClient()) {
            return http.send(
                    HttpRequest.newBuilder(mcp)
                            .header("Authorization", "Bearer " + token)
                            .header("Content-Type", "application/json")
                            .header("Accept", "application/json, text/event-stream")
                            .POST(HttpRequest.BodyPublishers.ofString(
                                    "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"ping\"}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
        } catch (IOException | InterruptedException e) {
            throw new AssertionError(e);
        }
    }
}
