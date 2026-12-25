package com.example.hms.model;

import com.example.hms.enums.StaffInvitationStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * An invitation from a hospital admin to a person who already holds a staff account at another hospital (V755,
 * owner decision 2026-12-22). Nothing is granted until the invited person accepts from their own account.
 *
 * <p>One row per invitation request, whether or not an eligible account matched: {@link #inviteeUserId} is
 * {@code null} when nothing did, and such a row can only expire. Nothing the admin typed is stored. The scope
 * columns are plain ids, so the scheduled sweeps read and write the row without touching a lazy association.
 */
@Entity
@Table(
    name = "staff_invitations",
    schema = "\"security\"",
    indexes = {
        @Index(name = "idx_staff_invitations_hospital", columnList = "hospital_id, created_at"),
        @Index(name = "idx_staff_invitations_invitee", columnList = "invitee_user_id, status"),
        @Index(name = "idx_staff_invitations_inviter", columnList = "invited_by_user_id, created_at")
    }
)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@EqualsAndHashCode(callSuper = true, onlyExplicitlyIncluded = true)
@ToString(onlyExplicitlyIncluded = true)
public class StaffInvitation extends BaseEntity {

    /** How long an invitation waits for its answer. */
    public static final int VALIDITY_DAYS = 7;

    @ToString.Include
    @Column(name = "hospital_id", nullable = false)
    private UUID hospitalId;

    @Column(name = "role_id", nullable = false)
    private UUID roleId;

    @Column(name = "department_id")
    private UUID departmentId;

    @Column(name = "invited_by_user_id", nullable = false)
    private UUID invitedByUserId;

    /** The only account that may answer; {@code null} when no eligible account matched. */
    @Column(name = "invitee_user_id")
    private UUID inviteeUserId;

    @ToString.Include
    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 16)
    private StaffInvitationStatus status;

    @Column(name = "expires_at", nullable = false)
    private LocalDateTime expiresAt;

    /** When the inviting hospital was told it expired; a declined one is told so too, on the same day. */
    @Column(name = "expiry_filed_at")
    private LocalDateTime expiryFiledAt;

    /** The admin of the inviting hospital who took it back. */
    @Column(name = "withdrawn_by_user_id")
    private UUID withdrawnByUserId;

    @Column(name = "notified_at")
    private LocalDateTime notifiedAt;

    @Column(name = "responded_at")
    private LocalDateTime respondedAt;

    @Column(name = "assignment_id")
    private UUID assignmentId;

    /** Still waiting for an answer at {@code now}. */
    public boolean isOpenAt(LocalDateTime now) {
        return status == StaffInvitationStatus.PENDING && expiresAt != null && expiresAt.isAfter(now);
    }
}
