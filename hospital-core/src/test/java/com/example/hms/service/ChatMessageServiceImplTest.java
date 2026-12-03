package com.example.hms.service;

import com.example.hms.enums.ChatAttachmentKind;
import com.example.hms.mapper.ChatMessageMapper;
import com.example.hms.model.ChatAttachment;
import com.example.hms.model.ChatMessage;
import com.example.hms.model.Role;
import com.example.hms.model.User;
import com.example.hms.model.UserRole;
import com.example.hms.model.UserRoleId;
import com.example.hms.payload.dto.ChatAttachmentDTO;
import com.example.hms.payload.dto.ChatMessageRequestDTO;
import com.example.hms.payload.dto.ChatMessageResponseDTO;
import com.example.hms.repository.ChatAttachmentRepository;
import com.example.hms.repository.ChatMessageRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.context.MessageSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.example.hms.repository.PatientRepository;
import com.example.hms.service.i18n.PatientLocaleResolver;

class ChatMessageServiceImplTest {
    @Mock private ChatMessageRepository chatMessageRepository;
    @Mock private UserRepository userRepository;
    @Mock private HospitalRepository hospitalRepository;
    @Mock private UserRoleHospitalAssignmentRepository userRoleHospitalAssignmentRepository;
    @Mock private ChatMessageMapper chatMessageMapper;
    @Mock private MessageSource messageSource;
    @Mock private NotificationService notificationService;
    @Mock private ChatAttachmentRepository chatAttachmentRepository;
    @Mock private FileUploadService fileUploadService;
    @Mock private PatientRepository patientRepository;
    @Mock private PatientLocaleResolver patientLocaleResolver;
    @Mock private com.example.hms.repository.PatientHospitalRegistrationRepository patientHospitalRegistrationRepository;
    @Mock private org.springframework.context.ApplicationEventPublisher events;
    @Mock private ChatInBasketNotifier chatInBasketNotifier;

