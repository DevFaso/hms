package com.example.hms.model;

import jakarta.persistence.CascadeType;
import com.example.hms.security.BlindIndex;
import com.example.hms.security.EncryptedIdentifierConverter;
import com.example.hms.security.index.UserIdentifierIndexListener;
import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.FetchType;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import org.hibernate.annotations.NotFound;
import org.hibernate.annotations.NotFoundAction;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder(toBuilder = true)
@Entity
@Table(name = "users", schema = "\"security\"", uniqueConstraints = {
        @UniqueConstraint(columnNames = { "username" }),
        @UniqueConstraint(columnNames = { "email" }),
        @UniqueConstraint(columnNames = { "phone_number" }),
        @UniqueConstraint(name = "uq_user_email_bidx", columnNames = { "email_bidx" }),
        @UniqueConstraint(name = "uq_user_phone_e164_bidx", columnNames = { "phone_e164_bidx" })
})
@EntityListeners(UserIdentifierIndexListener.class)
@ToString(exclude = { "userRoles", "createdAppointments", "auditEvents", "patientProfile", "staffRecords",
        "loginVerifiedEmail", "loginVerifiedPhone", "mfaEnrollments", "recoveryContacts", "emailBidx", "phoneE164Bidx", "nameBidx", "searchIndexKeyId" })
@EqualsAndHashCode(callSuper = true, onlyExplicitlyIncluded = true)
public class User extends BaseEntity {

    /** The one username length limit: the column, every DTO and the generator share it (D37). */
    public static final int USERNAME_MAX_LENGTH = 50;

    @Column(nullable = false, unique = true, length = USERNAME_MAX_LENGTH)
    private String username;

    @Column(name = "password_hash", nullable = false, length = 255)
    private String passwordHash;

    // Nullable since V107: phone-first patients have no email address. The
    // uq_user_email unique index stays valid — Postgres ignores NULLs there.
    // Looked up and held unique through emailBidx once an index key is configured (V532).
    @Convert(converter = EncryptedIdentifierConverter.class)
    @Column(unique = true, columnDefinition = "TEXT")
    private String email;

    @Convert(converter = EncryptedIdentifierConverter.class)
    @Column(columnDefinition = "TEXT")
    private String firstName;

    @Convert(converter = EncryptedIdentifierConverter.class)
    @Column(columnDefinition = "TEXT")
    private String lastName;

    /**
     * The login phone. QA D1061 (V249): null for a dependant registered under
     * a guardian's number, which stays the contact on the patient record; the
     * unique index ignores NULLs.
     */
    @Convert(converter = EncryptedIdentifierConverter.class)
    @Column(name = "phone_number", columnDefinition = "TEXT", unique = true)
    private String phoneNumber;

    @Builder.Default
    @Column(name = "login_by_email", nullable = false)
    private boolean loginByEmail = false;

    @Builder.Default
    @Column(name = "login_by_phone", nullable = false)
    private boolean loginByPhone = false;

    // Proof is bound to the exact contact, never inherited by a replacement contact.
    @JsonIgnore
    @Convert(converter = EncryptedIdentifierConverter.class)
    @Column(name = "login_verified_email", columnDefinition = "TEXT")
    private String loginVerifiedEmail;

    @JsonIgnore
    @Convert(converter = EncryptedIdentifierConverter.class)
    @Column(name = "login_verified_phone", columnDefinition = "TEXT")
    private String loginVerifiedPhone;

    /** Entry of {@link #email} ({@code BlindIndex.Label.USER_EMAIL}); unique where it is set. */
    @JsonIgnore
    @Column(name = "email_bidx", length = BlindIndex.MAX_STORED_LENGTH)
    private String emailBidx;

    /** Entry of {@link #phoneNumber}, the whole international number; unique where it is set. */
    @JsonIgnore
    @Column(name = "phone_e164_bidx", length = BlindIndex.MAX_STORED_LENGTH)
    private String phoneE164Bidx;

    /**
     * Entry of the whole name (first, last). The name search tokens are made from the same words, so a
     * row whose name no longer gives this entry has tokens to rewrite.
     */
    @JsonIgnore
    @Column(name = "name_bidx", length = BlindIndex.MAX_STORED_LENGTH)
    private String nameBidx;

