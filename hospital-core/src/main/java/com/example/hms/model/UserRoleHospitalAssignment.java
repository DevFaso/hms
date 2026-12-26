package com.example.hms.model;

import com.example.hms.security.provider.RoleFacilityCompatibility;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;
import java.time.LocalDateTime;

@Entity
@Table(
    name = "user_role_hospital_assignment",
    schema = "\"security\"",
    uniqueConstraints = @UniqueConstraint(columnNames = {"user_id", "hospital_id", "role_id"})
)
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor @Builder
@ToString(exclude = {"user", "hospital", "role", "registeredBy"})
@EqualsAndHashCode(callSuper = true, onlyExplicitlyIncluded = true)
public class UserRoleHospitalAssignment extends BaseEntity {

    @Column(name = "assignment_code", unique = true, length = 50)
    private String assignmentCode;

    @Column(name = "description", length = 255)
    private String description;

    @Column(name = "start_date")
    private LocalDate startDate;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "registered_by_user_id",
        foreignKey = @ForeignKey(name = "fk_user_role_assignment_registered_by"))
    private User registeredBy;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false,
        foreignKey = @ForeignKey(name = "fk_user_role_assignment_user"))
    private User user;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "hospital_id",
        foreignKey = @ForeignKey(name = "fk_user_role_assignment_hospital"))
    private Hospital hospital;

    @ManyToOne(fetch = FetchType.EAGER, optional = false)
    @JoinColumn(name = "role_id", nullable = false,
        foreignKey = @ForeignKey(name = "fk_user_role_assignment_role"))
    private Role role;

    @Column(name = "assigned_at", nullable = false)
    private LocalDateTime assignedAt;

    @Builder.Default
    @Column(name = "is_active", nullable = false)
    private Boolean active = true;

    @Column(name = "confirmation_code", length = 16)
    private String confirmationCode;

    @Column(name = "confirmation_sent_at")
    private LocalDateTime confirmationSentAt;

    @Column(name = "activation_sms_accepted_at")
    private LocalDateTime activationSmsAcceptedAt;

    @Column(name = "confirmation_verified_at")
    private LocalDateTime confirmationVerifiedAt;

    /**
     * V758: when the holder accepted this row, kept while a new code waits for them. Without it a new code erased the
     * only trace that they ever worked here, and the hospital could no longer act on the person's row.
     */
    @Column(name = "previously_verified_at")
    private LocalDateTime previouslyVerifiedAt;

    /** A verification that starts over keeps the date of the one before. */
    public void setConfirmationVerifiedAt(LocalDateTime verifiedAt) {
        if (verifiedAt == null && confirmationVerifiedAt != null) {
            previouslyVerifiedAt = confirmationVerifiedAt;
        }
        confirmationVerifiedAt = verifiedAt;
    }

    /** The holder accepted this row, now or before its present code was issued. */
    public boolean everVerified() {
        return confirmationVerifiedAt != null || previouslyVerifiedAt != null;
    }

    // No password is kept here in any form. The legacy temp_plain_password
    // column is no longer mapped; V366 emptied it and V367 keeps it empty.
    // A first password is issued, hashed, when the code is confirmed
    // (UserRoleHospitalAssignmentServiceImpl#verifyAssignmentByCode).

    @PrePersist
    protected void onAssign() {
        if (assignedAt == null) {
            assignedAt = LocalDateTime.now();
        }
        validateBusinessRules();
        // QA D789, the BACKSTOP for a new row only: every service entry point
        // refuses first (FacilityAssignmentGuard.requireOpenForAssignment). An
        // existing row at a hospital archived since may still be switched off.
        com.example.hms.security.provider.FacilityAssignmentGuard.requireOpenForAssignment(hospital);
    }

    @PreUpdate
    protected void onUpdateAssign() {
        validateBusinessRules();
    }

    private void validateBusinessRules() {
        if (role == null) return;

        // Prefer role code; fall back to name
        String raw = (role.getCode() != null && !role.getCode().isBlank())
            ? role.getCode()
            : role.getName();
        String roleKey = raw == null ? "" : raw.trim().toUpperCase();

        // SUPER_ADMIN / SYSTEM_ADMIN must be global (no hospital)
        boolean isGlobalOnlyRole = "ROLE_SUPER_ADMIN".equals(roleKey) || "SYSTEM_ADMIN".equals(roleKey);
        if (Boolean.TRUE.equals(active) && isGlobalOnlyRole && hospital != null) {
            throw new IllegalStateException("Super Admins must not be assigned to a hospital (global only).");
        }

        // Provider plan §3.2, the BACKSTOP only: the control is the 400 that
        // FacilityAssignmentGuard raises before anything is saved. A throw here
        // surfaces as a 500, which the multi-scope loop cannot record as a
        // per-hospital failure. Unlike the rule above it fires whatever
        // `active` says: an inactive incompatible row could be switched on later.
        if (hospital != null && !RoleFacilityCompatibility.isCompatible(roleKey, hospital.getFacilityType())) {
            throw new IllegalStateException("This role cannot be held at this kind of facility.");
        }
    }
}
