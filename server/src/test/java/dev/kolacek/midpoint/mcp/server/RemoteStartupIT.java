package dev.kolacek.midpoint.mcp.server;

import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** The packaged jar refuses to start in remote mode when a setting is missing or a fixed midPoint account is set. */
class RemoteStartupIT {

    private static final Map<String, String> SETTINGS = Map.of(
            "OIDC_ISSUER_URL", "http://127.0.0.1:1/realms/none",
            "OIDC_CLIENT_ID", "midpoint-mcp",
            "OIDC_CLIENT_SECRET", "x",
            "MCP_PUBLIC_URL", "https://mcp.example.com/mcp",
            "MIDPOINT_URL", "https://idm.example.com/midpoint");

    private record Result(int exitCode, String output) {}

    /** Starts the jar in remote mode with {@code env} as its only settings and waits for it to give up. */
    private static Result start(Map<String, String> env) throws Exception {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        // To a file: a pipe nobody reads while the process runs can fill up and block it.
        File output = File.createTempFile("remote-startup", ".log");
        output.deleteOnExit();
        var builder = new ProcessBuilder(
                        java,
                        "-Dquarkus.profile=remote",
                        "-Dquarkus.http.port=0",
                        "-jar",
                        "target/quarkus-app/quarkus-run.jar")
                .redirectErrorStream(true)
                .redirectOutput(output);
        builder.environment()
                .keySet()
                .removeIf(name -> name.startsWith("MIDPOINT_") || name.startsWith("OIDC_") || name.startsWith("MCP_"));
        builder.environment().putAll(env);
        Process process = builder.start();
        if (!process.waitFor(60, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new AssertionError("the server started instead of refusing to: " + Files.readString(output.toPath()));
        }
        return new Result(process.exitValue(), Files.readString(output.toPath()));
    }

    private static Map<String, String> settings(String... without) {
        var env = new HashMap<>(SETTINGS);
        for (String name : without) {
            env.remove(name);
        }
        return env;
    }

    @Test
    void refusesAFixedMidpointAccount() throws Exception {
        var env = settings();
        env.put("MIDPOINT_USERNAME", "administrator");
        var result = start(env);

        assertNotEquals(0, result.exitCode(), result.output());
        assertTrue(result.output().contains("Remote mode does not use MIDPOINT_USERNAME"), result.output());
    }

    @Test
    void namesTheMissingSettings() throws Exception {
        var result = start(settings("MCP_PUBLIC_URL", "OIDC_CLIENT_SECRET", "MIDPOINT_URL"));

        assertNotEquals(0, result.exitCode(), result.output());
        assertTrue(
                result.output().contains("Remote mode needs MCP_PUBLIC_URL, MIDPOINT_URL, OIDC_CLIENT_SECRET."),
                result.output());
    }

    @Test
    void refusesAPublicUrlThatIsNoAbsoluteUrl() throws Exception {
        var env = settings();
        env.put("MCP_PUBLIC_URL", "/mcp");
        var result = start(env);

        assertNotEquals(0, result.exitCode(), result.output());
        assertTrue(result.output().contains("MCP_PUBLIC_URL must be the absolute"), result.output());
    }

    @Test
    void refusesToStartWithoutTheIdentityProvider() throws Exception {
        var result = start(settings("OIDC_ISSUER_URL"));

        // quarkus-oidc's own check, which runs first and names its property.
        assertNotEquals(0, result.exitCode(), result.output());
        assertTrue(result.output().contains("auth-server-url"), result.output());
    }

    @Test
    void refusesAMidpointUrlTheClientWouldRefuse() throws Exception {
        var env = settings();
        env.put("MIDPOINT_URL", "http://idm.example.com/midpoint");
        var result = start(env);

        assertNotEquals(0, result.exitCode(), result.output());
        assertTrue(result.output().contains("midPoint URL must use https"), result.output());
    }

    @Test
    void refusesAnIdentityProviderReachedInCleartext() throws Exception {
        var env = settings();
        env.put("OIDC_ISSUER_URL", "http://idp.invalid/realms/none");
        var result = start(env);

        assertNotEquals(0, result.exitCode(), result.output());
        assertTrue(result.output().contains("OIDC_ISSUER_URL must use https"), result.output());
    }
}
