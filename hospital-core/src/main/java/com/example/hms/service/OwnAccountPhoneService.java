package com.example.hms.service;

import com.example.hms.controller.support.ControllerAuthUtils;
import com.example.hms.exception.ClientSafeAccessDeniedException;
import com.example.hms.model.User;
import com.example.hms.payload.dto.UpdateUserRequestDTO;
import com.example.hms.payload.dto.portal.PatientProfileUpdateDTO;
import com.example.hms.utility.MessageUtil;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class OwnAccountPhoneService {
    private final ControllerAuthUtils authUtils;
    private final UserService accounts;
    private final PatientPortalService records;
    private final EntityManager entities;

    @Transactional(readOnly = true)
    public String read(Authentication auth) {
        return accounts.getUserById(ownId(auth)).getPhoneNumber();
    }

    @Transactional
    public String update(Authentication auth, String requestedPhone) {
        UUID id = ownId(auth);
        // Serialize mobile changes for this account before touching either record.
        requireOpen(entities.find(User.class, id, LockModeType.PESSIMISTIC_WRITE));
        String phone = accounts.updateUser(id, UpdateUserRequestDTO.builder()
                .phoneNumber(requestedPhone).build()).getPhoneNumber();
        records.updateMyProfile(auth, PatientProfileUpdateDTO.builder().phoneNumberPrimary(phone).build());
        return phone;
    }

    private static void requireOpen(User account) {
        if (account == null || !account.isActive() || account.isDeleted()) {
            throw new ClientSafeAccessDeniedException(MessageUtil.resolve("access.denied"));
        }
    }

    private UUID ownId(Authentication auth) {
        return authUtils.resolveUserId(auth).orElseThrow(() -> new ClientSafeAccessDeniedException(MessageUtil.resolve("access.denied")));
    }
}
