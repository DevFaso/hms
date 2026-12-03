package com.example.hms.service.push;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.interfaces.ECPrivateKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Component
@ConditionalOnProperty(name = "app.push.apns.enabled", havingValue = "true")
public class ApnsChatTransport implements MobilePushTransport {
    private final ObjectMapper json;
    private final URI endpoint;
    private final String keyId;
    private final String team;
    private final ECDSASigner signer;
    private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_2)
            .connectTimeout(Duration.ofSeconds(4)).build();
    private String bearer;
    private Instant refreshAt = Instant.EPOCH;

    enum Environment {
        PRODUCTION("https://api.push.apple.com/3/device/"),
        SANDBOX("https://api.sandbox.push.apple.com/3/device/");

        private final URI endpoint;
        Environment(String address) { this.endpoint = URI.create(address); }
    }

    @Autowired
    public ApnsChatTransport(ObjectMapper json, @Value("${app.push.apns.key-id}") String keyId,
                             @Value("${app.push.apns.team-id}") String team,
                             @Value("${app.push.apns.signing-key-file}") Path keyFile,
                             @Value("${app.push.apns.environment:PRODUCTION}") Environment environment)
            throws IOException, GeneralSecurityException, JOSEException {
        this(json, keyId, team, readKey(keyFile), environment.endpoint);
    }

    ApnsChatTransport(ObjectMapper json, String keyId, String team, ECPrivateKey key, URI endpoint) throws JOSEException {
        this.json = json;
        this.keyId = keyId;
        this.team = team;
        this.signer = new ECDSASigner(key);
        this.endpoint = endpoint;
    }

    private static ECPrivateKey readKey(Path keyFile) throws IOException, GeneralSecurityException {
        String pem = Files.readString(keyFile).replace("-----BEGIN PRIVATE KEY-----", "")
                .replace("-----END PRIVATE KEY-----", "");
        var key = KeyFactory.getInstance("EC").generatePrivate(
                new PKCS8EncodedKeySpec(Base64.getMimeDecoder().decode(pem)));
        return (ECPrivateKey) key;
    }

    @Override public String platform() { return "IOS"; }

    static Map<String, Object> payload(UUID senderId) {
        return Map.of("type", "CHAT_MESSAGE", "senderId", senderId.toString(),
                "aps", Map.of("sound", "default", "alert", Map.of(
                    "title-loc-key", "push_new_message_title", "loc-key", "push_new_message_body")));
    }

    private synchronized String bearer() throws IOException {
        Instant now = Instant.now();
        if (now.isBefore(refreshAt)) return bearer;
        var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.ES256).keyID(keyId).build(),
                new JWTClaimsSet.Builder().issuer(team).claim("iat", now.getEpochSecond()).build());
        try {
            jwt.sign(signer);
        } catch (JOSEException failure) {
            throw new IOException("Could not sign APNs request", failure);
        }
        bearer = jwt.serialize();
        refreshAt = now.plus(Duration.ofMinutes(45));
        return bearer;
    }

    @Override
    public void send(String deviceToken, UUID senderId) throws IOException, InterruptedException {
        if (!deviceToken.matches("[0-9a-fA-F]+")) throw new IOException("Invalid APNs device identifier");
        var request = HttpRequest.newBuilder(endpoint.resolve(deviceToken))
                .timeout(Duration.ofSeconds(5)).header("authorization", "bearer " + bearer())
                .header("apns-topic", "com.bitnesttechs.hms.patient.native")
                .header("apns-push-type", "alert").header("apns-expiration", "0")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(payload(senderId)))).build();
        int status = http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
        if (status == 410) throw new UnregisteredDeviceException();
        if (status != 200) throw new IOException("APNs response " + status);
    }
}
