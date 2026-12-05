package com.example.hms.controller;

import com.example.hms.enums.ChatAttachmentKind;
import com.example.hms.service.FileUploadService;
import com.example.hms.service.UserService;
import com.example.hms.upload.UploadScanUnavailableException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.MessageSource;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * A malware scan that cannot answer reaches the global handler (503 with
 * Retry-After) from every upload of this controller, instead of the generic
 * "upload failed" 500 its catch-all writes.
 */
@DisplayName("An unavailable malware scan is a 503 on every FileUploadController upload, never a 500")
class FileUploadControllerScanUnavailableTest {

    private final FileUploadService files = mock(FileUploadService.class);
    private final UserService users = mock(UserService.class);
    private final FileUploadController controller =
        new FileUploadController(files, users, mock(MessageSource.class));
    private final MockMultipartFile file = new MockMultipartFile("file", "a.pdf", "application/pdf", new byte[] {1});
    private final Authentication caller = new UsernamePasswordAuthenticationToken("nurse", "n/a");

    @BeforeEach
    void setUp() throws Exception {
        when(users.getUserIdByUsername(anyString())).thenReturn(UUID.randomUUID());
        when(files.uploadProfileImage(any(), any())).thenThrow(new UploadScanUnavailableException());
        when(files.uploadReferralAttachment(any(), any())).thenThrow(new UploadScanUnavailableException());
        when(files.uploadChartAttachment(any(), any())).thenThrow(new UploadScanUnavailableException());
        when(files.uploadChatAttachment(any(), any(), any())).thenThrow(new UploadScanUnavailableException());
    }

    @Test
    @DisplayName("profile image, referral, chart and chat uploads pass the refusal on")
    void everyUploadPassesItOn() {
        assertThatThrownBy(() -> controller.uploadProfileImage(file, caller))
            .isInstanceOf(UploadScanUnavailableException.class);
        assertThatThrownBy(() -> controller.uploadReferralAttachment(file, null, null, caller))
            .isInstanceOf(UploadScanUnavailableException.class);
        assertThatThrownBy(() -> controller.uploadChartAttachment(file, null, null, caller))
            .isInstanceOf(UploadScanUnavailableException.class);
        assertThatThrownBy(() -> controller.uploadChatAttachment(file, ChatAttachmentKind.PHOTO, null, caller))
            .isInstanceOf(UploadScanUnavailableException.class);
    }
}