    /**
     * The id of the index key this row's entries and name search tokens were made under; null while the
     * row is not indexed. A row whose id is not the active key's is the next rebuild run's to redo.
     */
    @JsonIgnore
    @Column(name = "search_index_key_id", length = 32)
    private String searchIndexKeyId;

    @Column(name = "profile_image_url", length = 500)
    private String profileImageUrl;

    @Builder.Default
    @Column(name = "is_active", nullable = false)
    private boolean isActive = true;

    @Builder.Default
    @Column(name = "is_deleted", nullable = false)
    private boolean isDeleted = false;

    /**
     * When an administrator switched this account off (V184): user update
     * with active=false, or a soft delete. Cleared only by an administrator
     * turning it back on. While set, a provider admin cannot re-invite the
     * account and an invitation code cannot activate it, so a disable is
     * never undone from below. {@code null}: never disabled by an admin
     * (an inactive account is then simply not activated yet).
     */
    @Column(name = "deactivated_by_admin_at")
    private LocalDateTime deactivatedByAdminAt;

    /**
     * Set by a soft delete: whether the account was activated at that moment
     * (active, signed in, or an assignment confirmed). The restore puts it
     * back and clears it. {@code null}: not deleted, or deleted before V187.
     */
    @Column(name = "activated_before_delete")
    private Boolean activatedBeforeDelete;

    private LocalDateTime lastLoginAt;

    @Column(name = "activation_token", unique = true, length = 100)
    private String activationToken;

    @Column(name = "activation_token_expires_at")
    private LocalDateTime activationTokenExpiresAt;

    /**
     * Whether the user must reset password on next login (e.g., system-generated
     * credentials).
     */
    @Builder.Default
    @Column(name = "force_password_change", nullable = false, columnDefinition = "boolean default false")
    private boolean forcePasswordChange = false;

    /**
     * Whether the user must choose a new username on next login (e.g., auto-generated
     * username during patient registration).
     */
    @Builder.Default
    @Column(name = "force_username_change", nullable = false, columnDefinition = "boolean default false")
    private boolean forceUsernameChange = false;

    @Column(name = "password_changed_at")
    private LocalDateTime passwordChangedAt;

    /**
     * When the account's temporary password stops working, or {@code null}
     * when the password is one the holder chose. Set only through
     * {@link com.example.hms.utility.TemporaryPasswords#assign}; cleared when
     * the holder sets their own password (change, first sign-in setup, reset).
     * A sign-in after this instant is refused (V366).
     */
    @Column(name = "temp_password_expires_at")
    private LocalDateTime temporaryPasswordExpiresAt;

    @Column(name = "password_rotation_warning_at")
    private LocalDateTime passwordRotationWarningAt;

    @Column(name = "password_rotation_forced_at")
    private LocalDateTime passwordRotationForcedAt;

    /** Keycloak subject claim ('sub') linking this user to an OIDC identity. */
    @Column(name = "keycloak_subject", unique = true, length = 128)
    private String keycloakSubject;

    /** Keycloak realm name, e.g. 'hms' or 'hms-dev'. */
    @Column(name = "keycloak_realm", length = 100)
    private String keycloakRealm;

    /**
     * Authentication source: 'internal' (legacy password auth), 'keycloak', or 'saml'.
     * Determines which auth path the resource server trusts for this user.
     */
    @Builder.Default
    @Column(name = "auth_source", nullable = false, length = 32)
    private String authSource = "internal";

    /** Timestamp of the user's most recent OIDC login, updated by the bootstrap endpoint. */
    @Column(name = "last_oidc_login_at")
    private OffsetDateTime lastOidcLoginAt;

    /** Explicit user↔role join table */
    @Builder.Default
    @OneToMany(mappedBy = "user", fetch = FetchType.EAGER, cascade = CascadeType.ALL, orphanRemoval = true)
    private Set<UserRole> userRoles = new HashSet<>();

    /** Appointments the user created (optional) */
    @Builder.Default
    @OneToMany(mappedBy = "createdBy", fetch = FetchType.LAZY, cascade = CascadeType.ALL, orphanRemoval = true)
    private Set<Appointment> createdAppointments = new HashSet<>();

