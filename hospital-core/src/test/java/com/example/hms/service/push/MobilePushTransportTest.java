package com.example.hms.service.push;

import com.google.auth.oauth2.AccessToken;
import com.google.auth.oauth2.GoogleCredentials;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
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
    @Test void loopbackProvidersReceiveTheExpectedRequestsAndRefusalsAreReported() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var body = new AtomicReference<String>();
        var path = new AtomicReference<String>();
        var topic = new AtomicReference<String>();
        server.createContext("/", exchange -> {
            try {
                path.set(exchange.getRequestURI().getPath());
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
            fcm.send("android-fixture", sender);
            assertEquals("/v1/projects/test/messages:send", path.get());
            assertEquals(json.valueToTree(FcmChatTransport.payload("android-fixture", sender)), json.readTree(body.get()));

            var generator = KeyPairGenerator.getInstance("EC");
            generator.initialize(new ECGenParameterSpec("secp256r1"));
            var apns = new ApnsChatTransport(json, "fixture", "fixture",
                    (ECPrivateKey) generator.generateKeyPair().getPrivate(), base.resolve("/3/device/"));
            apns.send("abcd", sender);
            assertEquals("/3/device/abcd", path.get());
            assertEquals("com.bitnesttechs.hms.patient.native", topic.get());
            assertEquals(json.valueToTree(ApnsChatTransport.payload(sender)), json.readTree(body.get()));
            assertThrows(IOException.class, () -> apns.send("dead", sender));
        } finally { server.stop(0); }
    }
}
