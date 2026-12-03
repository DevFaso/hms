package com.example.hms.service.push;

import com.google.auth.oauth2.AccessToken;
import com.google.auth.oauth2.GoogleCredentials;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import org.junit.jupiter.api.io.TempDir;
import java.security.KeyPairGenerator;
import java.security.interfaces.ECPrivateKey;
import java.security.spec.ECGenParameterSpec;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;

class MobilePushTransportTest {
    @Test void configurationUsesTheExpectedProviderAndSigningKey(@TempDir Path directory) throws Exception {
        assertEquals(URI.create("https://fcm.googleapis.com/v1/projects/test-project/messages:send"),
                FcmChatTransport.projectEndpoint("test-project"));
        var invalid = assertThrows(IllegalArgumentException.class, () -> FcmChatTransport.projectEndpoint("bad/project"));
        assertEquals("portal.chat.push.invalidFcmProject", invalid.getMessage());

        var generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        var key = generator.generateKeyPair().getPrivate();
        var file = directory.resolve("simulated.p8");
        Files.writeString(file, "-----BEGIN PRIVATE KEY-----\n" + Base64.getMimeEncoder().encodeToString(key.getEncoded())
                + "\n-----END PRIVATE KEY-----\n");
        assertEquals("IOS", new ApnsChatTransport(new ObjectMapper(), "fixture", "fixture", file, ApnsChatTransport.Environment.SANDBOX).platform());
        Files.delete(file);
        assertThrows(IOException.class, () -> new ApnsChatTransport(new ObjectMapper(), "fixture", "fixture", file, ApnsChatTransport.Environment.SANDBOX));
    }

    @Test void productionAndSandboxUseTheirOwnApnsGateways(@TempDir Path directory) throws Exception {
        var generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        Path file = directory.resolve("fixture.p8");
        Files.writeString(file, Base64.getEncoder().encodeToString(generator.generateKeyPair().getPrivate().getEncoded()));
        for (String environment : java.util.List.of("default", "production", "sandbox")) {
            try (var context = new org.springframework.context.annotation.AnnotationConfigApplicationContext()) {
                var props = new java.util.HashMap<String, Object>();
                props.put("app.push.apns.enabled", "true");
                props.put("app.push.apns.key-id", "fixture");
                props.put("app.push.apns.team-id", "fixture");
                props.put("app.push.apns.signing-key-file", file.toString());
                if (!environment.equals("default")) props.put("app.push.apns.environment", environment);
                context.getEnvironment().getPropertySources().addFirst(new org.springframework.core.env.MapPropertySource("fixture", props));
                context.getBeanFactory().setConversionService(org.springframework.boot.convert.ApplicationConversionService.getSharedInstance());
                context.registerBean(ObjectMapper.class, () -> new ObjectMapper());
                context.register(ApnsChatTransport.class);
                context.refresh();
                URI endpoint = (URI) org.springframework.test.util.ReflectionTestUtils.getField(context.getBean(ApnsChatTransport.class), "endpoint");
                assertEquals(environment.equals("sandbox") ? "api.sandbox.push.apple.com" : "api.push.apple.com", endpoint.getHost());
            }
        }
    }

