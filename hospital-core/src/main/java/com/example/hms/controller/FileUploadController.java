package com.example.hms.controller;

import com.example.hms.enums.ChatAttachmentKind;
import com.example.hms.enums.ReferralAttachmentCategory;
import com.example.hms.payload.dto.ChartAttachmentUploadResponseDTO;
import com.example.hms.payload.dto.ChatAttachmentDTO;
import com.example.hms.payload.dto.MessageResponse;
import com.example.hms.payload.dto.referral.ReferralAttachmentUploadResponseDTO;
import com.example.hms.service.FileUploadService;
import com.example.hms.service.UserService;
import com.example.hms.upload.UploadKind;
import com.example.hms.upload.UploadPolicy;
import io.swagger.v3.oas.annotations.Operation;

import java.io.IOException;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.Map;
import java.util.UUID;

/**
 * Controller for handling file uploads
 */
@Slf4j
@RestController
@RequestMapping("/files")
@RequiredArgsConstructor
@Tag(name = "File Upload API", description = "Handles file upload operations")
public class FileUploadController {

    private final FileUploadService fileUploadService;
    private final UserService userService;
    private final org.springframework.context.MessageSource messageSource;
    private static final String USER_NOT_FOUND_MESSAGE = "response.user.notFound";

    @Operation(summary = "Upload profile image", description = "Upload a profile image for the authenticated user")
    @PostMapping(value = "/profile-image", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @UploadPolicy(UploadKind.PROFILE_IMAGE)
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<Object> uploadProfileImage(
            @RequestParam("file") MultipartFile file,
            Authentication authentication) {

        try {
            // Get current user ID from authentication
            String username = authentication.getName();
            UUID userId = userService.getUserIdByUsername(username);

            if (userId == null) {
                return ResponseEntity.badRequest()
                        .body(new MessageResponse(com.example.hms.utility.MessageUtil.resolve(USER_NOT_FOUND_MESSAGE)));
            }

            // Upload the file
            String imageUrl = fileUploadService.uploadProfileImage(file, userId);

            // Update user's profile image URL
            userService.updateProfileImage(userId, imageUrl);

            log.info("Profile image uploaded successfully for user: {}", userId);

            return ResponseEntity.ok(Map.of(
                    // QA D911: in the reader's language.
                    "message", messageSource.getMessage("user.profileImage.uploaded", null, org.springframework.context.i18n.LocaleContextHolder.getLocale()),
                    "imageUrl", imageUrl));

        } catch (IllegalArgumentException e) {
            log.warn("Invalid file upload request: {}", e.getMessage());
            return ResponseEntity.badRequest()
                    .body(new MessageResponse(e.getMessage()));
        } catch (com.example.hms.upload.UploadScanUnavailableException e) {
            // The malware scan could not answer: the 503 (Retry-After) the global handler writes, not a 500.
            throw e;
        } catch (IOException | RuntimeException e) {
            log.error("Failed to upload profile image", e);
            return ResponseEntity.internalServerError()
                    .body(new MessageResponse(com.example.hms.utility.MessageUtil.resolve("response.profile.uploadFailed")));
        }
    }

    @Operation(summary = "Delete profile image", description = "Delete the profile image for the authenticated user")
    @DeleteMapping("/profile-image")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<Object> deleteProfileImage(Authentication authentication) {

        try {
            // Get current user ID from authentication
            String username = authentication.getName();
            UUID userId = userService.getUserIdByUsername(username);

            if (userId == null) {
                return ResponseEntity.badRequest()
                        .body(new MessageResponse(com.example.hms.utility.MessageUtil.resolve(USER_NOT_FOUND_MESSAGE)));
            }

            // Get current profile image URL
            String currentImageUrl = userService.getUserById(userId).getProfileImageUrl();

            // Delete the file
            if (currentImageUrl != null && !currentImageUrl.isEmpty()) {
                fileUploadService.deleteProfileImage(currentImageUrl);
            }

            // Update user's profile image URL to null
            userService.updateProfileImage(userId, null);

            log.info("Profile image deleted successfully for user: {}", userId);

            return ResponseEntity.ok(new MessageResponse(
                messageSource.getMessage("user.profileImage.deleted", null, org.springframework.context.i18n.LocaleContextHolder.getLocale())));

        } catch (RuntimeException e) {
            log.error("Failed to delete profile image", e);
            return ResponseEntity.internalServerError()
                    .body(new MessageResponse(com.example.hms.utility.MessageUtil.resolve("response.profile.deleteFailed")));
        }
    }

    @Operation(
        summary = "Upload referral attachment",
        description = "Upload supporting documentation for OB-GYN referrals"
    )
    @PostMapping(value = "/referral-attachments", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @UploadPolicy(UploadKind.REFERRAL_ATTACHMENT)
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'MIDWIFE','DOCTOR','NURSE')")
    public ResponseEntity<Object> uploadReferralAttachment(
        @RequestParam("file") MultipartFile file,
        @RequestParam(value = "category", required = false) ReferralAttachmentCategory category,
        @RequestParam(value = "displayName", required = false) String displayName,
        Authentication authentication
    ) {
        try {
            UUID userId = userService.getUserIdByUsername(authentication.getName());
            if (userId == null) {
                return ResponseEntity.badRequest().body(new MessageResponse(com.example.hms.utility.MessageUtil.resolve(USER_NOT_FOUND_MESSAGE)));
            }

            FileUploadService.StoredFileDescriptor descriptor =
                fileUploadService.uploadReferralAttachment(file, userId);

            ReferralAttachmentUploadResponseDTO response = ReferralAttachmentUploadResponseDTO.builder()
                .tempFileId(descriptor.storageKey())
                .publicUrl(descriptor.publicUrl())
                .displayName(StringUtils.hasText(displayName) ? displayName : descriptor.displayName())
                .category(category != null ? category : ReferralAttachmentCategory.OTHER)
                .contentType(descriptor.contentType())
                .sizeBytes(descriptor.sizeBytes())
                .build();

            return ResponseEntity.ok(response);
        } catch (IllegalArgumentException ex) {
            log.warn("Invalid referral attachment upload: {}", ex.getMessage());
            return ResponseEntity.badRequest().body(new MessageResponse(ex.getMessage()));
        } catch (com.example.hms.upload.UploadScanUnavailableException ex) {
            // The malware scan could not answer: the 503 (Retry-After) the global handler writes, not a 500.
            throw ex;
        } catch (IOException | RuntimeException ex) {
            log.error("Failed to upload referral attachment", ex);
            return ResponseEntity.internalServerError()
                .body(new MessageResponse(com.example.hms.utility.MessageUtil.resolve("response.referral.uploadFailed")));
        }
    }

    @Operation(
        summary = "Upload chart attachment",
        description = "Upload supplemental documents for patient chart updates"
    )
    @PostMapping(value = "/chart-attachments", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @UploadPolicy(UploadKind.CHART_ATTACHMENT)
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'DOCTOR','NURSE')")
    public ResponseEntity<Object> uploadChartAttachment(
        @RequestParam("file") MultipartFile file,
        @RequestParam(value = "label", required = false) String label,
        @RequestParam(value = "category", required = false) String category,
        Authentication authentication
    ) {
        try {
            UUID userId = userService.getUserIdByUsername(authentication.getName());
            if (userId == null) {
                return ResponseEntity.badRequest().body(new MessageResponse(com.example.hms.utility.MessageUtil.resolve(USER_NOT_FOUND_MESSAGE)));
            }

            FileUploadService.StoredFileDescriptor descriptor =
                fileUploadService.uploadChartAttachment(file, userId);

            ChartAttachmentUploadResponseDTO response = ChartAttachmentUploadResponseDTO.builder()
                .storageKey(descriptor.storageKey())
                .fileName(descriptor.displayName())
                .label(StringUtils.hasText(label) ? label : descriptor.displayName())
                .category(StringUtils.hasText(category) ? category : null)
                .contentType(descriptor.contentType())
                .sizeBytes(descriptor.sizeBytes())
                .sha256(descriptor.sha256())
                .downloadUrl(descriptor.publicUrl())
                .build();

            return ResponseEntity.ok(response);
        } catch (IllegalArgumentException ex) {
            log.warn("Invalid chart attachment upload: {}", ex.getMessage());
            return ResponseEntity.badRequest().body(new MessageResponse(ex.getMessage()));
        } catch (com.example.hms.upload.UploadScanUnavailableException ex) {
            // The malware scan could not answer: the 503 (Retry-After) the global handler writes, not a 500.
            throw ex;
        } catch (IOException | RuntimeException ex) {
            log.error("Failed to upload chart attachment", ex);
            return ResponseEntity.internalServerError()
                .body(new MessageResponse(com.example.hms.utility.MessageUtil.resolve("response.chart.uploadFailed")));
        }
    }

    /**
     * Mirrors {@code ChatController.CHAT_ROLES}: chat is open to every
     * authenticated hospital user (2026-08-23 role audit, decision C3);
     * per-thread participant gating in ChatMessageService is the real
     * protection.
     */
    private static final String CHAT_ATTACHMENT_ROLES = "isAuthenticated()";

    @Operation(
        summary = "Upload chat attachment (telehealth low-bandwidth)",
        description = "Upload a single PHOTO (≤10 MB, JPG/PNG/WebP) or AUDIO voice memo "
            + "(≤5 MB, Opus/AAC/MP3) to be linked on the next chat send. Restricted to chat-capable roles."
    )
    @PostMapping(value = "/chat-attachments", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @UploadPolicy(UploadKind.CHAT_ATTACHMENT)
    @PreAuthorize(CHAT_ATTACHMENT_ROLES)
    public ResponseEntity<Object> uploadChatAttachment(
        @RequestParam(value = "file") MultipartFile file,
        @RequestParam(value = "kind") ChatAttachmentKind kind,
        @RequestParam(value = "durationSeconds", required = false) Integer durationSeconds,
        Authentication authentication
    ) {
        try {
            UUID userId = userService.getUserIdByUsername(authentication.getName());
            if (userId == null) {
                return ResponseEntity.badRequest().body(new MessageResponse(com.example.hms.utility.MessageUtil.resolve(USER_NOT_FOUND_MESSAGE)));
            }

            if (kind == ChatAttachmentKind.AUDIO
                && (durationSeconds == null || durationSeconds < 1 || durationSeconds > 90)) {
                return ResponseEntity.badRequest()
                    .body(new MessageResponse(com.example.hms.utility.MessageUtil.resolve("response.voice.durationInvalid")));
            }
            if (kind == ChatAttachmentKind.PHOTO && durationSeconds != null) {
                return ResponseEntity.badRequest()
                    .body(new MessageResponse(com.example.hms.utility.MessageUtil.resolve("response.photo.durationInvalid")));
            }

            FileUploadService.StoredFileDescriptor descriptor =
                fileUploadService.uploadChatAttachment(file, kind, userId);

            ChatAttachmentDTO response = ChatAttachmentDTO.builder()
                .storageKey(descriptor.storageKey())
                .publicUrl(descriptor.publicUrl())
                .displayName(descriptor.displayName())
                .contentType(descriptor.contentType())
                .sizeBytes(descriptor.sizeBytes())
                .sha256(descriptor.sha256())
                .kind(kind)
                .durationSeconds(durationSeconds)
                .build();

            return ResponseEntity.ok(response);
        } catch (IllegalArgumentException ex) {
            log.warn("Invalid chat attachment upload: {}", ex.getMessage());
            return ResponseEntity.badRequest().body(new MessageResponse(ex.getMessage()));
        } catch (com.example.hms.upload.UploadScanUnavailableException ex) {
            // The malware scan could not answer: the 503 (Retry-After) the global handler writes, not a 500.
            throw ex;
        } catch (IOException | RuntimeException ex) {
            log.error("Failed to upload chat attachment", ex);
            return ResponseEntity.internalServerError()
                .body(new MessageResponse(com.example.hms.utility.MessageUtil.resolve("response.chat.uploadFailed")));
        }
    }
}