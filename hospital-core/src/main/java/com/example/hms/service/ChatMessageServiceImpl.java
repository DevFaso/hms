package com.example.hms.service;

import static com.example.hms.config.SecurityConstants.ROLE_DOCTOR;
import static com.example.hms.config.SecurityConstants.ROLE_MIDWIFE;
import static com.example.hms.config.SecurityConstants.ROLE_NURSE;
import static com.example.hms.config.SecurityConstants.ROLE_PATIENT;
import static com.example.hms.config.SecurityConstants.ROLE_SUPER_ADMIN;

import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.ChatMessageMapper;
import com.example.hms.model.ChatAttachment;
import com.example.hms.model.ChatMessage;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.payload.dto.ChatAttachmentDTO;
import com.example.hms.payload.dto.ChatConversationSummaryDTO;
import com.example.hms.payload.dto.ChatMessageRequestDTO;
import com.example.hms.payload.dto.ChatMessageResponseDTO;
import com.example.hms.repository.ChatAttachmentRepository;
import com.example.hms.repository.ChatMessageRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import org.springframework.security.access.AccessDeniedException;
import com.example.hms.security.HmsRoles;
import com.example.hms.security.PrincipalUserIds;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class ChatMessageServiceImpl implements ChatMessageService {
    private static final String ROLE_PREFIX = "ROLE_";
    private static final String USER_NOT_FOUND_KEY = "user.notfound";
    private static final String CONVERSATION_NOT_FOUND_KEY = "chat.conversation.notFound";
    private static final String TIMESTAMP_FIELD = "timestamp";

    /**
     * Messaging rules (2026-08-23 role audit, decision C3 — real-world
     * semantics). The old per-role target matrix denied any role it did not
     * enumerate, which silently locked pharmacists, radiologists, therapists
     * and the finance roles out of internal messaging. The real-world rules
     * are three, not a matrix:
     * <ul>
     *   <li>SUPER_ADMIN — everyone (bypass, unchanged)</li>
     *   <li>Staff ↔ staff — always allowed (hospital secure messaging)</li>
     *   <li>PATIENT boundary — a patient reaches only clinical care roles,
     *       and only clinical care roles reach a patient (unchanged)</li>
     * </ul>
     */
    private static final Set<String> CLINICAL_CARE_ROLES = Set.of(
        ROLE_DOCTOR, "ROLE_PHYSICIAN", "ROLE_SURGEON", ROLE_NURSE, ROLE_MIDWIFE
    );

    /**
     * Whether a patient may message this user: the same role test the send
     * path applies, shared so a picker (the portal care team, QA D115) never
     * offers a recipient whose send would be refused.
     */
    public static boolean holdsClinicalCareRole(User user) {
        return user != null && user.getUserRoles() != null && user.getUserRoles().stream()
            .filter(ur -> ur.getRole() != null && ur.getRole().getName() != null)
            .map(ur -> {
                String roleName = ur.getRole().getName();
                return roleName.startsWith(ROLE_PREFIX) ? roleName : ROLE_PREFIX + roleName;
            })
            .anyMatch(CLINICAL_CARE_ROLES::contains);
    }


    private static final int MAX_ATTACHMENTS_PER_MESSAGE = 4;
    private static final int MIN_AUDIO_DURATION_SECONDS = 1;
    private static final int MAX_AUDIO_DURATION_SECONDS = 90;

    private final ChatMessageRepository chatMessageRepository;
    private final UserRepository userRepository;
    private final StaffRepository staffRepository;
    private final ChatMessageMapper chatMessageMapper;
    private final UserRoleHospitalAssignmentRepository userRoleHospitalAssignmentRepository;
    private final com.example.hms.repository.HospitalRepository hospitalRepository;
    private final NotificationService notificationService;
    private final ChatAttachmentRepository chatAttachmentRepository;
    private final FileUploadService fileUploadService;
    private final com.example.hms.repository.PatientHospitalRegistrationRepository patientHospitalRegistrationRepository;
    private final ChatInBasketNotifier chatInBasketNotifier;
    private final org.springframework.context.ApplicationEventPublisher events;

    @Override
    @Transactional
    public ChatMessageResponseDTO sendMessage(ChatMessageRequestDTO dto, Locale locale) {
        boolean hasContent = dto.getContent() != null && !dto.getContent().isBlank();
        boolean hasAttachments = dto.getAttachments() != null && !dto.getAttachments().isEmpty();
        boolean namesRecipient = dto.getRecipientId() != null
            || (dto.getRecipientEmail() != null && !dto.getRecipientEmail().isBlank());
        // QA D877: refusals are bundle keys, read in the sender's language.
        // QA D1299 (round 28): an empty body named the message only, with no
        // field, and the recipient on the next press; both are named at once.
        com.example.hms.exception.RequiredFields.check()
            .require(namesRecipient, "recipientId", "chat.recipient.required")
            .require(hasContent || hasAttachments, "content", "chat.message.empty")
            .orThrow();

        UUID currentUserId = getCurrentUserId(); // Sender ID

        User sender = userRepository.findById(currentUserId)
            .orElseThrow(() -> new ResourceNotFoundException("chat.sender.notFound", currentUserId));

        // Resolve recipient by UUID or email
        User recipient;
        if (dto.getRecipientId() != null) {
            recipient = userRepository.findById(dto.getRecipientId())
                .orElseGet(() -> staffRepository.findById(dto.getRecipientId())
                    .map(Staff::getUser)
                    .orElseThrow(() -> new ResourceNotFoundException("chat.recipient.notFound", dto.getRecipientId())));
        } else if (dto.getRecipientEmail() != null && !dto.getRecipientEmail().isBlank()) {
            recipient = userRepository.findByEmail(dto.getRecipientEmail())
                .orElseThrow(() -> new ResourceNotFoundException("chat.recipient.notFound", dto.getRecipientEmail()));
        } else {
            // QA D1282: the refusal names the field, so the form can mark it.
            throw new com.example.hms.exception.FieldBusinessException("recipientId", "chat.recipient.required");
        }

        if (sender.getId().equals(recipient.getId())) {
            throw new IllegalArgumentException(com.example.hms.utility.MessageUtil.resolveOrRaw("chat.recipient.self"));
        }

        // QA D4320: chat recipients are limited to people the sender may message.
        // A recipient outside that set answers exactly as an unknown one does.
        requireReachableRecipient(sender, recipient,
            dto.getRecipientId() != null ? dto.getRecipientId() : dto.getRecipientEmail());

        // Enforce role-based messaging hierarchy. Sender roles are
        // read from SecurityContextHolder inside the validator; the sender
        // is passed for the patient/clinician shared-hospital check.
        validateMessageHierarchy(sender, recipient);

        // Check if sender is SUPER_ADMIN (skip hospital/assignment validation)
        boolean isSuperAdmin = isSuperAdminContext();

        UserRoleHospitalAssignment assignment = null;
        if (!isSuperAdmin) {
            // Resolve hospital by name when explicitly provided
            com.example.hms.model.Hospital hospital = null;
            if (dto.getHospitalName() != null && !dto.getHospitalName().isBlank()) {
                hospital = hospitalRepository.findByNameIgnoreCase(dto.getHospitalName())
                    .orElseThrow(() -> new ResourceNotFoundException("hospital.notFound", dto.getHospitalName()));
            }

            if (hospital != null) {
                // Hospital context provided: verify sender is assigned to that hospital
                validateSenderHospitalAssignment(sender.getId(), hospital.getId());
                // Attempt to resolve a specific role assignment when roleCode is given
                if (dto.getRoleCode() != null && !dto.getRoleCode().isBlank()) {
                    assignment = getSenderAssignment(sender.getId(), hospital.getId(), dto.getRoleCode());
                } else {
                    // No role code — find any active assignment for this user in the hospital
                    assignment = userRoleHospitalAssignmentRepository
                        .findFirstByUser_IdAndHospital_IdAndActiveTrue(sender.getId(), hospital.getId())
                        .orElse(null);
                }
            } else {
                // No hospital context provided — just ensure the sender is a legitimate active user
                if (!userRoleHospitalAssignmentRepository.existsByUserIdAndActiveTrue(sender.getId())) {
                    throw new AccessDeniedException("Sender has no active role assignment in the system.");
                }
                // assignment stays null — cross-hospital / general chat
            }
        }

        ChatMessage message = ChatMessage.builder()
            .sender(sender)
            .recipient(recipient)
            .content(dto.getContent())
            .sentAt(LocalDateTime.now())
            .assignment(assignment)
            .read(false)
            .build();

        ChatMessage saved = chatMessageRepository.save(message);

        List<ChatAttachment> persistedAttachments = persistAttachments(saved, dto.getAttachments(), sender.getId());

        // The bell entry is read by the RECIPIENT, so it is rendered in the
        // language they read it in, never the sender's (QA D665). QA D983: typed
        // CHAT_MESSAGE, so the bell labels it and opens the conversation.
        notificationService.createNotification("chat.newMessage.notification",
            new Object[]{(sender.getFirstName() + " " + sender.getLastName()).trim()},
            recipient.getUsername(), "CHAT_MESSAGE");

        // QA D4086: the message reaches the recipient's inbox, one item per conversation. A patient has no inbox.
        if (!isPatientOnly(recipient)) {
            chatInBasketNotifier.messageSent(sender.getId(),
                ((sender.getFirstName() == null ? "" : sender.getFirstName()) + " "
                    + (sender.getLastName() == null ? "" : sender.getLastName())).trim(),
                recipient.getId());
        } else {
            events.publishEvent(new PatientChatPush(recipient.getId(), sender.getId()));
        }

        return chatMessageMapper.toChatMessageResponseDTO(saved, persistedAttachments);
    }

    /**
     * Re-resolve each inbound attachment from its server-assigned storageKey, ignoring all
     * other client-supplied descriptor fields, and persist a row pointing at it. Client-supplied
     * publicUrl/displayName/contentType/sizeBytes/sha256 are recomputed from disk by
     * {@link FileUploadService#resolveChatAttachment}; durationSeconds is preserved only for
     * AUDIO with a 1..90 s clamp and forced null for PHOTO. The unique storage_key index races
     * are caught and turned into 400s.
     * <p>
     * Bounded by {@link #MAX_ATTACHMENTS_PER_MESSAGE} so a sender can't fan out an arbitrary
     * number of media rows under one chat send.
     */
    private List<ChatAttachment> persistAttachments(ChatMessage message, List<ChatAttachmentDTO> incoming, UUID senderId) {
        if (incoming == null || incoming.isEmpty()) {
            return List.of();
        }
        if (incoming.size() > MAX_ATTACHMENTS_PER_MESSAGE) {
            throw new IllegalArgumentException(
                com.example.hms.utility.MessageUtil.resolveOrRaw("chat.attachment.tooMany", MAX_ATTACHMENTS_PER_MESSAGE));
        }

        List<ChatAttachment> persisted = new ArrayList<>(incoming.size());
        for (ChatAttachmentDTO dto : incoming) {
            if (dto == null) {
                throw new IllegalArgumentException(com.example.hms.utility.MessageUtil.resolveOrRaw("chat.attachment.required"));
            }
            if (dto.getKind() == null) {
                throw new IllegalArgumentException(com.example.hms.utility.MessageUtil.resolveOrRaw("chat.attachment.kindRequired"));
            }
            FileUploadService.StoredFileDescriptor descriptor;
            try {
                fileUploadService.requireOwnChatUpload(dto.getStorageKey(), senderId);
                descriptor = fileUploadService.resolveChatAttachment(dto.getStorageKey(), dto.getKind());
            } catch (java.io.IOException ex) {
                throw new IllegalArgumentException(com.example.hms.utility.MessageUtil.resolveOrRaw("chat.attachment.unresolvable"), ex);
            }
            Integer duration = clampAudioDuration(dto.getKind(), dto.getDurationSeconds());
            if (chatAttachmentRepository.existsByStorageKey(descriptor.storageKey())) {
                throw new IllegalArgumentException(com.example.hms.utility.MessageUtil.resolveOrRaw("chat.attachment.alreadyLinked"));
            }
            ChatAttachment attachment = ChatAttachment.builder()
                .message(message)
                .kind(dto.getKind())
                .storageKey(descriptor.storageKey())
                .publicUrl(descriptor.publicUrl())
                .displayName(descriptor.displayName())
                .contentType(descriptor.contentType())
                .sizeBytes(descriptor.sizeBytes())
                .sha256(descriptor.sha256())
                .durationSeconds(duration)
                .build();
            try {
                persisted.add(chatAttachmentRepository.saveAndFlush(attachment));
            } catch (org.springframework.dao.DataIntegrityViolationException ex) {
                throw new IllegalArgumentException(com.example.hms.utility.MessageUtil.resolveOrRaw("chat.attachment.alreadyLinked"), ex);
            }
        }
        return persisted;
    }

    private Integer clampAudioDuration(com.example.hms.enums.ChatAttachmentKind kind, Integer durationSeconds) {
        if (kind == com.example.hms.enums.ChatAttachmentKind.PHOTO) {
            return null;
        }
        if (durationSeconds == null) {
            throw new IllegalArgumentException(com.example.hms.utility.MessageUtil.resolveOrRaw("chat.voiceMemo.durationRequired"));
        }
        if (durationSeconds < MIN_AUDIO_DURATION_SECONDS || durationSeconds > MAX_AUDIO_DURATION_SECONDS) {
            throw new IllegalArgumentException(com.example.hms.utility.MessageUtil.resolveOrRaw("chat.voiceMemo.durationRange",
                MIN_AUDIO_DURATION_SECONDS, MAX_AUDIO_DURATION_SECONDS));
        }
        return durationSeconds;
    }

    /** Batch-load attachments for a page of messages so the response avoids N+1. */
    private Map<UUID, List<ChatAttachment>> loadAttachmentsByMessage(Collection<ChatMessage> messages) {
        if (messages == null || messages.isEmpty()) {
            return Map.of();
        }
        List<UUID> ids = messages.stream()
            .map(ChatMessage::getId)
            .filter(java.util.Objects::nonNull)
            .toList();
        if (ids.isEmpty()) {
            return Map.of();
        }
        Map<UUID, List<ChatAttachment>> grouped = new HashMap<>();
        chatAttachmentRepository.findByMessage_IdInOrderByMessage_IdAscCreatedAtAsc(ids)
            .forEach(att -> grouped
                .computeIfAbsent(att.getMessage().getId(), k -> new ArrayList<>())
                .add(att));
        return grouped;
    }

    private boolean isSuperAdminContext() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null) return false;
        return authentication.getAuthorities().stream()
            .anyMatch(a -> ROLE_SUPER_ADMIN.equals(a.getAuthority()));
    }

    /**
     * Validates that the sender's role is allowed to message the recipient based on
     * the hospital role hierarchy. SUPER_ADMIN can message anyone. All other roles
     * must have at least one role that permits messaging at least one of the
     * recipient's roles.
     *
     * <p>The sender's roles are read from {@link SecurityContextHolder} (the
     * authenticated principal), not from a method argument — that's the source of
     * truth and avoids any drift between the User entity's persisted roles and the
     * caller's effective authorities. Sonar S1172 / Pattern 18 in
     * docs/SonarQubeInstructions.md.</p>
     */
    private void validateMessageHierarchy(User sender, User recipient) {
        // SUPER_ADMIN bypasses all hierarchy checks
        if (isSuperAdminContext()) {
            return;
        }

        // Collect sender role names from SecurityContext authorities
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        Set<String> senderRoles = auth.getAuthorities().stream()
            .map(a -> a.getAuthority())
            .collect(java.util.stream.Collectors.toSet());

        // Collect recipient role names from their user-role associations
        Set<String> recipientRoles = recipient.getUserRoles().stream()
            .filter(ur -> ur.getRole() != null)
            .map(ur -> {
                String roleName = ur.getRole().getName();
                return roleName.startsWith(ROLE_PREFIX) ? roleName : ROLE_PREFIX + roleName;
            })
            .collect(java.util.stream.Collectors.toSet());

        // Real-world rules (C3): staff-to-staff is always allowed; the only
        // boundary is the patient one — a patient reaches only clinical care
        // roles, and only clinical care roles reach a patient.
        boolean senderIsStaff = senderRoles.stream().anyMatch(ChatMessageServiceImpl::isStaffRole);
        boolean senderIsClinical = senderRoles.stream().anyMatch(CLINICAL_CARE_ROLES::contains);
        boolean recipientIsStaff = recipientRoles.stream().anyMatch(ChatMessageServiceImpl::isStaffRole);
        boolean recipientIsClinical = recipientRoles.stream().anyMatch(CLINICAL_CARE_ROLES::contains);

        boolean allowed = recipientIsStaff
            ? (senderIsStaff || recipientIsClinical)
            : senderIsClinical;

        // QA D197: a refusal is a 403, not a raw SecurityException (which answered 500).
        if (!allowed) {
            // QA D433: a refusal the sender can read, in their language.
            throw new com.example.hms.exception.ClientSafeAccessDeniedException(
                com.example.hms.utility.MessageUtil.resolveOrRaw("chat.send.roleNotPermitted"));
        }

        // QA D170: the patient boundary is also a relationship. A patient reaches a
        // clinician only at a hospital where the patient holds an active registration
        // and the clinician an active assignment; a clinician reaches a patient only
        // on the same terms.
        if (!senderIsStaff && recipientIsStaff) {
            requireSharedHospital(sender.getId(), recipient.getId());
        } else if (senderIsStaff && !recipientIsStaff) {
            requireSharedHospital(recipient.getId(), sender.getId());
        }
    }

    /**
     * Whether an authority makes its holder staff: one of the application's own
     * roles other than the patient one. Any other authority (an identity
     * provider's stock roles, for one) says nothing about who the holder is.
     */
    private static boolean isStaffRole(String authority) {
        return authority != null && !ROLE_PATIENT.equals(authority) && HmsRoles.isHmsRole(authority);
    }

    /**
     * QA D4320: a staff member reaches a colleague - somebody holding an active
     * role at a hospital where the sender holds one too - and can answer anybody
     * who wrote to them first. A platform administrator reaches everybody. The
     * patient boundary keeps its own, stricter rule ({@link #validateMessageHierarchy}).
     *
     * <p>Somebody who is staff somewhere and a patient somewhere else keeps the
     * care relationship of a patient: they reach a clinician of a hospital they are
     * registered at, and that clinician reaches them.
     *
     * <p>The refusal is the unknown-recipient one, with the identifier as it was
     * sent, so it tells the sender nothing about the account behind it.
     */
    private void requireReachableRecipient(User sender, User recipient, Object requested) {
        if (isSuperAdminContext()) {
            return;
        }
        boolean recipientIsStaff = recipient.getUserRoles().stream()
            .filter(ur -> ur.getRole() != null && ur.getRole().getName() != null)
            .map(ur -> ur.getRole().getName())
            .anyMatch(name -> isStaffRole(name.startsWith(ROLE_PREFIX) ? name : ROLE_PREFIX + name));
        boolean senderIsStaff = SecurityContextHolder.getContext().getAuthentication().getAuthorities().stream()
            .anyMatch(a -> isStaffRole(a.getAuthority()));
        if (!senderIsStaff || !recipientIsStaff) {
            return;
        }
        if (userRoleHospitalAssignmentRepository.sharesActiveHospital(sender.getId(), recipient.getId())
                || chatMessageRepository.existsBySender_IdAndRecipient_Id(recipient.getId(), sender.getId())
                || sharesCareHospital(sender.getId(), recipient.getId())
                || sharesCareHospital(recipient.getId(), sender.getId())) {
            return;
        }
        throw new ResourceNotFoundException("chat.recipient.notFound", requested);
    }

    /**
     * QA D170: the patient holds an active registration at a hospital where the
     * staff member holds an active assignment.
     */
    private boolean sharesCareHospital(UUID patientUserId, UUID staffUserId) {
        return patientHospitalRegistrationRepository.findByPatientUserIdAndActiveTrue(patientUserId)
            .stream()
            .map(r -> r.getHospital() == null ? null : r.getHospital().getId())
            .filter(java.util.Objects::nonNull)
            .distinct()
            .anyMatch(hospitalId -> userRoleHospitalAssignmentRepository
                .existsByUserIdAndHospitalIdAndActiveTrue(staffUserId, hospitalId));
    }

    private void requireSharedHospital(UUID patientUserId, UUID staffUserId) {
        if (!sharesCareHospital(patientUserId, staffUserId)) {
            throw new com.example.hms.exception.ClientSafeAccessDeniedException(
                com.example.hms.utility.MessageUtil.resolveOrRaw("chat.send.careTeamOnly"));
        }
    }

    private void validateSenderHospitalAssignment(UUID senderId, UUID hospitalId) {
        boolean exists = userRoleHospitalAssignmentRepository
            .existsByUserIdAndHospitalIdAndActiveTrue(senderId, hospitalId);
        if (!exists) {
            throw new AccessDeniedException("Sender is not assigned to the specified hospital.");
        }
    }

    private UserRoleHospitalAssignment getSenderAssignment(UUID userId, UUID hospitalId, String roleCode) {
        return userRoleHospitalAssignmentRepository
            .findByUserIdAndHospitalIdAndRole_CodeIgnoreCaseAndActiveTrue(userId, hospitalId, roleCode)
            .orElseThrow(() -> new ResourceNotFoundException("chat.roleAssignment.notFound", roleCode));
    }

    protected UUID getCurrentUserId() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()) {
            throw new SecurityException("Unauthorized: No authenticated user found");
        }

        // The one principal -> local user id rule: a password-path principal's
        // id, or the account the Keycloak filter verified for this request.
        return PrincipalUserIds.of(authentication)
            .orElseThrow(() -> new SecurityException("Invalid principal type in security context"));
    }

    @Override
    @Transactional(readOnly = true)
    public List<ChatMessageResponseDTO> getChatHistory(UUID user1Id, UUID user2Id, int page, int size, Locale locale) {
        requireCallerIsOneOf(user1Id, user2Id);
        User user1 = userRepository.findById(user1Id)
            .orElseThrow(() -> new ResourceNotFoundException(USER_NOT_FOUND_KEY, user1Id));
        User user2 = userRepository.findById(user2Id)
            .orElseThrow(() -> new ResourceNotFoundException(USER_NOT_FOUND_KEY, user2Id));

        Pageable pageable = PageRequest.of(page, size, Sort.by(TIMESTAMP_FIELD).descending());
        Page<ChatMessage> messages = chatMessageRepository.findChatBetweenUsers(user1, user2, pageable);

        Map<UUID, List<ChatAttachment>> attachmentsByMessage = loadAttachmentsByMessage(messages.getContent());
        return messages.stream()
            .map(m -> chatMessageMapper.toChatMessageResponseDTO(m, attachmentsByMessage))
            .toList();
    }

    @Override
    @Transactional
    public void markMessagesAsRead(UUID senderId, UUID recipientId, Locale locale) {
        // Only the recipient reads a message; nobody else may flip its read flag.
        requireCallerIsOneOf(recipientId, recipientId);
        User sender = userRepository.findById(senderId)
            .orElseThrow(() -> new ResourceNotFoundException(USER_NOT_FOUND_KEY, senderId));
        User recipient = userRepository.findById(recipientId)
            .orElseThrow(() -> new ResourceNotFoundException(USER_NOT_FOUND_KEY, recipientId));

        List<ChatMessage> messages = chatMessageRepository.findUnreadMessages(sender, recipient);
        messages.forEach(m -> m.setRead(true));
        chatMessageRepository.saveAll(messages);
        // QA D4086: the conversation is read, so its inbox item goes.
        chatInBasketNotifier.conversationRead(sender.getId(), recipient.getId());
    }

    /** A user whose only role is PATIENT: they read messages in the patient app, not in an inbox. */
    private static boolean isPatientOnly(User user) {
        if (user.getUserRoles() == null || user.getUserRoles().isEmpty()) {
            return false;
        }
        return user.getUserRoles().stream()
            .filter(ur -> ur.getRole() != null && ur.getRole().getName() != null)
            .map(ur -> {
                String roleName = ur.getRole().getName();
                return roleName.startsWith(ROLE_PREFIX) ? roleName : ROLE_PREFIX + roleName;
            })
            .allMatch(ROLE_PATIENT::equals);
    }

    @Override
    @Transactional(readOnly = true)
    public List<ChatMessageResponseDTO> searchMessages(UUID user1Id, UUID user2Id, String keyword, int page, int size) {
        requireCallerIsOneOf(user1Id, user2Id);
        Pageable pageable = PageRequest.of(page, size, Sort.by(TIMESTAMP_FIELD).descending());
        Page<ChatMessage> messages = chatMessageRepository
            .searchMessagesBetweenUsers(user1Id, user2Id, keyword, pageable);

        Map<UUID, List<ChatAttachment>> attachmentsByMessage = loadAttachmentsByMessage(messages.getContent());
        return messages.stream()
            .map(m -> chatMessageMapper.toChatMessageResponseDTO(m, attachmentsByMessage))
            .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<ChatMessageResponseDTO> getAllMessagesForUser(UUID userId, Boolean unread, int page, int size) {
        requireCallerIsOneOf(userId, userId);
        Pageable pageable = PageRequest.of(page, size, Sort.by(TIMESTAMP_FIELD).descending());
        Page<ChatMessage> messages;
        if (Boolean.TRUE.equals(unread)) {
            messages = chatMessageRepository.findAllUnreadMessagesForUser(userId, pageable);
        } else {
            messages = chatMessageRepository.findAllMessagesForUser(userId, pageable);
        }

        Map<UUID, List<ChatAttachment>> attachmentsByMessage = loadAttachmentsByMessage(messages.getContent());
        return messages.stream()
            .map(m -> chatMessageMapper.toChatMessageResponseDTO(m, attachmentsByMessage))
            .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<ChatConversationSummaryDTO> getUserConversations(UUID userId, int page, int size) {
        requireCallerIsOneOf(userId, userId);
        int offset = page * size;
        User currentUser = userRepository.findById(userId)
            .orElseThrow(() -> new ResourceNotFoundException(USER_NOT_FOUND_KEY, userId));

        List<Object[]> rawResults = chatMessageRepository.findLatestConversations(userId, size, offset);

        return rawResults.stream().map(row -> {
            // UUID messageId = (UUID) row[0]; // unused
            UUID senderId = (UUID) row[1];
            UUID recipientId = (UUID) row[2];
            String content = (String) row[3];
            LocalDateTime timestamp = row[4] instanceof java.sql.Timestamp ts
                    ? ts.toLocalDateTime()
                    : (LocalDateTime) row[4];
            boolean read = Boolean.TRUE.equals(row[5]);

            UUID otherUserId = senderId.equals(userId) ? recipientId : senderId;

            User otherUser = userRepository.findById(otherUserId)
                .orElseThrow(() -> new ResourceNotFoundException("user.notFound", otherUserId));

            int unreadCount = chatMessageRepository.countBySenderAndRecipientAndReadFalse(otherUser, currentUser);

            return ChatConversationSummaryDTO.builder()
                .conversationUserId(otherUser.getId())
                .conversationUserName(displayName(otherUser))
                .lastMessageContent(content)
                .lastMessageTimestamp(timestamp)
                .lastMessageRead(read)
                .unreadCount(unreadCount)
                .build();
        }).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<ChatMessageResponseDTO> getMessagesBySenderEmail(String email) {
        requireCallerIdentity(email, User::getEmail);
        List<ChatMessage> messages = chatMessageRepository.findBySenderEmail(email);
        return mapWithAttachments(messages);
    }

    @Override
    @Transactional(readOnly = true)
    public List<ChatMessageResponseDTO> getMessagesByRecipientEmail(String email) {
        requireCallerIdentity(email, User::getEmail);
        List<ChatMessage> messages = chatMessageRepository.findByRecipientEmail(email);
        return mapWithAttachments(messages);
    }

    @Override
    @Transactional(readOnly = true)
    public List<ChatMessageResponseDTO> getMessagesBySenderUsername(String username) {
        requireCallerIdentity(username, User::getUsername);
        List<ChatMessage> messages = chatMessageRepository.findBySenderUsername(username);
        return mapWithAttachments(messages);
    }

    @Override
    @Transactional(readOnly = true)
    public List<ChatMessageResponseDTO> getMessagesByRecipientUsername(String username) {
        requireCallerIdentity(username, User::getUsername);
        List<ChatMessage> messages = chatMessageRepository.findByRecipientUsername(username);
        return mapWithAttachments(messages);
    }

    /**
     * Chat content is readable by its two participants only (QA D301). The
     * read endpoints take user ids in the path; a caller who is not one of
     * them gets the same 404 as an unknown user, so ids reveal nothing about
     * who talks to whom. There is no role bypass: a super admin is not a
     * party to a private conversation either.
     */
    private void requireCallerIsOneOf(UUID first, UUID second) {
        UUID caller = getCurrentUserId();
        if (!caller.equals(first) && !caller.equals(second)) {
            // QA D433: still a 404 (no oracle), but it names the conversation,
            // not "user not found" with an id the caller never asked about.
            throw new ResourceNotFoundException(CONVERSATION_NOT_FOUND_KEY);
        }
    }

    /** The by-email / by-username lookups answer for the caller's own address only (QA D301/D343). */
    private void requireCallerIdentity(String requested, java.util.function.Function<User, String> attribute) {
        UUID caller = getCurrentUserId();
        String own = userRepository.findById(caller).map(attribute).orElse(null);
        if (requested == null || own == null || !own.equalsIgnoreCase(requested.trim())) {
            throw new ResourceNotFoundException(CONVERSATION_NOT_FOUND_KEY);
        }
    }

    private static String displayName(User user) {
        String name = java.util.stream.Stream.of(user.getFirstName(), user.getLastName())
            .filter(part -> part != null && !part.isBlank())
            .collect(java.util.stream.Collectors.joining(" "));
        return name.isBlank() ? user.getUsername() : name;
    }

    private List<ChatMessageResponseDTO> mapWithAttachments(List<ChatMessage> messages) {
        Map<UUID, List<ChatAttachment>> attachmentsByMessage = loadAttachmentsByMessage(messages);
        return messages.stream()
            .map(m -> chatMessageMapper.toChatMessageResponseDTO(m, attachmentsByMessage))
            .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public ChatAttachmentPayload downloadAttachment(UUID attachmentId, String requesterUsername) {
        ChatAttachment attachment = chatAttachmentRepository.findById(attachmentId)
            .orElseThrow(() -> new ResourceNotFoundException("chat.attachment.notFound", attachmentId));
        ChatMessage message = attachment.getMessage();
        // Participant gate: only the carrying message's two parties may
        // read the bytes. Everyone else — including other staff at the
        // same hospital — collapses to not-found, so attachment ids
        // reveal nothing about who talks to whom.
        boolean participant = message != null && requesterUsername != null
            && ((message.getSender() != null
                    && requesterUsername.equals(message.getSender().getUsername()))
                || (message.getRecipient() != null
                    && requesterUsername.equals(message.getRecipient().getUsername())));
        if (!participant) {
            throw new ResourceNotFoundException("chat.attachment.notFound", attachmentId);
        }
        String contentType = attachment.getContentType() != null
            ? attachment.getContentType() : "application/octet-stream";
        String displayName = attachment.getDisplayName() != null
            ? attachment.getDisplayName() : "attachment";
        // Opened last: nothing after it can throw and leave the stream open.
        return new ChatAttachmentPayload(new com.example.hms.storage.StoredObjectResource(
            fileUploadService.openStoredFile(attachment.getStorageKey(), "chat-attachments")),
            contentType, displayName);
    }
}
