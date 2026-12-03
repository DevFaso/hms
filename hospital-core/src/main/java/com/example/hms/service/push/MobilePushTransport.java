package com.example.hms.service.push;

import java.io.IOException;
import java.util.UUID;

/** Sends a generic chat alert. No clinical content is accepted by this interface. */
public interface MobilePushTransport {
    String platform();
    void send(String deviceToken, UUID senderId) throws IOException, InterruptedException;
}
