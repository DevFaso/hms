package com.example.hms.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.util.UUID;

/** Mirrors V506 for environments where Hibernate creates the development schema. */
@Entity
@Table(schema = "security", name = "mobile_push_devices")
public class MobilePushDevice {
    @Id
    @Column(name = "installation_id")
    private UUID installationId;
    @Column(name = "registration_order", columnDefinition = "bigint generated always as identity", insertable = false, updatable = false)
    private Long registrationOrder;
    @Column(name = "user_id", nullable = false)
    private UUID userId;
    @Column(name = "token_ciphertext", nullable = false, columnDefinition = "text")
    private String tokenCiphertext;
    @Column(nullable = false, length = 7)
    private String platform;
    @Column(length = 64)
    private String locale;
    @Column(name = "app_version", length = 128)
    private String appVersion;
}