    @InjectMocks
    private ChatMessageServiceImpl chatMessageService;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        // QA D877: refusals are bundle keys now; resolve them as a request would.
        com.example.hms.utility.MessageUtil.setMessageSource(com.example.hms.i18n.TestMessageSources.bundles());
        org.springframework.context.i18n.LocaleContextHolder.setLocale(java.util.Locale.ENGLISH);
        // QA D4320: by default the two people of a test are colleagues at one hospital.
        when(userRoleHospitalAssignmentRepository.sharesActiveHospital(any(), any())).thenReturn(true);
    }

    /** QA D4320: chat recipients are limited to people the sender may message. */
    @Test
    void sendMessage_refusesAStaffRecipientWhoIsNoColleague_asAnUnknownOne_D4320() {
        UUID senderId = UUID.randomUUID();
        UUID recipientId = UUID.randomUUID();
        User sender = new User();
        sender.setId(senderId);
        User recipient = userWithRole(recipientId, "ROLE_DOCTOR");
        recipient.setFirstName("Awa");
        recipient.setLastName("Traore");
        when(userRepository.findById(senderId)).thenReturn(Optional.of(sender));
        when(userRepository.findByEmail("awa@hopital-b.test")).thenReturn(Optional.of(recipient));
        when(userRepository.findByEmail("nobody@nowhere.test")).thenReturn(Optional.empty());
        when(userRoleHospitalAssignmentRepository.existsByUserIdAndActiveTrue(senderId)).thenReturn(true);
        when(userRoleHospitalAssignmentRepository.sharesActiveHospital(senderId, recipientId)).thenReturn(false);
        setSecurityContext("ROLE_NURSE");
        ChatMessageServiceImpl service = spy(chatMessageService);
        doReturn(senderId).when(service).getCurrentUserId();

        String unknown = assertThrows(com.example.hms.exception.ResourceNotFoundException.class,
            () -> service.sendMessage(ChatMessageRequestDTO.builder()
                .recipientEmail("nobody@nowhere.test").content("x").build(), Locale.ENGLISH)).getMessage();
        com.example.hms.exception.ResourceNotFoundException refusal = assertThrows(
            com.example.hms.exception.ResourceNotFoundException.class,
            () -> service.sendMessage(ChatMessageRequestDTO.builder()
                .recipientEmail("awa@hopital-b.test").content("x").build(), Locale.ENGLISH));

        // The same answer as for an address nobody holds, and nothing about the account behind it.
        assertThat(refusal.getMessage()).isEqualTo(unknown.replace("nobody@nowhere.test", "awa@hopital-b.test"));
        assertThat(refusal.getMessage()).doesNotContain("Awa").doesNotContain("Traore");
        verify(chatMessageRepository, never()).save(any(ChatMessage.class));
        verify(notificationService, never()).createNotification(any(), any(), any(), any());
    }

    @Test
    void sendMessage_refusesAPlatformAdministratorAsRecipient_unlessAnsweringThem_D4320() {
        UUID senderId = UUID.randomUUID();
        UUID adminId = UUID.randomUUID();
        User sender = new User();
        sender.setId(senderId);
        User admin = userWithRole(adminId, "ROLE_SUPER_ADMIN");
        when(userRepository.findById(senderId)).thenReturn(Optional.of(sender));
        when(userRepository.findById(adminId)).thenReturn(Optional.of(admin));
        when(userRoleHospitalAssignmentRepository.existsByUserIdAndActiveTrue(senderId)).thenReturn(true);
        when(userRoleHospitalAssignmentRepository.sharesActiveHospital(senderId, adminId)).thenReturn(false);
        when(chatMessageRepository.save(any(ChatMessage.class))).thenAnswer(inv -> inv.getArgument(0));
        when(chatMessageMapper.toChatMessageResponseDTO(any(ChatMessage.class), any(java.util.Collection.class)))
            .thenReturn(ChatMessageResponseDTO.builder().build());
        setSecurityContext("ROLE_NURSE");
        ChatMessageServiceImpl service = spy(chatMessageService);
        doReturn(senderId).when(service).getCurrentUserId();
        ChatMessageRequestDTO dto = ChatMessageRequestDTO.builder().recipientId(adminId).content("x").build();

        assertThrows(com.example.hms.exception.ResourceNotFoundException.class,
            () -> service.sendMessage(dto, Locale.ENGLISH));
        verify(chatMessageRepository, never()).save(any(ChatMessage.class));

        // Once the administrator has written to the nurse, the nurse may answer.
        when(chatMessageRepository.existsBySender_IdAndRecipient_Id(adminId, senderId)).thenReturn(true);
        assertNotNull(service.sendMessage(dto, Locale.ENGLISH));
    }

    @Test
    void sendMessage_aPlatformAdministratorReachesAnybody_D4320() {
        UUID senderId = UUID.randomUUID();
        UUID recipientId = UUID.randomUUID();
        User sender = new User();
        sender.setId(senderId);
        User recipient = userWithRole(recipientId, "ROLE_DOCTOR");
        when(userRepository.findById(senderId)).thenReturn(Optional.of(sender));
        when(userRepository.findById(recipientId)).thenReturn(Optional.of(recipient));
        when(userRoleHospitalAssignmentRepository.sharesActiveHospital(any(), any())).thenReturn(false);
        when(chatMessageRepository.save(any(ChatMessage.class))).thenAnswer(inv -> inv.getArgument(0));
        when(chatMessageMapper.toChatMessageResponseDTO(any(ChatMessage.class), any(java.util.Collection.class)))
            .thenReturn(ChatMessageResponseDTO.builder().build());
        setSecurityContext("ROLE_SUPER_ADMIN");
        ChatMessageServiceImpl service = spy(chatMessageService);
        doReturn(senderId).when(service).getCurrentUserId();

        assertNotNull(service.sendMessage(
            ChatMessageRequestDTO.builder().recipientId(recipientId).content("x").build(), Locale.ENGLISH));
    }

    /** QA D4086: a chat message reaches a staff recipient's inbox; a patient, who has no inbox, gets no item. */
    @Test
    void sendMessage_filesAnInboxItemForAStaffRecipient_notForAPatient_D4086() {
        UUID senderId = UUID.randomUUID();
        UUID doctorId = UUID.randomUUID();
        UUID patientId = UUID.randomUUID();
        User sender = new User();
        sender.setId(senderId);
        sender.setFirstName("Awa");
        sender.setLastName("Ouedraogo");
        when(userRepository.findById(senderId)).thenReturn(Optional.of(sender));
        when(userRepository.findById(doctorId)).thenReturn(Optional.of(userWithRole(doctorId, "ROLE_DOCTOR")));
        when(userRepository.findById(patientId)).thenReturn(Optional.of(userWithRole(patientId, "ROLE_PATIENT")));
        when(chatMessageRepository.save(any(ChatMessage.class))).thenAnswer(inv -> inv.getArgument(0));
        when(chatMessageMapper.toChatMessageResponseDTO(any(ChatMessage.class), any(java.util.Collection.class)))
            .thenReturn(ChatMessageResponseDTO.builder().build());
        setSecurityContext("ROLE_SUPER_ADMIN");
        ChatMessageServiceImpl service = spy(chatMessageService);
        doReturn(senderId).when(service).getCurrentUserId();

        service.sendMessage(ChatMessageRequestDTO.builder().recipientId(doctorId).content("x").build(), Locale.ENGLISH);
        verify(chatInBasketNotifier).messageSent(senderId, "Awa Ouedraogo", doctorId);

        service.sendMessage(ChatMessageRequestDTO.builder().recipientId(patientId).content("x").build(), Locale.ENGLISH);
        verify(chatInBasketNotifier, never()).messageSent(any(), any(), org.mockito.ArgumentMatchers.eq(patientId));
        verify(events).publishEvent(new PatientChatPush(patientId, senderId));
        verify(events, never()).publishEvent(new PatientChatPush(doctorId, senderId));
    }

    /** QA D4086: reading the conversation clears its inbox item. */
    @Test
    void markMessagesAsRead_clearsTheConversationsInboxItem_D4086() {
        UUID senderId = UUID.randomUUID();
        UUID recipientId = UUID.randomUUID();
        User sender = userWithRole(senderId, "ROLE_NURSE");
        User recipient = userWithRole(recipientId, "ROLE_DOCTOR");
        when(userRepository.findById(senderId)).thenReturn(Optional.of(sender));
        when(userRepository.findById(recipientId)).thenReturn(Optional.of(recipient));
        when(chatMessageRepository.findUnreadMessages(sender, recipient)).thenReturn(List.of());
        setSecurityContext("ROLE_DOCTOR");
        ChatMessageServiceImpl service = spy(chatMessageService);
        doReturn(recipientId).when(service).getCurrentUserId();

        service.markMessagesAsRead(senderId, recipientId, Locale.ENGLISH);

        verify(chatInBasketNotifier).conversationRead(senderId, recipientId);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        com.example.hms.utility.MessageUtil.setMessageSource(null);
        org.springframework.context.i18n.LocaleContextHolder.resetLocaleContext();
    }

    private void setSecurityContext(String role) {
        var auth = new UsernamePasswordAuthenticationToken(
            "user", "pass",
            List.of(new SimpleGrantedAuthority(role))
        );
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    private User userWithRole(UUID id, String roleName) {
        User user = new User();
        user.setId(id);
        Role role = new Role();
        role.setId(UUID.randomUUID());
        role.setName(roleName);
        role.setCode(roleName);
        UserRole ur = UserRole.builder()
            .id(new UserRoleId(id, role.getId()))
            .user(user)
            .role(role)
            .build();
        user.getUserRoles().add(ur);
        return user;
    }

    /** QA D1299 (round 28): an empty body names the recipient and the message, in one refusal. */
    @Test
    void sendMessage_emptyBody_namesTheRecipientAndTheMessage_D1299() {
        ChatMessageRequestDTO dto = new ChatMessageRequestDTO();
        assertThatThrownBy(() -> chatMessageService.sendMessage(dto, Locale.FRENCH))
            .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class,
                refusal -> assertThat(refusal.getFieldErrors())
                    .containsOnlyKeys("recipientId", "content"));
        dto.setContent("Bonjour");
        assertThatThrownBy(() -> chatMessageService.sendMessage(dto, Locale.FRENCH))
            .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class,
                refusal -> assertThat(refusal.getFieldErrors())
                    .containsOnlyKeys("recipientId"));
    }

    @Test
    void sendMessage_shouldThrowIfRecipientIsSender() {
        UUID senderId = UUID.randomUUID();
        User sender = new User();
        sender.setId(senderId);
        sender.setEmail("test@example.com");
        when(userRepository.findById(senderId)).thenReturn(Optional.of(sender));
        when(userRepository.findByEmail("test@example.com")).thenReturn(Optional.of(sender));
        ChatMessageRequestDTO dto = new ChatMessageRequestDTO();
        dto.setRecipientEmail("test@example.com");
        dto.setHospitalName("General Hospital");
        dto.setRoleCode("ROLE_RECEPTIONIST");
        dto.setContent("Hello!");
        // Simulate current user
        ChatMessageServiceImpl service = spy(chatMessageService);
        doReturn(senderId).when(service).getCurrentUserId();
        assertThrows(IllegalArgumentException.class, () -> service.sendMessage(dto, Locale.ENGLISH));
    }

    @Test
    void sendMessage_shouldThrowIfRecipientNotFound() {
        UUID senderId = UUID.randomUUID();
        User sender = new User();
        sender.setId(senderId);
        sender.setEmail("sender@example.com");
        when(userRepository.findById(senderId)).thenReturn(Optional.of(sender));
        when(userRepository.findByEmail("recipient@example.com")).thenReturn(Optional.empty());
        ChatMessageRequestDTO dto = new ChatMessageRequestDTO();
        dto.setRecipientEmail("recipient@example.com");
        dto.setHospitalName("General Hospital");
        dto.setRoleCode("ROLE_RECEPTIONIST");
        dto.setContent("Hello!");
        ChatMessageServiceImpl service = spy(chatMessageService);
        doReturn(senderId).when(service).getCurrentUserId();
        assertThrows(com.example.hms.exception.ResourceNotFoundException.class, () -> service.sendMessage(dto, Locale.ENGLISH));
    }

    @Test
    void sendMessage_withoutARecipientNamesTheField_D1282() {
        UUID senderId = UUID.randomUUID();
        User sender = new User();
        sender.setId(senderId);
        when(userRepository.findById(senderId)).thenReturn(Optional.of(sender));
        ChatMessageServiceImpl service = spy(chatMessageService);
        doReturn(senderId).when(service).getCurrentUserId();
        for (String email : java.util.Arrays.asList(null, "", "   ")) {
            ChatMessageRequestDTO dto = ChatMessageRequestDTO.builder().recipientEmail(email).content("Bonjour").build();

            com.example.hms.exception.FieldBusinessException refused = assertThrows(
                com.example.hms.exception.FieldBusinessException.class, () -> service.sendMessage(dto, Locale.FRENCH));

            assertEquals("recipientId", refused.getField());
            assertEquals("chat.recipient.required", refused.getMessageKey());
        }
    }

    @Test
    void sendMessage_shouldThrowIfHospitalNotFound() {
        UUID senderId = UUID.randomUUID();
        UUID recipientId = UUID.randomUUID();
        User sender = new User();
        sender.setId(senderId);
        sender.setEmail("sender@example.com");
        User recipient = userWithRole(recipientId, "ROLE_DOCTOR");
        when(userRepository.findById(senderId)).thenReturn(Optional.of(sender));
        when(userRepository.findByEmail("recipient@example.com")).thenReturn(Optional.of(recipient));
        when(hospitalRepository.findByNameIgnoreCase("General Hospital")).thenReturn(Optional.empty());
        setSecurityContext("ROLE_NURSE");
        ChatMessageRequestDTO dto = new ChatMessageRequestDTO();
        dto.setRecipientEmail("recipient@example.com");
        dto.setHospitalName("General Hospital");
        dto.setRoleCode("ROLE_RECEPTIONIST");
        dto.setContent("Hello!");
        ChatMessageServiceImpl service = spy(chatMessageService);
        doReturn(senderId).when(service).getCurrentUserId();
        assertThrows(com.example.hms.exception.ResourceNotFoundException.class, () -> service.sendMessage(dto, Locale.ENGLISH));
    }

    @Test
    void sendMessage_noHospitalContext_succeedsWhenSenderHasActiveAssignment() {
        UUID senderId = UUID.randomUUID();
        UUID recipientId = UUID.randomUUID();

        User sender = new User();
        sender.setId(senderId);
        User recipient = userWithRole(recipientId, "ROLE_DOCTOR");

        when(userRepository.findById(senderId)).thenReturn(Optional.of(sender));
        when(userRepository.findById(recipientId)).thenReturn(Optional.of(recipient));
        when(userRoleHospitalAssignmentRepository.existsByUserIdAndActiveTrue(senderId)).thenReturn(true);

        setSecurityContext("ROLE_NURSE");

        ChatMessage savedMessage = new ChatMessage();
        savedMessage.setSender(sender);
        savedMessage.setRecipient(recipient);
        savedMessage.setContent("testing within hospital");
        when(chatMessageRepository.save(any(ChatMessage.class))).thenReturn(savedMessage);
        when(chatMessageMapper.toChatMessageResponseDTO(any(ChatMessage.class), any(java.util.Collection.class)))
            .thenReturn(ChatMessageResponseDTO.builder().build());

        ChatMessageRequestDTO dto = ChatMessageRequestDTO.builder()
            .recipientId(recipientId)
            .content("testing within hospital")
            .build();

        ChatMessageServiceImpl service = spy(chatMessageService);
        doReturn(senderId).when(service).getCurrentUserId();

        ChatMessageResponseDTO result = service.sendMessage(dto, Locale.ENGLISH);
        assertNotNull(result);
    }

    @Test
    void sendMessage_noHospitalContext_throwsWhenSenderHasNoActiveAssignment() {
        UUID senderId = UUID.randomUUID();
        UUID recipientId = UUID.randomUUID();

        User sender = new User();
        sender.setId(senderId);
        User recipient = userWithRole(recipientId, "ROLE_DOCTOR");

        when(userRepository.findById(senderId)).thenReturn(Optional.of(sender));
        when(userRepository.findById(recipientId)).thenReturn(Optional.of(recipient));
        when(userRoleHospitalAssignmentRepository.existsByUserIdAndActiveTrue(senderId)).thenReturn(false);

        setSecurityContext("ROLE_NURSE");

        ChatMessageRequestDTO dto = ChatMessageRequestDTO.builder()
            .recipientId(recipientId)
            .content("testing within hospital")
            .build();

        ChatMessageServiceImpl service = spy(chatMessageService);
        doReturn(senderId).when(service).getCurrentUserId();

        assertThrows(org.springframework.security.access.AccessDeniedException.class, () -> service.sendMessage(dto, Locale.ENGLISH));
    }

    private com.example.hms.model.PatientHospitalRegistration registrationAt(UUID hospitalId) {
        com.example.hms.model.Hospital hospital = new com.example.hms.model.Hospital();
        hospital.setId(hospitalId);
        com.example.hms.model.PatientHospitalRegistration r = new com.example.hms.model.PatientHospitalRegistration();
        r.setHospital(hospital);
        return r;
    }

    @Test
    void qaD170_patientCannotMessageAClinicianAtAHospitalWhereNotRegistered() {
        UUID patientId = UUID.randomUUID();
        UUID doctorId = UUID.randomUUID();
        UUID hospitalA = UUID.randomUUID();
        User patient = userWithRole(patientId, "ROLE_PATIENT");
        User doctorAtB = userWithRole(doctorId, "ROLE_DOCTOR");
        when(userRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(userRepository.findById(doctorId)).thenReturn(Optional.of(doctorAtB));
        when(patientHospitalRegistrationRepository.findByPatientUserIdAndActiveTrue(patientId))
            .thenReturn(List.of(registrationAt(hospitalA)));
        when(userRoleHospitalAssignmentRepository.existsByUserIdAndHospitalIdAndActiveTrue(doctorId, hospitalA))
            .thenReturn(false);
        setSecurityContext("ROLE_PATIENT");
        ChatMessageServiceImpl service = spy(chatMessageService);
        doReturn(patientId).when(service).getCurrentUserId();
        ChatMessageRequestDTO dto = ChatMessageRequestDTO.builder().recipientId(doctorId).content("hi").build();

        // QA D433: a refusal the patient can read (client-safe 403), not the opaque default.
        assertThrows(com.example.hms.exception.ClientSafeAccessDeniedException.class,
            () -> service.sendMessage(dto, Locale.ENGLISH));
        verify(chatMessageRepository, never()).save(any());
    }

    @Test
    void qaD170_patientMessagesAClinicianOfTheirOwnHospital() {
        UUID patientId = UUID.randomUUID();
        UUID doctorId = UUID.randomUUID();
        UUID hospitalA = UUID.randomUUID();
        User patient = userWithRole(patientId, "ROLE_PATIENT");
        User doctor = userWithRole(doctorId, "ROLE_DOCTOR");
        when(userRepository.findById(patientId)).thenReturn(Optional.of(patient));
        when(userRepository.findById(doctorId)).thenReturn(Optional.of(doctor));
        when(patientHospitalRegistrationRepository.findByPatientUserIdAndActiveTrue(patientId))
            .thenReturn(List.of(registrationAt(hospitalA)));
        when(userRoleHospitalAssignmentRepository.existsByUserIdAndHospitalIdAndActiveTrue(doctorId, hospitalA))
            .thenReturn(true);
        when(userRoleHospitalAssignmentRepository.existsByUserIdAndActiveTrue(patientId)).thenReturn(true);
        when(chatMessageRepository.save(any(ChatMessage.class))).thenAnswer(inv -> inv.getArgument(0));
        when(chatMessageMapper.toChatMessageResponseDTO(any(ChatMessage.class), any(java.util.Collection.class)))
            .thenReturn(ChatMessageResponseDTO.builder().build());
        setSecurityContext("ROLE_PATIENT");
        ChatMessageServiceImpl service = spy(chatMessageService);
        doReturn(patientId).when(service).getCurrentUserId();

        assertNotNull(service.sendMessage(
            ChatMessageRequestDTO.builder().recipientId(doctorId).content("hi").build(), Locale.ENGLISH));
    }

    private void setSecurityContext(String... roles) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            "user", "pass", java.util.Arrays.stream(roles).map(SimpleGrantedAuthority::new).toList()));
    }

    private void stubSave() {
        when(chatMessageRepository.save(any(ChatMessage.class))).thenAnswer(inv -> inv.getArgument(0));
        when(chatMessageMapper.toChatMessageResponseDTO(any(ChatMessage.class), any(java.util.Collection.class)))
            .thenReturn(ChatMessageResponseDTO.builder().build());
    }

    /**
     * Review of QA D4320: somebody who is staff at hospital B and a patient at
     * hospital A writes to their doctor at A, and that doctor answers them. They
     * share no staff assignment, but the care relationship holds.
     */
    @Test
    void staffElsewhereAndPatientHere_reachesTheirClinician_andTheClinicianReachesThem() {
        UUID nurseId = UUID.randomUUID();
        UUID doctorId = UUID.randomUUID();
        UUID hospitalA = UUID.randomUUID();
        User nursePatient = userWithRole(nurseId, "ROLE_NURSE");
        nursePatient.getUserRoles().addAll(userWithRole(nurseId, "ROLE_PATIENT").getUserRoles());
        User doctor = userWithRole(doctorId, "ROLE_DOCTOR");
        when(userRepository.findById(nurseId)).thenReturn(Optional.of(nursePatient));
        when(userRepository.findById(doctorId)).thenReturn(Optional.of(doctor));
        when(userRoleHospitalAssignmentRepository.sharesActiveHospital(any(), any())).thenReturn(false);
        when(userRoleHospitalAssignmentRepository.existsByUserIdAndActiveTrue(any())).thenReturn(true);
        when(patientHospitalRegistrationRepository.findByPatientUserIdAndActiveTrue(nurseId))
            .thenReturn(List.of(registrationAt(hospitalA)));
        when(userRoleHospitalAssignmentRepository.existsByUserIdAndHospitalIdAndActiveTrue(doctorId, hospitalA))
            .thenReturn(true);
        stubSave();
        ChatMessageServiceImpl service = spy(chatMessageService);

        setSecurityContext("ROLE_NURSE", "ROLE_PATIENT");
        doReturn(nurseId).when(service).getCurrentUserId();
        assertNotNull(service.sendMessage(
            ChatMessageRequestDTO.builder().recipientId(doctorId).content("hi").build(), Locale.ENGLISH));

        setSecurityContext("ROLE_DOCTOR");
        doReturn(doctorId).when(service).getCurrentUserId();
        assertNotNull(service.sendMessage(
            ChatMessageRequestDTO.builder().recipientId(nurseId).content("hi").build(), Locale.ENGLISH));
    }

    /**
     * An identity provider's stock roles (offline access, default realm roles)
     * are not HMS roles: a patient holding them is still a patient, and keeps
     * the patient boundary (QA D170).
     */
    @Test
    void aPatientWithIdentityProviderStockRolesIsStillAPatient() {
        UUID patientId = UUID.randomUUID();
        UUID doctorId = UUID.randomUUID();
        UUID hospitalA = UUID.randomUUID();
        when(userRepository.findById(patientId)).thenReturn(Optional.of(userWithRole(patientId, "ROLE_PATIENT")));
        when(userRepository.findById(doctorId)).thenReturn(Optional.of(userWithRole(doctorId, "ROLE_DOCTOR")));
        when(patientHospitalRegistrationRepository.findByPatientUserIdAndActiveTrue(patientId))
            .thenReturn(List.of(registrationAt(hospitalA)));
        when(userRoleHospitalAssignmentRepository.existsByUserIdAndHospitalIdAndActiveTrue(doctorId, hospitalA))
            .thenReturn(false);
        setSecurityContext("ROLE_PATIENT", "ROLE_OFFLINE_ACCESS", "ROLE_UMA_AUTHORIZATION",
            "ROLE_DEFAULT-ROLES-HMS");
        ChatMessageServiceImpl service = spy(chatMessageService);
        doReturn(patientId).when(service).getCurrentUserId();
        ChatMessageRequestDTO dto = ChatMessageRequestDTO.builder().recipientId(doctorId).content("hi").build();

        assertThrows(com.example.hms.exception.ClientSafeAccessDeniedException.class,
            () -> service.sendMessage(dto, Locale.ENGLISH));
        verify(chatMessageRepository, never()).save(any());
    }

    @Test
    void qaD197_patientToPatientIsAForbiddenNotAServerError() {
        UUID patientId = UUID.randomUUID();
        UUID otherId = UUID.randomUUID();
        when(userRepository.findById(patientId)).thenReturn(Optional.of(userWithRole(patientId, "ROLE_PATIENT")));
        when(userRepository.findById(otherId)).thenReturn(Optional.of(userWithRole(otherId, "ROLE_PATIENT")));
        setSecurityContext("ROLE_PATIENT");
        ChatMessageServiceImpl service = spy(chatMessageService);
        doReturn(patientId).when(service).getCurrentUserId();

        assertThrows(org.springframework.security.access.AccessDeniedException.class, () -> service.sendMessage(
            ChatMessageRequestDTO.builder().recipientId(otherId).content("hi").build(), Locale.ENGLISH));
    }

    // ---- P1 #10 telehealth attachment paths ----

    private static FileUploadService.StoredFileDescriptor descriptorFor(String storageKey, String contentType) {
        String filename = storageKey.substring(storageKey.lastIndexOf('/') + 1);
        return new FileUploadService.StoredFileDescriptor(
            storageKey,
            "https://hms.test" + storageKey,
            filename,
            contentType,
            1024L,
            "deadbeef".repeat(8) // 64-char sha
        );
    }

    private ChatMessageServiceImpl primeAttachmentSendScenario(UUID senderId, UUID recipientId,
                                                               java.util.List<ChatAttachmentDTO> attachments,
                                                               ChatMessageRequestDTO dto) {
        User sender = new User();
        sender.setId(senderId);
        User recipient = userWithRole(recipientId, "ROLE_DOCTOR");

        when(userRepository.findById(senderId)).thenReturn(Optional.of(sender));
        when(userRepository.findById(recipientId)).thenReturn(Optional.of(recipient));
        when(userRoleHospitalAssignmentRepository.existsByUserIdAndActiveTrue(senderId)).thenReturn(true);

        setSecurityContext("ROLE_NURSE");

        ChatMessage savedMessage = new ChatMessage();
        savedMessage.setSender(sender);
        savedMessage.setRecipient(recipient);
        savedMessage.setContent(dto.getContent());
        when(chatMessageRepository.save(any(ChatMessage.class))).thenReturn(savedMessage);
        when(chatAttachmentRepository.saveAndFlush(any(ChatAttachment.class)))
            .thenAnswer(inv -> inv.getArgument(0));
        when(chatMessageMapper.toChatMessageResponseDTO(any(ChatMessage.class), any(java.util.Collection.class)))
            .thenReturn(ChatMessageResponseDTO.builder().build());

        dto.setAttachments(attachments);

        ChatMessageServiceImpl service = spy(chatMessageService);
        doReturn(senderId).when(service).getCurrentUserId();
        return service;
    }

    @Test
    void sendMessage_persistsPhotoAttachment_whenStorageKeyIsNew() throws Exception {
        UUID senderId = UUID.randomUUID();
        UUID recipientId = UUID.randomUUID();

        ChatAttachmentDTO photo = ChatAttachmentDTO.builder()
            .storageKey("/uploads/chat-attachments/abc.jpg")
            .kind(ChatAttachmentKind.PHOTO)
            // Client-supplied descriptors below MUST be ignored by the service:
            .publicUrl("https://malicious/abc.jpg")
            .displayName("not-trusted.jpg")
            .contentType("application/octet-stream")
            .sizeBytes(999_999_999L)
            .sha256("tampered")
            .build();

        ChatMessageRequestDTO dto = ChatMessageRequestDTO.builder()
            .recipientId(recipientId)
            .content("see attached")
            .build();

        ChatMessageServiceImpl service = primeAttachmentSendScenario(
            senderId, recipientId, java.util.List.of(photo), dto);

        when(fileUploadService.resolveChatAttachment(photo.getStorageKey(), ChatAttachmentKind.PHOTO))
            .thenReturn(descriptorFor(photo.getStorageKey(), "image/jpeg"));
        when(chatAttachmentRepository.existsByStorageKey(photo.getStorageKey())).thenReturn(false);

        ChatMessageResponseDTO result = service.sendMessage(dto, Locale.ENGLISH);
        assertNotNull(result);
        org.mockito.ArgumentCaptor<ChatAttachment> captor =
            org.mockito.ArgumentCaptor.forClass(ChatAttachment.class);
        verify(chatAttachmentRepository, times(1)).saveAndFlush(captor.capture());
        ChatAttachment saved = captor.getValue();
        // Server-resolved fields, not the malicious client values:
        assertEquals("image/jpeg", saved.getContentType());
        assertEquals(1024L, saved.getSizeBytes());
        assertEquals("abc.jpg", saved.getDisplayName());
        assertTrue(saved.getPublicUrl().startsWith("https://hms.test"));
        // PHOTO must drop any client-supplied duration:
        assertEquals(null, saved.getDurationSeconds());
    }

    @Test
    void sendMessage_persistsAudioWithClampedDuration() throws Exception {
        UUID senderId = UUID.randomUUID();
        UUID recipientId = UUID.randomUUID();

        ChatAttachmentDTO audio = ChatAttachmentDTO.builder()
            .storageKey("/uploads/chat-attachments/v.ogg")
            .kind(ChatAttachmentKind.AUDIO)
            .durationSeconds(45)
            .build();

        ChatMessageRequestDTO dto = ChatMessageRequestDTO.builder()
            .recipientId(recipientId)
            .content(null)
            .build();

        ChatMessageServiceImpl service = primeAttachmentSendScenario(
            senderId, recipientId, java.util.List.of(audio), dto);

        when(fileUploadService.resolveChatAttachment(audio.getStorageKey(), ChatAttachmentKind.AUDIO))
            .thenReturn(descriptorFor(audio.getStorageKey(), "audio/ogg"));
        when(chatAttachmentRepository.existsByStorageKey(audio.getStorageKey())).thenReturn(false);

        service.sendMessage(dto, Locale.ENGLISH);

        org.mockito.ArgumentCaptor<ChatAttachment> captor =
            org.mockito.ArgumentCaptor.forClass(ChatAttachment.class);
        verify(chatAttachmentRepository).saveAndFlush(captor.capture());
        assertEquals(45, captor.getValue().getDurationSeconds());
    }

    @Test
    void sendMessage_rejectsAudioWithDurationOutOfRange() throws Exception {
        UUID senderId = UUID.randomUUID();
        UUID recipientId = UUID.randomUUID();

        ChatAttachmentDTO audio = ChatAttachmentDTO.builder()
            .storageKey("/uploads/chat-attachments/v.ogg")
            .kind(ChatAttachmentKind.AUDIO)
            .durationSeconds(120)
            .build();

        ChatMessageRequestDTO dto = ChatMessageRequestDTO.builder()
            .recipientId(recipientId)
            .content("voice memo")
            .build();

        ChatMessageServiceImpl service = primeAttachmentSendScenario(
            senderId, recipientId, java.util.List.of(audio), dto);

        when(fileUploadService.resolveChatAttachment(audio.getStorageKey(), ChatAttachmentKind.AUDIO))
            .thenReturn(descriptorFor(audio.getStorageKey(), "audio/ogg"));

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
            () -> service.sendMessage(dto, Locale.ENGLISH));
        assertTrue(ex.getMessage().contains("between 1 and 90"));
        verify(chatAttachmentRepository, never()).saveAndFlush(any(ChatAttachment.class));
    }

    @Test
    void sendMessage_rejectsAttachmentWithReusedStorageKey() throws Exception {
        UUID senderId = UUID.randomUUID();
        UUID recipientId = UUID.randomUUID();

        ChatAttachmentDTO photo = ChatAttachmentDTO.builder()
            .storageKey("/uploads/chat-attachments/dup.jpg")
            .kind(ChatAttachmentKind.PHOTO)
            .build();

        ChatMessageRequestDTO dto = ChatMessageRequestDTO.builder()
            .recipientId(recipientId)
            .content("dup link")
            .build();

        ChatMessageServiceImpl service = primeAttachmentSendScenario(
            senderId, recipientId, java.util.List.of(photo), dto);

        when(fileUploadService.resolveChatAttachment(photo.getStorageKey(), ChatAttachmentKind.PHOTO))
            .thenReturn(descriptorFor(photo.getStorageKey(), "image/jpeg"));
        when(chatAttachmentRepository.existsByStorageKey(photo.getStorageKey())).thenReturn(true);

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
            () -> service.sendMessage(dto, Locale.ENGLISH));
        assertTrue(ex.getMessage().contains("already linked"));
        verify(chatAttachmentRepository, never()).saveAndFlush(any(ChatAttachment.class));
    }

    @Test
    void sendMessage_rejectsOnDataIntegrityViolationRace() throws Exception {
        UUID senderId = UUID.randomUUID();
        UUID recipientId = UUID.randomUUID();

        ChatAttachmentDTO photo = ChatAttachmentDTO.builder()
            .storageKey("/uploads/chat-attachments/race.jpg")
            .kind(ChatAttachmentKind.PHOTO)
            .build();

        ChatMessageRequestDTO dto = ChatMessageRequestDTO.builder()
            .recipientId(recipientId)
            .content("race")
            .build();

        ChatMessageServiceImpl service = primeAttachmentSendScenario(
            senderId, recipientId, java.util.List.of(photo), dto);

        when(fileUploadService.resolveChatAttachment(photo.getStorageKey(), ChatAttachmentKind.PHOTO))
            .thenReturn(descriptorFor(photo.getStorageKey(), "image/jpeg"));
        when(chatAttachmentRepository.existsByStorageKey(photo.getStorageKey())).thenReturn(false);
        when(chatAttachmentRepository.saveAndFlush(any(ChatAttachment.class)))
            .thenThrow(new org.springframework.dao.DataIntegrityViolationException("race"));

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
            () -> service.sendMessage(dto, Locale.ENGLISH));
        assertTrue(ex.getMessage().contains("already linked"));
    }

    @Test
    void sendMessage_rejectsMoreThanFourAttachments() {
        UUID senderId = UUID.randomUUID();
        UUID recipientId = UUID.randomUUID();

        java.util.List<ChatAttachmentDTO> tooMany = new java.util.ArrayList<>();
        for (int i = 0; i < 5; i++) {
            tooMany.add(ChatAttachmentDTO.builder()
                .storageKey("/uploads/chat-attachments/" + i + ".jpg")
                .kind(ChatAttachmentKind.PHOTO)
                .build());
        }

        ChatMessageRequestDTO dto = ChatMessageRequestDTO.builder()
            .recipientId(recipientId)
            .content("flood")
            .build();

        ChatMessageServiceImpl service = primeAttachmentSendScenario(
            senderId, recipientId, tooMany, dto);

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
            () -> service.sendMessage(dto, Locale.ENGLISH));
        assertTrue(ex.getMessage().contains("at most 4"));
        verify(chatAttachmentRepository, never()).saveAndFlush(any(ChatAttachment.class));
    }

    @Test
    void sendMessage_skipsAttachmentRepoWhenNoAttachments() {
        UUID senderId = UUID.randomUUID();
        UUID recipientId = UUID.randomUUID();

        ChatMessageRequestDTO dto = ChatMessageRequestDTO.builder()
            .recipientId(recipientId)
            .content("plain text")
            .build();

        ChatMessageServiceImpl service = primeAttachmentSendScenario(
            senderId, recipientId, null, dto);

        ChatMessageResponseDTO result = service.sendMessage(dto, Locale.ENGLISH);
        assertNotNull(result);
        verify(chatAttachmentRepository, never()).saveAndFlush(any(ChatAttachment.class));
        verify(chatAttachmentRepository, never()).existsByStorageKey(any(String.class));
    }

    @Test
    void sendMessage_rejectsAttachmentWithoutKind() {
        UUID senderId = UUID.randomUUID();
        UUID recipientId = UUID.randomUUID();

        ChatAttachmentDTO bad = ChatAttachmentDTO.builder()
            .storageKey("/uploads/chat-attachments/x.jpg")
            .kind(null)
            .build();

        ChatMessageRequestDTO dto = ChatMessageRequestDTO.builder()
            .recipientId(recipientId)
            .content("kindless")
            .build();

        ChatMessageServiceImpl service = primeAttachmentSendScenario(
            senderId, recipientId, java.util.List.of(bad), dto);

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
            () -> service.sendMessage(dto, Locale.ENGLISH));
        assertEquals("The attachment type is missing.", ex.getMessage());
        verify(chatAttachmentRepository, never()).saveAndFlush(any(ChatAttachment.class));
    }

    @Test
    void sendMessage_rejectsEmptyContentAndNoAttachments() {
        UUID senderId = UUID.randomUUID();
        UUID recipientId = UUID.randomUUID();

        User sender = new User();
        sender.setId(senderId);
        User recipient = userWithRole(recipientId, "ROLE_DOCTOR");
        when(userRepository.findById(senderId)).thenReturn(Optional.of(sender));
        when(userRepository.findById(recipientId)).thenReturn(Optional.of(recipient));
        setSecurityContext("ROLE_NURSE");

        ChatMessageRequestDTO dto = ChatMessageRequestDTO.builder()
            .recipientId(recipientId)
            .content("   ")
            .build();

        ChatMessageServiceImpl service = spy(chatMessageService);
        doReturn(senderId).when(service).getCurrentUserId();

        // QA D1299: a FieldBusinessException naming the message field (was an IllegalArgumentException; still 400).
        com.example.hms.exception.FieldBusinessException ex = assertThrows(
            com.example.hms.exception.FieldBusinessException.class, () -> service.sendMessage(dto, Locale.ENGLISH));
        assertTrue(ex.getMessage().contains("add an attachment"));
        assertEquals("content", ex.getField());
    }

    @Test
    void qaD877_sendErrorsAreInTheSendersLanguage() {
        UUID senderId = UUID.randomUUID();
        User sender = userWithRole(senderId, "ROLE_DOCTOR");
        when(userRepository.findById(senderId)).thenReturn(Optional.of(sender));
        setSecurityContext("ROLE_DOCTOR");
        org.springframework.context.i18n.LocaleContextHolder.setLocale(Locale.FRENCH);
        ChatMessageServiceImpl service = spy(chatMessageService);
        doReturn(senderId).when(service).getCurrentUserId();

        ChatMessageRequestDTO toSelf = ChatMessageRequestDTO.builder().recipientId(senderId).content("moi").build();
        IllegalArgumentException self = assertThrows(IllegalArgumentException.class,
            () -> service.sendMessage(toSelf, Locale.FRENCH));
        assertEquals("Vous ne pouvez pas vous envoyer un message à vous-même.", self.getMessage());

        ChatMessageRequestDTO empty = ChatMessageRequestDTO.builder().recipientId(UUID.randomUUID()).content("").build();
        // QA D1299: now a FieldBusinessException on "content" (still 400, same sentence).
        com.example.hms.exception.FieldBusinessException blank = assertThrows(
            com.example.hms.exception.FieldBusinessException.class, () -> service.sendMessage(empty, Locale.FRENCH));
        assertEquals("Écrivez un message ou ajoutez une pièce jointe avant d'envoyer.", blank.getMessage());
    }

    @Test
    void sendMessage_allowsAttachmentOnlySend() throws Exception {
        UUID senderId = UUID.randomUUID();
        UUID recipientId = UUID.randomUUID();

        ChatAttachmentDTO photo = ChatAttachmentDTO.builder()
            .storageKey("/uploads/chat-attachments/onlymedia.jpg")
            .kind(ChatAttachmentKind.PHOTO)
            .build();

        ChatMessageRequestDTO dto = ChatMessageRequestDTO.builder()
            .recipientId(recipientId)
            .content(null)
            .build();

        ChatMessageServiceImpl service = primeAttachmentSendScenario(
            senderId, recipientId, java.util.List.of(photo), dto);

        when(fileUploadService.resolveChatAttachment(photo.getStorageKey(), ChatAttachmentKind.PHOTO))
            .thenReturn(descriptorFor(photo.getStorageKey(), "image/jpeg"));
        when(chatAttachmentRepository.existsByStorageKey(photo.getStorageKey())).thenReturn(false);

        ChatMessageResponseDTO result = service.sendMessage(dto, Locale.ENGLISH);
        assertNotNull(result);
        verify(chatAttachmentRepository, times(1)).saveAndFlush(any(ChatAttachment.class));
    }

    // ── downloadAttachment (authenticated streaming — the /uploads fix) ──

    private ChatAttachment attachmentBetween(String senderUsername, String recipientUsername) {
        User sender = new User();
        sender.setId(UUID.randomUUID());
        sender.setUsername(senderUsername);
        User recipient = new User();
        recipient.setId(UUID.randomUUID());
        recipient.setUsername(recipientUsername);
        ChatMessage message = new ChatMessage();
        message.setSender(sender);
        message.setRecipient(recipient);
        return ChatAttachment.builder()
            .id(UUID.randomUUID())
            .message(message)
            .kind(ChatAttachmentKind.PHOTO)
            .storageKey("/uploads/chat-attachments/x.jpg")
            .publicUrl("https://hms/uploads/chat-attachments/x.jpg")
            .displayName("x.jpg")
            .contentType("image/jpeg")
            .sizeBytes(1024L)
            .sha256("cafe")
            .build();
    }

    @Test
    void downloadAttachment_streamsForTheSender() throws java.io.IOException {
        ChatAttachment attachment = attachmentBetween("alice", "bob");
        when(chatAttachmentRepository.findById(attachment.getId())).thenReturn(Optional.of(attachment));
        com.example.hms.storage.StoredObject onDisk = new com.example.hms.storage.StoredObject(new java.io.ByteArrayInputStream("x.jpg".getBytes()), 5);
        when(fileUploadService.openStoredFile("/uploads/chat-attachments/x.jpg", "chat-attachments"))
            .thenReturn(onDisk);

        ChatMessageService.ChatAttachmentPayload payload =
            chatMessageService.downloadAttachment(attachment.getId(), "alice");

        assertEquals(onDisk.length(), payload.resource().contentLength());
        assertEquals("image/jpeg", payload.contentType());
        assertEquals("x.jpg", payload.displayName());
    }

    @Test
    void downloadAttachment_streamsForTheRecipient() {
        ChatAttachment attachment = attachmentBetween("alice", "bob");
        when(chatAttachmentRepository.findById(attachment.getId())).thenReturn(Optional.of(attachment));
        when(fileUploadService.openStoredFile("/uploads/chat-attachments/x.jpg", "chat-attachments"))
            .thenReturn(new com.example.hms.storage.StoredObject(new java.io.ByteArrayInputStream("x.jpg".getBytes()), "x.jpg".length()));

        assertNotNull(chatMessageService.downloadAttachment(attachment.getId(), "bob"));
    }

    @Test
    void downloadAttachment_aNonParticipantReadsNotFound() {
        // Not 403: attachment ids must reveal nothing about who talks to whom.
        ChatAttachment attachment = attachmentBetween("alice", "bob");
        when(chatAttachmentRepository.findById(attachment.getId())).thenReturn(Optional.of(attachment));

        assertThrows(com.example.hms.exception.ResourceNotFoundException.class,
            () -> chatMessageService.downloadAttachment(attachment.getId(), "mallory"));
        verify(fileUploadService, never()).openStoredFile(any(), any());
    }

    @Test
    void downloadAttachment_unknownIdIsNotFound() {
        UUID id = UUID.randomUUID();
        when(chatAttachmentRepository.findById(id)).thenReturn(Optional.empty());

        assertThrows(com.example.hms.exception.ResourceNotFoundException.class,
            () -> chatMessageService.downloadAttachment(id, "alice"));
    }

    // --- QA D301 / D343 / D352: chat content is readable by its two participants only ---

    @Test
    void qaD301_aNonParticipantCannotReadHistorySearchMessagesOrConversations() {
        ChatMessageServiceImpl service = spy(chatMessageService);
        UUID outsider = UUID.randomUUID();
        UUID patientA2 = UUID.randomUUID();
        UUID doctor2A = UUID.randomUUID();
        doReturn(outsider).when(service).getCurrentUserId();

        com.example.hms.exception.ResourceNotFoundException historyRefusal = assertThrows(
            com.example.hms.exception.ResourceNotFoundException.class,
            () -> service.getChatHistory(patientA2, doctor2A, 0, 20, Locale.ENGLISH));
        // QA D433: the 404 names the conversation, never another user's id.
        org.assertj.core.api.Assertions.assertThat(historyRefusal.getMessage())
            .doesNotContain(patientA2.toString()).doesNotContain(outsider.toString());
        assertThrows(com.example.hms.exception.ResourceNotFoundException.class,
            () -> service.searchMessages(patientA2, doctor2A, "docteur", 0, 20));
        assertThrows(com.example.hms.exception.ResourceNotFoundException.class,
            () -> service.getAllMessagesForUser(patientA2, null, 0, 20));
        assertThrows(com.example.hms.exception.ResourceNotFoundException.class,
            () -> service.getUserConversations(patientA2, 0, 20));
        assertThrows(com.example.hms.exception.ResourceNotFoundException.class,
            () -> service.markMessagesAsRead(doctor2A, patientA2, Locale.ENGLISH));
        verify(chatMessageRepository, never()).findChatBetweenUsers(any(), any(), any());
        verify(chatMessageRepository, never()).searchMessagesBetweenUsers(any(), any(), any(), any());
        verify(chatMessageRepository, never()).findAllMessagesForUser(any(), any());
        verify(chatMessageRepository, never()).findLatestConversations(any(), org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.anyInt());
    }

    @Test
    void qaD301_aParticipantStillReadsTheirOwnThread() {
        ChatMessageServiceImpl service = spy(chatMessageService);
        UUID me = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        doReturn(me).when(service).getCurrentUserId();
        when(chatMessageRepository.searchMessagesBetweenUsers(any(), any(), any(), any()))
            .thenReturn(org.springframework.data.domain.Page.empty());
        when(chatMessageRepository.findAllMessagesForUser(any(), any()))
            .thenReturn(org.springframework.data.domain.Page.empty());

        assertTrue(service.searchMessages(other, me, "x", 0, 20).isEmpty());
        assertTrue(service.getAllMessagesForUser(me, null, 0, 20).isEmpty());
    }

    @Test
    void qaD343_byEmailAndUsernameAnswerForTheCallerOnly() {
        ChatMessageServiceImpl service = spy(chatMessageService);
        UUID me = UUID.randomUUID();
        User caller = new User();
        caller.setId(me);
        caller.setEmail("me@example.test");
        caller.setUsername("me");
        doReturn(me).when(service).getCurrentUserId();
        when(userRepository.findById(me)).thenReturn(Optional.of(caller));
        when(chatMessageRepository.findBySenderEmail("ME@example.test")).thenReturn(List.of());
        when(chatMessageRepository.findByRecipientUsername("me")).thenReturn(List.of());

        assertTrue(service.getMessagesBySenderEmail("ME@example.test").isEmpty());
        assertTrue(service.getMessagesByRecipientUsername("me").isEmpty());
        assertThrows(com.example.hms.exception.ResourceNotFoundException.class,
            () -> service.getMessagesBySenderEmail("doctor@example.test"));
        assertThrows(com.example.hms.exception.ResourceNotFoundException.class,
            () -> service.getMessagesByRecipientUsername("doctor"));
        assertThrows(com.example.hms.exception.ResourceNotFoundException.class,
            () -> service.getMessagesByRecipientEmail("doctor@example.test"));
        assertThrows(com.example.hms.exception.ResourceNotFoundException.class,
            () -> service.getMessagesBySenderUsername("doctor"));
        verify(chatMessageRepository, never()).findBySenderEmail("doctor@example.test");
    }

    @Test
    void qaD352_conversationNameFallsBackToUsernameWhenNamesAreMissing() {
        ChatMessageServiceImpl service = spy(chatMessageService);
        UUID me = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        User self = new User();
        self.setId(me);
        User peer = new User();
        peer.setId(other);
        peer.setUsername("peer.user");
        doReturn(me).when(service).getCurrentUserId();
        when(userRepository.findById(me)).thenReturn(Optional.of(self));
        when(userRepository.findById(other)).thenReturn(Optional.of(peer));
        List<Object[]> rows = new java.util.ArrayList<>();
        rows.add(new Object[] {UUID.randomUUID(), other, me, "hello", java.time.LocalDateTime.now(), false});
        when(chatMessageRepository.findLatestConversations(me, 20, 0)).thenReturn(rows);

        var conversations = service.getUserConversations(me, 0, 20);
        assertEquals("peer.user", conversations.get(0).getConversationUserName());
    }
}
