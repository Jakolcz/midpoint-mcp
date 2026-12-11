package dev.kolacek.midpoint.mcp.client;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.net.ssl.SSLContext;

/**
 * A stand-in for midPoint's REST API on a free loopback port: answers each path with a canned response (by default the
 * fixtures recorded from real midPoint versions, see docs/midpoint-notes.md) and records every request.
 */
public final class FakeMidpoint implements AutoCloseable {

    public record Request(String method, URI uri, Headers headers, byte[] body) {}

    private record Response(int status, String contentType, byte[] body) {}

    private final HttpServer server;
    private final Map<String, Response> responses = new ConcurrentHashMap<>();
    private final Map<String, Map.Entry<String, Response>> bodyResponses = new ConcurrentHashMap<>();
    private final List<Request> requests = new CopyOnWriteArrayList<>();

    /** Plain HTTP. */
    public FakeMidpoint() {
        this(null);
    }

    /** HTTPS with the given server context, or plain HTTP if {@code tls} is {@code null}. */
    public FakeMidpoint(SSLContext tls) {
        try {
            var address = new InetSocketAddress(InetAddress.getLoopbackAddress(), 0);
            if (tls == null) {
                server = HttpServer.create(address, 0);
            } else {
                var https = HttpsServer.create(address, 0);
                https.setHttpsConfigurator(new HttpsConfigurator(tls));
                server = https;
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        server.createContext("/", exchange -> {
            try (exchange) {
                var request = new Request(
                        exchange.getRequestMethod(),
                        exchange.getRequestURI(),
                        exchange.getRequestHeaders(),
                        exchange.getRequestBody().readAllBytes());
                requests.add(request);
                String path = exchange.getRequestURI().getPath();
                var byBody = bodyResponses.get(path);
                Response response =
                        byBody != null && new String(request.body(), StandardCharsets.UTF_8).contains(byBody.getKey())
                                ? byBody.getValue()
                                : responses.getOrDefault(path, new Response(404, null, new byte[0]));
                if (response.contentType() != null) {
                    exchange.getResponseHeaders().add("Content-Type", response.contentType());
                }
                exchange.sendResponseHeaders(
                        response.status(), response.body().length == 0 ? -1 : response.body().length);
                exchange.getResponseBody().write(response.body());
            }
        });
        server.start();
    }

    /** midPoint's base URL as {@code MidpointConfig} expects it, with the {@code /midpoint} context path. */
    public URI baseUrl() {
        String scheme = server instanceof HttpsServer ? "https" : "http";
        return URI.create(scheme + "://127.0.0.1:" + server.getAddress().getPort() + "/midpoint");
    }

    /** Answers {@code /midpoint/ws/rest/<restPath>} with status 200 and a recorded fixture. */
    public FakeMidpoint respondWithFixture(String restPath, String midpointVersion, String fixture) {
        return respond(restPath, 200, "application/json", fixture(midpointVersion, fixture));
    }

    /** Answers {@code /midpoint/ws/rest/<restPath>} with the given response. */
    public FakeMidpoint respond(String restPath, int status, String contentType, byte[] body) {
        responses.put("/midpoint/ws/rest/" + restPath, new Response(status, contentType, body));
        return this;
    }

    /**
     * Answers {@code restPath} with {@code body} instead when the request body contains {@code bodyPart}, until {@link
     * #forgetBodyResponses()}.
     */
    public FakeMidpoint respondWhenBodyContains(String restPath, String bodyPart, int status, byte[] body) {
        bodyResponses.put(
                "/midpoint/ws/rest/" + restPath, Map.entry(bodyPart, new Response(status, "application/json", body)));
        return this;
    }

    public void forgetBodyResponses() {
        bodyResponses.clear();
    }

    public List<Request> requests() {
        return requests;
    }

    /** A response recorded from the dev midPoint, from {@code src/test/resources/fixtures/<version>/<file>}. */
    public static byte[] fixture(String midpointVersion, String file) {
        String name = "/fixtures/" + midpointVersion + "/" + file;
        try (InputStream in = FakeMidpoint.class.getResourceAsStream(name)) {
            if (in == null) {
                throw new IllegalArgumentException("No fixture " + name);
            }
            return in.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
