package dev.kolacek.midpoint.mcp.client;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Read-only client for midPoint's REST API at {@code <baseUrl>/ws/rest}, acting as the configured user with HTTP Basic
 * authentication. Thread-safe. Logs nothing.
 */
public final class MidpointClient implements AutoCloseable {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(30);
    private static final JsonMapper JSON = JsonMapper.shared();

    // Values only through Mql.quote. polyStringNorm ignores case and diacritics; see docs/midpoint-notes.md.
    private static final String FIND_USERS_FILTER = "name contains[polyStringNorm] %1$s"
            + " or fullName contains[polyStringNorm] %1$s"
            + " or emailAddress contains[stringIgnoreCase] %1$s";

    private final URI restBase;
    private final String authorization;
    private final HttpClient http;

    public MidpointClient(MidpointConfig config) {
        restBase = URI.create(config.baseUrl() + "/ws/rest/");
        authorization = "Basic "
                + Base64.getEncoder().encodeToString((config.username() + ":" + config.password()).getBytes(UTF_8));
        // Never follow redirects, so credentials never go to another URL.
        var builder =
                HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).followRedirects(HttpClient.Redirect.NEVER);
        if (config.caFile() != null) {
            builder.sslContext(sslContextTrusting(config.caFile()));
        }
        http = builder.build();
    }

    /** The user this client acts as ({@code GET /self}). */
    public MidpointUser self() {
        // /self ignores exclude options and returns the encrypted password; toUser keeps only the fields we need.
        JsonNode user = send(request("self").GET().build()).path("user");
        if (!user.isObject()) {
            throw unexpected("the self response holds no user");
        }
        return toUser(user);
    }

    /**
     * Users whose name, full name or e-mail address contains {@code term}, ignoring case (and diacritics in names),
     * sorted by name. midPoint returns only users the caller may read.
     *
     * @throws IllegalArgumentException if {@code term} contains a backslash or a control character, {@code offset} is
     *     negative or {@code maxSize} is not positive
     */
    public List<MidpointUser> findUsers(String term, int offset, int maxSize) {
        Objects.requireNonNull(term, "term");
        if (offset < 0 || maxSize < 1) {
            throw new IllegalArgumentException("offset must not be negative and maxSize must be positive");
        }
        ObjectNode body = JSON.createObjectNode();
        ObjectNode query = body.putObject("query");
        query.putObject("filter").put("text", FIND_USERS_FILTER.formatted(Mql.quote(term)));
        query.putObject("paging").put("offset", offset).put("maxSize", maxSize).put("orderBy", "name");
        HttpRequest request = request("users/search?exclude=credentials")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(JSON.writeValueAsBytes(body)))
                .build();
        JsonNode list = send(request).path("object");
        if (!list.isObject()) {
            throw unexpected("the search response holds no object list");
        }
        // With no match midPoint leaves out the inner "object"; with one match it is still a list.
        JsonNode users = list.path("object");
        if (users.isMissingNode()) {
            return List.of();
        }
        if (!users.isArray()) {
            throw unexpected("the search response holds no list of users");
        }
        return users.values().stream().map(MidpointClient::toUser).toList();
    }

    @Override
    public void close() {
        http.close();
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(restBase.resolve(path))
                .timeout(REQUEST_TIMEOUT)
                .header("Authorization", authorization)
                .header("Accept", "application/json");
    }

    private JsonNode send(HttpRequest request) {
        HttpResponse<byte[]> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
        } catch (IOException e) {
            for (Throwable t = e; t != null; t = t.getCause()) {
                if (t instanceof SSLException) {
                    throw new MidpointException(MidpointException.Kind.TLS, "TLS handshake with midPoint failed", e);
                }
            }
            throw new MidpointException(MidpointException.Kind.UNREACHABLE, "Could not reach midPoint", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new MidpointException(MidpointException.Kind.UNREACHABLE, "Interrupted waiting for midPoint", e);
        }
        int status = response.statusCode();
        if (status < 200 || status > 299) {
            // Never the body: 403 is an HTML page and 500 carries a stack trace.
            throw new MidpointException(kindOf(status), "midPoint answered HTTP " + status, null);
        }
        try {
            return JSON.readTree(response.body());
        } catch (JacksonException e) {
            throw new MidpointException(
                    MidpointException.Kind.UNEXPECTED_RESPONSE, "midPoint's response is not readable JSON", null);
        }
    }

    private static MidpointException.Kind kindOf(int status) {
        return switch (status) {
            case 401 -> MidpointException.Kind.UNAUTHORIZED;
            case 403 -> MidpointException.Kind.FORBIDDEN;
            case 404 -> MidpointException.Kind.NOT_FOUND;
            default -> status >= 500 ? MidpointException.Kind.SERVER_ERROR : MidpointException.Kind.UNEXPECTED_RESPONSE;
        };
    }

    private static MidpointException unexpected(String what) {
        return new MidpointException(
                MidpointException.Kind.UNEXPECTED_RESPONSE, "Unexpected midPoint response: " + what, null);
    }

    private static MidpointUser toUser(JsonNode user) {
        if (!user.isObject()) {
            throw unexpected("a user in the response is not an object");
        }
        return new MidpointUser(
                text(user.path("oid")),
                text(user.path("name")),
                text(user.path("fullName")),
                text(user.path("emailAddress")),
                text(user.path("activation").path("effectiveStatus")));
    }

    // PolyString values arrive as plain strings, or as {"orig": ..., "norm": ...}.
    private static String text(JsonNode node) {
        JsonNode value = node.isObject() ? node.path("orig") : node;
        return value.isString() ? value.stringValue() : null;
    }

    /** The JVM's default trusted CAs plus the certificates in {@code caFile}. */
    private static SSLContext sslContextTrusting(Path caFile) {
        try {
            KeyStore trusted = KeyStore.getInstance(KeyStore.getDefaultType());
            trusted.load(null, null);
            var defaults = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            defaults.init((KeyStore) null);
            int i = 0;
            for (var tm : defaults.getTrustManagers()) {
                if (tm instanceof X509TrustManager x509) {
                    for (X509Certificate ca : x509.getAcceptedIssuers()) {
                        trusted.setCertificateEntry("default-" + i++, ca);
                    }
                }
            }
            int custom = 0;
            try (InputStream in = Files.newInputStream(caFile)) {
                for (Certificate ca : CertificateFactory.getInstance("X.509").generateCertificates(in)) {
                    trusted.setCertificateEntry("custom-" + custom++, ca);
                }
            }
            if (custom == 0) {
                throw new IllegalArgumentException("No certificates in the midPoint CA file " + caFile);
            }
            var tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            tmf.init(trusted);
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(null, tmf.getTrustManagers(), null);
            return context;
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read the midPoint CA file " + caFile, e);
        } catch (GeneralSecurityException e) {
            throw new IllegalArgumentException("Cannot use the midPoint CA file " + caFile, e);
        }
    }
}
