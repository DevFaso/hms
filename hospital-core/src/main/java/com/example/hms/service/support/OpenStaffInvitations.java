package com.example.hms.service.support;

import com.example.hms.enums.StaffInvitationStatus;
import com.example.hms.exception.ConflictException;
import com.example.hms.model.StaffInvitation;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.repository.StaffInvitationRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.utility.MessageUtil;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * Review of #1842: a role taken away at a hospital is not given back by an invitation sent before. The invitations to
 * it that are still open are closed with it; one sent afterwards is the administrator's new decision.
 */
@Component
@RequiredArgsConstructor
public class OpenStaffInvitations {

    private final StaffInvitationRepository invitations;
    private final UserRoleHospitalAssignmentRepository assignments;
    private final EntityManager entityManager;

    /**
     * Closes what is open to the roles of {@code rows}, then reads those rows again, locked. To be called before they
     * change, and before deciding on them: an acceptance locks its invitation first and the row next, and so does this,
     * so one that was being saved is seen here as it ended.
     *
     * <p>Stored as a declined one, without an answer date and with who closed it: the hospital goes on reading it as
     * waiting, then expired, and nothing is written in its journal, since either would say whose invitation it was.
     */
    @Transactional
    public void closeFor(Collection<UserRoleHospitalAssignment> rows, UUID actorId) {
        LocalDateTime now = LocalDateTime.now();
        List<UserRoleHospitalAssignment> ordered = rows.stream()
            .filter(row -> row.getId() != null)
            .sorted(Comparator.comparing(row -> row.getId().toString()))
            .toList();
        for (UserRoleHospitalAssignment row : ordered) {
            if (row.getUser() == null || row.getHospital() == null || row.getRole() == null) {
                continue;
            }
            List<StaffInvitation> open = invitations.findOpenForClosing(row.getUser().getId(), row.getHospital().getId(),
                row.getRole().getId(), now);
            for (StaffInvitation invitation : open) {
                invitation.setStatus(StaffInvitationStatus.DECLINED);
                invitation.setWithdrawnByUserId(actorId);
            }
            invitations.saveAll(open);
        }
        for (UserRoleHospitalAssignment row : ordered) {
            Place before = Place.of(row);
            // The row alone, then its content: a locking read that joins its role finds nothing when the role just changed.
            boolean there = assignments.lockRow(row.getId()).isPresent();
            if (there) {
                entityManager.refresh(row);
            }
            if (!there || !before.equals(Place.of(row))) {
                // Deleted, given to somebody else, moved or changed meanwhile: the caller was allowed to act on the row as it was.
                throw new ConflictException(MessageUtil.resolveOrRaw("concurrent.modification"));
            }
        }
    }

    /** Whose role it is, which one and where: what the caller's right to act on the row was decided on. */
    private record Place(UUID userId, UUID hospitalId, UUID roleId) {
        static Place of(UserRoleHospitalAssignment row) {
            return new Place(row.getUser() == null ? null : row.getUser().getId(),
                row.getHospital() == null ? null : row.getHospital().getId(),
                row.getRole() == null ? null : row.getRole().getId());
        }
    }
}
