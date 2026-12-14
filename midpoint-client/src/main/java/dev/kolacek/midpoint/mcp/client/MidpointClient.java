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
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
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
 * authentication, or as the user of a bearer token ({@link #withBearerToken}). Thread-safe. Logs nothing.
 */
public final class MidpointClient implements AutoCloseable {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(30);
    private static final JsonMapper JSON = JsonMapper.shared();

    // Values only through Mql.quote. polyStringNorm ignores case and diacritics; see docs/midpoint-notes.md.
    private static final String FIND_USERS_FILTER = "name contains[polyStringNorm] %1$s"
            + " or fullName contains[polyStringNorm] %1$s"
            + " or emailAddress contains[stringIgnoreCase] %1$s";

    // %1$s is the quoted time. A retried failure (target down, wrong credentials) leaves nothing on the user, only an
    // in_progress record on its shadow; see docs/midpoint-notes.md.
    private static final String OWN_FAILURES_FILTER = "operationExecution matches (timestamp > %1$s"
            + " and (status = \"fatal_error\" or status = \"partial_error\"))";
    private static final String FAILED_USERS_FILTER = OWN_FAILURES_FILTER
            + " or linkRef/@ matches (operationExecution matches (timestamp > %1$s"
            + " and (status = \"fatal_error\" or status = \"partial_error\" or status = \"in_progress\")))";

    // OIDs go into URL paths: no dots, slashes, percent signs or query characters.
    private static final Pattern OID = Pattern.compile("[A-Za-z0-9_-]{1,64}");

    // RFC 6750 b64token: nothing that could end the header or add another.
    private static final Pattern BEARER_TOKEN = Pattern.compile("[A-Za-z0-9._~+/-]+=*");

    private final URI restBase;
    private final String authorization; // null: no fixed user, see withBearerToken
    private final HttpClient http;
    private final boolean ownsHttp;

    public MidpointClient(MidpointConfig config) {
        restBase = URI.create(config.baseUrl() + "/ws/rest/");
        authorization = config.username() == null
                ? null
                : "Basic "
                        + Base64.getEncoder()
                                .encodeToString((config.username() + ":" + config.password()).getBytes(UTF_8));
        // Never follow redirects, so credentials never go to another URL.
        var builder =
                HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).followRedirects(HttpClient.Redirect.NEVER);
        if (config.caFile() != null) {
            builder.sslContext(sslContextTrusting(config.caFile()));
        }
        http = builder.build();
        ownsHttp = true;
    }

    private MidpointClient(URI restBase, String authorization, HttpClient http) {
        this.restBase = restBase;
        this.authorization = authorization;
        this.http = http;
        this.ownsHttp = false;
    }

    /**
     * A client that acts as the user of {@code token}, an access token midPoint accepts, and shares this client's
     * connections. Closing it closes nothing; close this client when done with all of them.
     *
     * @throws IllegalArgumentException if {@code token} is not a bearer token (RFC 6750)
     */
    public MidpointClient withBearerToken(String token) {
        Objects.requireNonNull(token, "token");
        if (!BEARER_TOKEN.matcher(token).matches()) {
            // The message must not echo the value: it is a credential.
            throw new IllegalArgumentException("Not a bearer token");
        }
        return new MidpointClient(restBase, "Bearer " + token, http);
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
        String filter = FIND_USERS_FILTER.formatted(Mql.quote(term));
        return searchUsers("users/search?exclude=credentials", filter, offset, maxSize).stream()
                .map(MidpointClient::toUser)
                .toList();
    }

    /**
     * One user with assignments, memberships, linked shadows and operation records, names of referenced objects
     * resolved by midPoint ({@code GET /users/{oid}}).
     *
     * @throws IllegalArgumentException if {@code oid} is not a plausible OID
     */
    public UserDetail user(String oid) {
        String path = "users/" + checkOid(oid) + "?options=resolveNames&exclude=credentials";
        JsonNode user = send(request(path).GET().build()).path("user");
        if (!user.isObject()) {
            throw unexpected("the user response holds no user");
        }
        return Mapping.userDetail(user);
    }

    /**
     * One shadow as midPoint stores it, read with {@code noFetch}: midPoint does not contact the resource, which could
     * trigger consistency repairs (security rule 1).
     *
     * @throws IllegalArgumentException if {@code oid} is not a plausible OID
     */
    public Shadow shadow(String oid) {
        String path = "shadows/" + checkOid(oid) + "?options=noFetch&options=resolveNames"
                + "&exclude=credentials&exclude=attributes&exclude=pendingOperation/delta";
        JsonNode shadow = send(request(path).GET().build()).path("shadow");
        if (!shadow.isObject()) {
            throw unexpected("the shadow response holds no shadow");
        }
        return Mapping.shadow(shadow);
    }

    /**
     * A resource's name and availability as midPoint last recorded them, without its configuration ({@code noFetch}:
     * midPoint does not contact the resource).
     *
     * @throws IllegalArgumentException if {@code oid} is not a plausible OID
     */
    public ResourceState resource(String oid) {
        String path = "resources/" + checkOid(oid) + "?options=noFetch&exclude=connectorConfiguration"
                + "&exclude=schema&exclude=schemaHandling&exclude=capabilities";
        JsonNode resource = send(request(path).GET().build()).path("resource");
        if (!resource.isObject()) {
            throw unexpected("the resource response holds no resource");
        }
        return Mapping.resourceState(resource);
    }

    /**
     * Users with a failed operation record newer than {@code since}, on themselves (fatal or partial error) or on a
     * linked shadow (also an operation in progress, which is how midPoint records a failure it will retry), sorted by
     * name. midPoint returns only users the caller may read. Each user carries all their own records; read the linked
     * shadows for theirs.
     *
     * @throws IllegalArgumentException if {@code offset} is negative or {@code maxSize} is not positive
     */
    public List<UserDetail> findUsersWithFailures(Instant since, int offset, int maxSize) {
        Objects.requireNonNull(since, "since");
        String filter = FAILED_USERS_FILTER.formatted(Mql.quote(since.toString()));
        return searchUsers("users/search?options=resolveNames&exclude=credentials", filter, offset, maxSize).stream()
                .map(Mapping::userDetail)
                .toList();
    }

    /**
     * Whether any user the caller may read has a fatal or partial error record of their own newer than {@code since}.
     * midPoint 4.8 returns nobody for {@link #findUsersWithFailures} when the caller lacks the {@code #search}
     * authorization it needs there; this search, without links, tells that apart from "no failures".
     */
    public boolean anyUserWithOwnFailures(Instant since) {
        Objects.requireNonNull(since, "since");
        String filter = OWN_FAILURES_FILTER.formatted(Mql.quote(since.toString()));
        return !searchUsers("users/search?exclude=credentials", filter, 0, 1).isEmpty();
    }

    private List<JsonNode> searchUsers(String path, String filter, int offset, int maxSize) {
        if (offset < 0 || maxSize < 1) {
            throw new IllegalArgumentException("offset must not be negative and maxSize must be positive");
        }
        ObjectNode body = JSON.createObjectNode();
        ObjectNode query = body.putObject("query");
        query.putObject("filter").put("text", filter);
        query.putObject("paging").put("offset", offset).put("maxSize", maxSize).put("orderBy", "name");
        HttpRequest request = request(path)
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
        return List.copyOf(users.values());
    }

    /** Whether {@code value} can be an OID here: 1 to 64 letters, digits, hyphens or underscores. */
    public static boolean isOid(String value) {
        return value != null && OID.matcher(value).matches();
    }

    /** Whether {@link #findUsers} takes {@code term}: no backslash or control character. */
    public static boolean isSearchTerm(String term) {
        return term != null && Mql.quotable(term);
    }

    private static String checkOid(String oid) {
        Objects.requireNonNull(oid, "oid");
        if (!isOid(oid)) {
            // The message must not echo the value: it is caller input.
            throw new IllegalArgumentException("An OID must be 1-64 letters, digits, hyphens or underscores");
        }
        return oid;
    }

    @Override
    public void close() {
        if (ownsHttp) {
            http.close();
        }
    }

    private HttpRequest.Builder request(String path) {
        if (authorization == null) {
            throw new IllegalStateException("This midPoint client has no user: call withBearerToken first");
        }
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

    static MidpointException unexpected(String what) {
        return new MidpointException(
                MidpointException.Kind.UNEXPECTED_RESPONSE, "Unexpected midPoint response: " + what, null);
    }

    static MidpointUser toUser(JsonNode user) {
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
    static String text(JsonNode node) {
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