    @Test void onlyPermanentProviderRefusalsRemoveRegistrations() throws Exception {
        var source = new org.springframework.jdbc.datasource.DriverManagerDataSource(
                "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        var jdbc = new org.springframework.jdbc.core.JdbcTemplate(source);
        jdbc.execute("create schema security");
        jdbc.execute("create table security.mobile_push_devices (installation_id uuid primary key, user_id uuid, "
                + "platform varchar(8), token_ciphertext varchar(100))");
        UUID owner = UUID.randomUUID();
        for (String device : java.util.List.of("dead", "beef", "expired", "retry")) {
            jdbc.update("insert into security.mobile_push_devices values (?, ?, ?, ?)", UUID.randomUUID(), owner,
                    device.equals("dead") || device.equals("beef") ? "IOS" : "ANDROID", device);
        }
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                String path = exchange.getRequestURI().getPath();
                String request = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                boolean expired = request.contains("expired");
                String response = expired ? "{\"error\":{\"details\":[{\"@type\":\"type.googleapis.com/google.firebase.fcm.v1.FcmError\",\"errorCode\":\"UNREGISTERED\"}]}}" : "{}";
                byte[] body = response.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(path.endsWith("/dead") ? 410 : expired ? 404 : 503, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        try {
            var base = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
            var json = new ObjectMapper();
            var generator = KeyPairGenerator.getInstance("EC");
            generator.initialize(new ECGenParameterSpec("secp256r1"));
            var ios = new ApnsChatTransport(json, "fixture", "fixture",
                    (ECPrivateKey) generator.generateKeyPair().getPrivate(), base.resolve("/3/device/"));
            var credentials = GoogleCredentials.create(new AccessToken("fixture", Date.from(Instant.now().plusSeconds(3600))));
            var android = new FcmChatTransport(json, credentials, base.resolve("/fcm"));
            var manager = new org.springframework.jdbc.datasource.DataSourceTransactionManager(source);
            new PatientChatPushDelivery(jdbc, manager, Runnable::run, java.util.List.of(ios, android))
                    .afterCommit(new com.example.hms.service.PatientChatPush(owner, UUID.randomUUID()));
            assertEquals(java.util.List.of("beef", "retry"), jdbc.queryForList(
                    "select token_ciphertext from security.mobile_push_devices order by token_ciphertext", String.class));
        } finally {
            server.stop(0);
        }
    }

    @Test void loopbackProvidersReceiveTheExpectedRequestsAndRefusalsAreReported() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var body = new AtomicReference<String>();
        var path = new AtomicReference<String>();
        var topic = new AtomicReference<String>();
        var authorization = new AtomicReference<String>();
        server.createContext("/", exchange -> {
            try {
                path.set(exchange.getRequestURI().getPath());
                authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
                topic.set(exchange.getRequestHeaders().getFirst("apns-topic"));
                body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                exchange.sendResponseHeaders(path.get().endsWith("/dead") ? 410 : 200, -1);
            } finally { exchange.close(); }
        });
        server.start();
        try {
            var base = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
            var json = new ObjectMapper();
            UUID sender = UUID.randomUUID();
            var credentials = GoogleCredentials.create(new AccessToken("fixture", Date.from(Instant.now().plusSeconds(3600))));
            var fcm = new FcmChatTransport(json, credentials, base.resolve("/v1/projects/test/messages:send"));
            assertEquals("ANDROID", fcm.platform());
            fcm.send("android-fixture", sender);
            assertEquals("/v1/projects/test/messages:send", path.get());
            assertEquals(json.valueToTree(FcmChatTransport.payload("android-fixture", sender)), json.readTree(body.get()));

            var refusedFcm = new FcmChatTransport(json, credentials, base.resolve("/dead"));
            assertThrows(IOException.class, () -> refusedFcm.send("android-fixture", sender));

            var generator = KeyPairGenerator.getInstance("EC");
            generator.initialize(new ECGenParameterSpec("secp256r1"));
            var apns = new ApnsChatTransport(json, "fixture", "fixture",
                    (ECPrivateKey) generator.generateKeyPair().getPrivate(), base.resolve("/3/device/"));
            assertThrows(IOException.class, () -> apns.send("invalid-device", sender));
            long beforeSend = Instant.now().getEpochSecond();
            apns.send("abcd", sender);
            var jwt = com.nimbusds.jwt.SignedJWT.parse(authorization.get().substring("bearer ".length()));
            long issuedAt = jwt.getJWTClaimsSet().getIssueTime().toInstant().getEpochSecond();
            assertTrue(issuedAt >= beforeSend && issuedAt <= Instant.now().getEpochSecond());
            assertEquals("/3/device/abcd", path.get());
            assertEquals("com.bitnesttechs.hms.patient.native", topic.get());
            assertEquals(json.valueToTree(ApnsChatTransport.payload(sender)), json.readTree(body.get()));
            assertThrows(IOException.class, () -> apns.send("dead", sender));
        } finally { server.stop(0); }
    }
}
