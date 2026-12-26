package com.example.hms.mapper;

import com.example.hms.model.ChatAttachment;
import com.example.hms.model.ChatMessage;
import com.example.hms.model.User;
import com.example.hms.payload.dto.ChatAttachmentDTO;
import com.example.hms.payload.dto.ChatMessageRequestDTO;
import com.example.hms.payload.dto.ChatMessageResponseDTO;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Map;

@Component
public class ChatMessageMapper {

    private final ChatAttachmentMapper chatAttachmentMapper;

    public ChatMessageMapper(ChatAttachmentMapper chatAttachmentMapper) {
        this.chatAttachmentMapper = chatAttachmentMapper;
    }

    public ChatMessageResponseDTO toChatMessageResponseDTO(ChatMessage message) {
        return toChatMessageResponseDTO(message, List.of());
    }

    public ChatMessageResponseDTO toChatMessageResponseDTO(ChatMessage message,
                                                           Collection<ChatAttachment> attachments) {
        if (message == null) return null;

        ChatMessageResponseDTO dto = new ChatMessageResponseDTO();
        dto.setId(message.getId() != null ? message.getId().toString() : null);
        dto.setContent(message.getContent());

        // sentAt is the authoritative delivery time; fall back to legacy timestamp field
        LocalDateTime ts = message.getSentAt() != null ? message.getSentAt() : message.getTimestamp();
        dto.setTimestamp(ts != null ? ts.toString() : null);

        dto.setRead(message.isRead());

        populateSenderInfo(dto, message.getSender());
        populateRecipientInfo(dto, message.getRecipient());

        // Resolve hospitalName from the assignment context (null for context-free messages)
        if (message.getAssignment() != null && message.getAssignment().getHospital() != null) {
            dto.setHospitalName(message.getAssignment().getHospital().getName());
        }

        List<ChatAttachmentDTO> attachmentDtos = attachments == null
            ? List.of()
            : attachments.stream().map(chatAttachmentMapper::toDto).toList();
        dto.setAttachments(attachmentDtos);

        return dto;
    }

    /**
     * Convenience for batch rendering: caller pre-loads attachments via
     * {@code findByMessage_IdInOrderByMessage_IdAscCreatedAtAsc(...)} and
     * groups them by message id, avoiding N+1.
     */
    public ChatMessageResponseDTO toChatMessageResponseDTO(ChatMessage message,
                                                           Map<java.util.UUID, List<ChatAttachment>> attachmentsByMessage) {
        return toChatMessageResponseDTO(
            message,
            attachmentsByMessage != null && message != null && message.getId() != null
                ? attachmentsByMessage.getOrDefault(message.getId(), List.of())
                : List.of()
        );
    }

    private void populateSenderInfo(ChatMessageResponseDTO dto, User sender) {
        if (sender == null) return;
        dto.setSenderId(sender.getId() != null ? sender.getId().toString() : null);
        dto.setSenderName(resolveFullName(sender));
        dto.setSenderRole(resolvePrimaryRole(sender));
        dto.setSenderProfilePictureUrl(sender.getProfileImageUrl());
    }

    private void populateRecipientInfo(ChatMessageResponseDTO dto, User recipient) {
        if (recipient == null) return;
        dto.setRecipientId(recipient.getId() != null ? recipient.getId().toString() : null);
        dto.setRecipientName(resolveFullName(recipient));
        dto.setRecipientRole(resolvePrimaryRole(recipient));
        dto.setRecipientProfilePictureUrl(recipient.getProfileImageUrl());
        com.example.hms.service.support.StaffRecords.pick(recipient.getStaffRecords(),
                com.example.hms.security.tenant.ActingScopeResolver.pinnedHospitalIdOrNull())
            .map(com.example.hms.model.Staff::getDepartment)
            .ifPresent(department -> dto.setRecipientDepartmentName(department.getName()));
    }

    private String resolveFullName(User user) {
        String name = (user.getFirstName() != null ? user.getFirstName() : "") +
                      (user.getLastName() != null ? " " + user.getLastName() : "");
        return name.trim();
    }

    private String resolvePrimaryRole(User user) {
        return user.getUserRoles() != null && !user.getUserRoles().isEmpty()
            ? user.getUserRoles().iterator().next().getRole().getName()
            : null;
    }

    public ChatMessage toChatMessage(ChatMessageRequestDTO dto, User sender, User recipient) {
        if (dto == null) return null;

        return ChatMessage.builder()
                .sender(sender)
                .recipient(recipient)
                .content(dto.getContent())
                .timestamp(LocalDateTime.now())
                .read(false)
                .build();
    }
}
