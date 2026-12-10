package dev.kolacek.midpoint.mcp.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.List;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A custom CA from a PEM file is trusted; nothing else is. The certificate is made with keytool, never committed. */
class MidpointClientTlsTest {

    private static final char[] STORE_PASSWORD = "test-only".toCharArray();

    @TempDir
    static Path dir;

    static Path caFile;
    static FakeMidpoint midpoint;

    @BeforeAll
    static void startHttpsMidpoint() throws Exception {
        Path keyStore = dir.resolve("server.p12");
        caFile = dir.resolve("ca.pem");
        keytool(
                "-genkeypair",
                "-alias",
                "midpoint",
                "-keyalg",
                "EC",
                "-groupname",
                "secp256r1",
                "-validity",
                "2",
                "-dname",
                "CN=localhost",
                "-ext",
                "SAN=dns:localhost,ip:127.0.0.1",
                "-keystore",
                keyStore.toString(),
                "-storetype",
                "PKCS12",
                "-storepass",
                new String(STORE_PASSWORD));
        keytool(
                "-exportcert",
                "-rfc",
                "-alias",
                "midpoint",
                "-keystore",
                keyStore.toString(),
                "-storepass",
                new String(STORE_PASSWORD),
                "-file",
                caFile.toString());

        KeyStore store = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(keyStore)) {
            store.load(in, STORE_PASSWORD);
        }
        var kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(store, STORE_PASSWORD);
        SSLContext tls = SSLContext.getInstance("TLS");
        tls.init(kmf.getKeyManagers(), null, null);
        midpoint = new FakeMidpoint(tls).respondWithFixture("self", "4.11", "self.json");
    }

    @AfterAll
    static void stop() {
        if (midpoint != null) {
            midpoint.close();
        }
    }

    @Test
    void trustsTheCertificateFromTheCaFile() {
        try (var client = client(caFile)) {
            assertEquals("mcp.reader", client.self().name());
        }
    }

    @Test
    void rejectsTheCertificateWithoutTheCaFile() {
        try (var client = client(null)) {
            assertEquals(
                    MidpointException.Kind.TLS,
                    assertThrows(MidpointException.class, client::self).kind());
        }
    }

    @Test
    void refusesACaFileWithoutCertificates() throws Exception {
        Path notPem = Files.writeString(dir.resolve("not-a-certificate.pem"), "not a certificate");
        assertThrows(IllegalArgumentException.class, () -> client(notPem));
    }

    private static MidpointClient client(Path ca) {
        return new MidpointClient(new MidpointConfig(midpoint.baseUrl(), "mcp.reader", "McpDev.2026", ca));
    }

    private static void keytool(String... args) throws Exception {
        List<String> command = new ArrayList<>();
        command.add(Path.of(System.getProperty("java.home"), "bin", "keytool").toString());
        command.addAll(List.of(args));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes());
        if (process.waitFor() != 0) {
            throw new IllegalStateException("keytool failed: " + output);
        }
    }
}
