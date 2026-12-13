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

    private final PhoneVerificationService verification;
    private final com.example.hms.repository.UserRepository users;
    private final com.example.hms.repository.PatientRepository patients;

    public record PhoneState(String phoneNumber, UUID challengeId, String deliveryMessage) {
        public PhoneState(String phoneNumber, UUID challengeId) {
            this(phoneNumber, challengeId, null);
        }
    }

    @Transactional(readOnly = true)
    public String read(Authentication auth) {
        return accounts.getUserById(ownId(auth)).getPhoneNumber();
    }

    @Transactional
    public PhoneState update(Authentication auth, String requestedPhone) {
        UUID id = ownId(auth);
        User account = entities.find(User.class, id, LockModeType.PESSIMISTIC_WRITE);
        if (isClosed(account)) throw new ClientSafeAccessDeniedException(MessageUtil.resolve("access.denied"));
        String target = normalize(requestedPhone);
        var challenge = verification.requestAccountPhone(target, id, !taken(target, id));
        return new PhoneState(account.getPhoneNumber(), challenge.challengeId(), challenge.deliveryMessage());
    }

    @Transactional
    public PhoneState confirm(Authentication auth, String requestedPhone, UUID challenge, String code) {
        UUID id = ownId(auth);
        String target = normalize(requestedPhone);
        verification.confirmAccountPhone(challenge, code, id, target);
        User account = entities.find(User.class, id, LockModeType.PESSIMISTIC_WRITE);
        if (isClosed(account)) throw new ClientSafeAccessDeniedException(MessageUtil.resolve("access.denied"));
        if (taken(target, id)) throw unavailable();
        String previous = account.getPhoneNumber();
        try {
            accounts.updateUser(id, UpdateUserRequestDTO.builder().phoneNumber(target).build());
            account.setLoginVerifiedPhone(target);
            users.flush();
        } catch (org.springframework.dao.DataIntegrityViolationException conflict) {
            throw unavailable();
        }
        records.updateMyProfile(auth, PatientProfileUpdateDTO.builder().phoneNumberPrimary(target).build());
        entities.flush();
        if (previous != null && !previous.isBlank() && !previous.equals(target)) {
            verification.notifyPreviousNumber(previous);
        }
        return new PhoneState(target, null);
    }

    @Transactional
    public PhoneState requestCurrentVerification(Authentication auth) {
        UUID id = ownId(auth);
        User account = entities.find(User.class, id, LockModeType.PESSIMISTIC_WRITE);
        if (isClosed(account)) throw new ClientSafeAccessDeniedException(MessageUtil.resolve("access.denied"));
        String target = normalize(account.getPhoneNumber());
        var challenge = verification.requestAccountPhone(target, id, true);
        return new PhoneState(null, challenge.challengeId(), challenge.deliveryMessage());
    }

    @Transactional
    public void confirmCurrentVerification(Authentication auth, UUID challenge, String code) {
        UUID id = ownId(auth);
        User account = entities.find(User.class, id, LockModeType.PESSIMISTIC_WRITE);
        if (isClosed(account)) throw new ClientSafeAccessDeniedException(MessageUtil.resolve("access.denied"));
        String target = normalize(account.getPhoneNumber());
        verification.confirmAccountPhone(challenge, code, id, target);
        account.setLoginVerifiedPhone(target);
        users.saveAndFlush(account);
    }

    private boolean taken(String phone, UUID owner) {
        var forms = com.example.hms.utility.PhoneNumbers.accountLookupForms(phone);
        return users.existsByPhoneNumberInAndIdNot(forms, owner) || patients.phoneOnOtherRecord(forms, owner);
    }

    private static String normalize(String raw) {
        String phone = com.example.hms.utility.PhoneNumbers.toE164(raw, com.example.hms.utility.PhoneNumbers.DEFAULT_CALLING_CODE);
        if (phone == null) throw unavailable();
        return phone;
    }

    private static com.example.hms.exception.FieldBusinessException unavailable() {
        return new com.example.hms.exception.FieldBusinessException("phoneNumber", "patient.profile.phone.taken");
    }

    private static boolean isClosed(User account) {
        return account == null || !account.isActive() || account.isDeleted();
    }

    private UUID ownId(Authentication auth) {
        return authUtils.resolveUserId(auth).orElseThrow(() -> new ClientSafeAccessDeniedException(MessageUtil.resolve("access.denied")));
    }
}
