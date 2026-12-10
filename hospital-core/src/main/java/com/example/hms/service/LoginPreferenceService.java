package com.example.hms.service;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ClientSafeAccessDeniedException;
import com.example.hms.model.User;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.payload.dto.credential.LoginPreferencesResponseDTO;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.security.EffectiveRoles;
import com.example.hms.security.LoginIdentifiers;
import com.example.hms.security.PrincipalUserIds;
import com.example.hms.utility.MessageUtil;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class LoginPreferenceService {
    private final UserRepository users;
    private final UserRoleHospitalAssignmentRepository assignments;
    private final AuditEventLogService audit;

    @Transactional(readOnly = true)
    public LoginPreferencesResponseDTO read(Authentication auth) {
        return view(requireOpen(auth, false));
    }

    @Transactional
    public LoginPreferencesResponseDTO update(Authentication auth, boolean emailEnabled, boolean phoneEnabled) {
        User user = requireOpen(auth, true);
        if (staff(user)) throw denied();
        LoginPreferencesResponseDTO current = view(user);
        if ((emailEnabled && !user.isLoginByEmail() && current.emailUnavailableReason() != null)
                || (phoneEnabled && !user.isLoginByPhone() && current.phoneUnavailableReason() != null)) {
            throw new BusinessException("login.preferences.unavailable");
        }
        if (emailEnabled != user.isLoginByEmail() || phoneEnabled != user.isLoginByPhone()) {
            user.setLoginByEmail(emailEnabled);
            user.setLoginByPhone(phoneEnabled);
            users.save(user);
            audit.logEvent(AuditEventRequestDTO.builder().userId(user.getId()).userName(user.getUsername())
                .eventType(AuditEventType.USER_UPDATE).entityType("USER").resourceId(user.getId().toString())
                .status(AuditStatus.SUCCESS).eventDescription("Own login choices updated: emailEnabled=" + emailEnabled
                    + ", phoneEnabled=" + phoneEnabled).build());
        }
        return view(user);
    }

    private User requireOpen(Authentication auth, boolean lock) {
        if (auth == null || !auth.isAuthenticated()
                || com.example.hms.security.context.ImpersonationContextHolder.isImpersonating()) throw denied();
        var id = PrincipalUserIds.of(auth).orElseThrow(LoginPreferenceService::denied);
        User user = (lock ? users.lockForNotificationPreferences(id) : users.findById(id))
            .orElseThrow(LoginPreferenceService::denied);
        var roles = EffectiveRoles.codes(user, assignments.findByUser(user));
        if (!user.isActive() || user.isDeleted() || !roles.contains(EffectiveRoles.ROLE_PATIENT)) throw denied();
        return user;
    }

    private boolean staff(User user) {
        return EffectiveRoles.codes(user, assignments.findByUser(user)).stream()
            .anyMatch(role -> !EffectiveRoles.ROLE_PATIENT.equalsIgnoreCase(role));
    }

    private LoginPreferencesResponseDTO view(User user) {
        if (staff(user)) return new LoginPreferencesResponseDTO(true, true, "STAFF", "STAFF");
        String emailReason = reason(user, true);
        String phoneReason = reason(user, false);
        return new LoginPreferencesResponseDTO(user.isLoginByEmail(), user.isLoginByPhone(), emailReason, phoneReason);
    }

    private String reason(User user, boolean emailEnabled) {
        String value = emailEnabled ? user.getEmail() : user.getPhoneNumber();
        if (value == null || value.isBlank()) return "MISSING";
        var candidates = LoginIdentifiers.candidates(users, value);
        if (candidates.size() != 1 || !user.getId().equals(candidates.getFirst().getId())) return "SHARED";
        if (!(emailEnabled ? LoginIdentifiers.emailVerified(user) : LoginIdentifiers.phoneVerified(user))) return "UNVERIFIED";
        return null;
    }

    private static ClientSafeAccessDeniedException denied() {
        return new ClientSafeAccessDeniedException(MessageUtil.resolve("access.denied"));
    }
}
