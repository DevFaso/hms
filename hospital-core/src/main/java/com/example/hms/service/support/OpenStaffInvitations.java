package com.example.hms.service.support;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import com.example.hms.enums.StaffInvitationStatus;
import com.example.hms.model.StaffInvitation;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.repository.StaffInvitationRepository;
import com.example.hms.service.AuditEventLogService;
import com.example.hms.utility.TransactionCallbacks;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Review of #1842: a role taken away at a hospital is not given back by an invitation sent before. The invitations to
 * it that are still open are withdrawn with it; one sent afterwards is the administrator's new decision.
 */
@Component
@RequiredArgsConstructor
public class OpenStaffInvitations {

    private static final String ENTITY_TYPE = "STAFF_INVITATION";

    private final StaffInvitationRepository invitations;
    private final AuditEventLogService auditEventLogService;

    /**
     * Withdraws what is open to the roles of {@code rows}. To be called before the rows change: an acceptance locks its
     * invitation first and the row next, and so does this. One its person declined is withdrawn alike, as when an
     * administrator withdraws it: the hospital's list says nothing about the answer.
     */
    @Transactional
    public void withdrawFor(Collection<UserRoleHospitalAssignment> rows, UUID actorId) {
        LocalDateTime now = LocalDateTime.now();
        for (UserRoleHospitalAssignment row : rows) {
            if (row.getUser() == null || row.getHospital() == null || row.getRole() == null) {
                continue;
            }
            UUID hospitalId = row.getHospital().getId();
            List<StaffInvitation> open = invitations.findOpenForClosing(row.getUser().getId(), hospitalId,
                row.getRole().getId(), now);
            for (StaffInvitation invitation : open) {
                invitation.setStatus(StaffInvitationStatus.WITHDRAWN);
                invitation.setWithdrawnByUserId(actorId);
                UUID id = invitation.getId();
                TransactionCallbacks.afterCommit(() -> auditEventLogService.logEvent(AuditEventRequestDTO.builder()
                    .eventType(AuditEventType.STAFF_INVITATION_WITHDRAWN)
                    .status(AuditStatus.SUCCESS)
                    .userId(actorId)
                    .hospitalId(hospitalId)
                    .entityType(ENTITY_TYPE)
                    .resourceId(id.toString())
                    .eventDescription("Staff invitation withdrawn with the role it was for")
                    .details(Map.of("invitationId", id.toString()))
                    .build()));
            }
            invitations.saveAll(open);
        }
    }
}