    /** Patient 1:1 profile */
    // @NotFound(IGNORE) prevents Hibernate from throwing "More than one row with the given
    // identifier" when the patient table has duplicate user_id rows (DB data issue).
    // It forces an outer-join load instead of a secondary unique-key SELECT, so Hibernate
    // returns the first matched row (or null) rather than exploding.
    // NOTE: @NotFound is incompatible with orphanRemoval; orphan deletion is handled by
    // the owning side (Patient.user). ALL cascade operations except orphanRemoval
    // are kept so test fixtures that build User → Patient graphs still work.
    // FETCH: LAZY is declared for parity with the rest of the model even though
    // @NotFound forces EAGER at runtime (Hibernate logs HHH000491 on boot). Do NOT change
    // to EAGER: Patient.user is @ManyToOne EAGER on the owning side, so
    // switching this side to EAGER creates a bidirectional EAGER cycle that prevents the
    // EntityManagerFactory from building (prod boot failure — see commit history).
    @OneToOne(mappedBy = "user", fetch = FetchType.LAZY,
              cascade = {CascadeType.PERSIST, CascadeType.MERGE, CascadeType.REFRESH, CascadeType.DETACH, CascadeType.REMOVE})
    @NotFound(action = NotFoundAction.IGNORE)
    private Patient patientProfile;

    /**
     * The person's staff records, one per hospital they work at (V743). Read through
     * {@code StaffRecords.pick}, which says at which hospital; loaded for a page of accounts together.
     */
    @Builder.Default
    @OneToMany(mappedBy = "user", fetch = FetchType.LAZY)
    @org.hibernate.annotations.BatchSize(size = 100)
    private Set<Staff> staffRecords = new HashSet<>();

    /**
     * Read-only view of the user's audit rows (V382: append-only). No orphan removal and no persist/merge
     * cascade, so saving or merging a user can never rewrite or drop them; REMOVE only follows a hard delete
     * of the user, which no application code performs (AuditTrailAppendOnlyGuardTest).
     */
    @Builder.Default
    @OneToMany(mappedBy = "user", fetch = FetchType.LAZY, cascade = CascadeType.REMOVE)
    private Set<AuditEventLog> auditEvents = new HashSet<>();

    @Builder.Default
    @OneToMany(mappedBy = "user", fetch = FetchType.LAZY, cascade = CascadeType.ALL, orphanRemoval = true)
    private Set<UserMfaEnrollment> mfaEnrollments = new HashSet<>();

    @Builder.Default
    @OneToMany(mappedBy = "user", fetch = FetchType.LAZY, cascade = CascadeType.ALL, orphanRemoval = true)
    private Set<UserRecoveryContact> recoveryContacts = new HashSet<>();

    public void setEmail(String value) {
        if (!java.util.Objects.equals(email, value)) {
            loginByEmail = false;
            loginVerifiedEmail = null;
        }
        email = value;
    }

    public void setPhoneNumber(String value) {
        if (!java.util.Objects.equals(phoneNumber, value)) {
            loginByPhone = false;
            loginVerifiedPhone = null;
        }
        phoneNumber = value;
    }

    // Convenience helpers
    public void addRole(Role role) {
        if (role == null)
            return;
        if (getId() == null || role.getId() == null) {
            throw new IllegalStateException("User and Role must be persisted before linking.");
        }
        UserRole link = UserRole.builder()
                .id(new UserRoleId(getId(), role.getId()))
                .user(this)
                .role(role)
                .build();
        this.userRoles.add(link);
    }

    public void removeRole(Role role) {
        if (role == null)
            return;
        UUID roleId = role.getId();
        this.userRoles.removeIf(ur -> ur.getRole() != null && roleId != null
                && roleId.equals(ur.getRole().getId()));
    }

    public Set<UserRole> getUserRoles() {
        return userRoles;
    }

    public void addMfaEnrollment(UserMfaEnrollment enrollment) {
        if (enrollment == null) {
            return;
        }
        enrollment.setUser(this);
        mfaEnrollments.add(enrollment);
    }

    public void addRecoveryContact(UserRecoveryContact contact) {
        if (contact == null) {
            return;
        }
        contact.setUser(this);
        recoveryContacts.add(contact);
    }
}
