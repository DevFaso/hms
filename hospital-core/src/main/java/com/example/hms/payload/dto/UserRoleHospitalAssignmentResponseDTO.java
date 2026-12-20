package com.example.hms.payload.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

@Getter @Setter
@NoArgsConstructor @AllArgsConstructor @Builder
@JsonInclude(JsonInclude.Include.NON_NULL)
public class UserRoleHospitalAssignmentResponseDTO {

    /**
     * Delivery outcome of the re-sent activation notifications (regenerate
     * with resendNotifications=true). Null when nothing was sent.
     */
    private java.util.List<NotificationDeliveryStatusDTO> activationDelivery;

    /**
     * R112-K3-02: the last activation-message outcome per channel, kept since the registration or the last
     * re-send (V716). Set on the listing for an invitation still waiting for its code; null otherwise.
     */
    private java.util.List<ActivationDeliveryStateDTO> lastActivationDelivery;
    /**
     * A registrar's confirmation of a never-used account that no e-mail or SMS
     * can reach: its username and first (temporary) password, in this response
     * only, for the registrar to hand over. Never stored in clear, never sent.
     */
    private String temporaryUsername;
    private String temporaryPassword;
    private UUID id;
    private String assignmentCode;

    private UUID userId;
    private String userEmail;
    private String userName;

    private UUID hospitalId;
    private String hospitalName;
    private String hospitalCode;
    private String hospitalAddress;
    private String hospitalPhone;
    private String hospitalLicenseNumber;

    private UUID roleId;
    private String roleName;
    private String roleCode;
    private String code;
    private boolean active;
    private LocalDateTime assignedAt;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    private LocalDate startDate;

    private LocalDateTime confirmationSentAt;
    private LocalDateTime confirmationVerifiedAt;
    private boolean confirmationVerified;

    private UUID registeredByUserId;
    private String registeredByUserName;
    private String registeredByUserPhone;

    private String profileCompletionUrl;
    private String assignerConfirmationUrl;
    private List<String> profileChecklist;

    /**
     * QA R107-07: the row actions the caller may take, decided by the rules
     * the endpoints refuse with. Absent on a response built for no caller
     * (a public view, an internal call); the portal then offers no action.
     */
    private java.util.Set<AssignmentAction> availableActions;
}

