package com.example.hms.service.push;

import com.google.auth.oauth2.GoogleCredentials;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Component
@ConditionalOnProperty(name = "app.push.fcm.enabled", havingValue = "true")
public class FcmChatTransport implements MobilePushTransport {
    private final ObjectMapper json;
    private final GoogleCredentials credentials;
    private final URI endpoint;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build();

    @Autowired
    public FcmChatTransport(ObjectMapper json, @Value("${app.push.fcm.project-id}") String project) throws IOException {
        this(json, GoogleCredentials.getApplicationDefault()
                .createScoped(List.of("https://www.googleapis.com/auth/firebase.messaging")), projectEndpoint(project));
    }

    static URI projectEndpoint(String project) {
        if (!project.matches("[a-zA-Z0-9-]+")) throw new IllegalArgumentException("portal.chat.push.invalidFcmProject");
        return URI.create("https://fcm.googleapis.com/v1/projects/" + project + "/messages:send");
    }

    FcmChatTransport(ObjectMapper json, GoogleCredentials credentials, URI endpoint) {
        this.json = json;
        this.credentials = credentials;
        this.endpoint = endpoint;
    }

    @Override public String platform() { return "ANDROID"; }

    static Map<String, Object> payload(String deviceToken, UUID senderId) {
        return Map.of("message", Map.of("token", deviceToken,
                "android", Map.of("priority", "HIGH", "ttl", "0s"),
                "data", Map.of("type", "CHAT_MESSAGE", "senderId", senderId.toString())));
    }

    private boolean isUnregistered(String body) {
        var error = json.readTree(body);
        if (error == null) return false;
        for (var detail : error.path("error").path("details")) {
            if ("type.googleapis.com/google.firebase.fcm.v1.FcmError".equals(detail.path("@type").asString())
                    && "UNREGISTERED".equals(detail.path("errorCode").asString())) return true;
        }
        return false;
    }

    @Override
    public void send(String deviceToken, UUID senderId) throws IOException, InterruptedException {
        credentials.refreshIfExpired();
        var request = HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(5))
                .header("Authorization", "Bearer " + credentials.getAccessToken().getTokenValue())
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(payload(deviceToken, senderId))))
                .build();
        var response = http.send(request, HttpResponse.BodyHandlers.ofString());
        int status = response.statusCode();
        if (status == 404 && isUnregistered(response.body())) throw new UnregisteredDeviceException();
        if (status != 200) throw new IOException("FCM response " + status);
    }
}
