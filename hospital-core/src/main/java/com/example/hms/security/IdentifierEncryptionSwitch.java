package com.example.hms.security;

import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The switch that turns on the encryption of identifier columns (names, phone numbers, e-mail addresses,
 * record and policy numbers): {@code app.encryption.identifiers.enabled}
 * ({@code APP_ENCRYPTION_IDENTIFIERS_ENABLED}), off by default.
 *
 * <p>Off, {@link EncryptedIdentifierConverter} writes a value as it is; on, it encrypts it. Reading
 * accepts both in either position, so the switch can be turned on, and off again, with rows of both
 * kinds in the table.
 *
 * <p>Read once at startup and exposed through a static accessor, as {@link EncryptionKeyHolder} is, so
 * that a converter Hibernate builds without Spring injection can reach it.
 */
@Component
public class IdentifierEncryptionSwitch {

    static final String PROPERTY = "app.encryption.identifiers.enabled";

    private static final AtomicBoolean ON = new AtomicBoolean(false);

    private final boolean configured;

    public IdentifierEncryptionSwitch(@Value("${app.encryption.identifiers.enabled:false}") boolean configured) {
        this.configured = configured;
    }

    @PostConstruct
    void init() {
        ON.set(configured);
    }

    /** What the configuration says, before and after {@link #init()}. */
    public boolean configured() {
        return configured;
    }

    /** @return {@code true} when identifier columns are written encrypted. */
    public static boolean isOn() {
        return ON.get();
    }

    /** Test-only hook to set the switch without going through the Spring lifecycle. */
    public static void setForTesting(boolean on) {
        ON.set(on);
    }
}
