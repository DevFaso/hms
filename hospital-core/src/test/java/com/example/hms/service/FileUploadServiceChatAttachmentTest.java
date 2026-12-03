package com.example.hms.service;

import com.example.hms.enums.ChatAttachmentKind;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FileUploadServiceChatAttachmentTest {

    private static final UUID UPLOADER = UUID.fromString("11111111-1111-1111-1111-111111111111");

    private FileUploadService service;

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() {
        service = new FileUploadService(new com.example.hms.storage.LocalFileStorage(tempDir));
        ReflectionTestUtils.setField(service, "publicBaseUrl", "https://hms.example");
        ReflectionTestUtils.setField(service, "backendBaseUrl", "http://localhost:8081");
    }

    @Test
    void storedPhotoContainsPixelsWithoutSourceMetadata() throws IOException {
        byte[] image = com.example.hms.testsupport.UploadSamples.decodableJpeg();
        var tagged = new java.io.ByteArrayOutputStream();
        tagged.write(image, 0, 2);
        byte[] marker = "Exif\0\0synthetic GPS marker".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        tagged.write(new byte[]{(byte) 0xff, (byte) 0xe1, 0, (byte) (marker.length + 2)});
        tagged.write(marker);
        tagged.write(image, 2, image.length - 2);
        var file = new MockMultipartFile("file", "photo.jpg", "image/jpeg", tagged.toByteArray());
        var descriptor = service.uploadChatAttachment(file, ChatAttachmentKind.PHOTO, UPLOADER);
        byte[] stored = Files.readAllBytes(tempDir.resolve(descriptor.storageKey().substring("/uploads/".length())));
        assertFalse(new String(stored, java.nio.charset.StandardCharsets.ISO_8859_1).contains("synthetic GPS marker"));
        assertEquals(2, javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(stored)).getWidth());
        assertEquals(stored.length, descriptor.sizeBytes());
    }

    @Test
    void uploadChatAttachment_storesPhotoAndReturnsDescriptor() throws IOException {
        byte[] payload = com.example.hms.testsupport.UploadSamples.decodableJpeg();
        MockMultipartFile file = new MockMultipartFile(
            "file", "patient-rash.jpg", "image/jpeg", payload);

        FileUploadService.StoredFileDescriptor descriptor =
            service.uploadChatAttachment(file, ChatAttachmentKind.PHOTO, UPLOADER);

        String storageKey = descriptor.storageKey();
        UUID otherUploader = UUID.randomUUID();
        assertNotNull(storageKey);
        service.requireOwnChatUpload(storageKey, UPLOADER);
        assertThrows(IllegalArgumentException.class, () -> service.requireOwnChatUpload(storageKey, otherUploader));
        assertTrue(descriptor.storageKey().startsWith("/uploads/chat-attachments/"));
        assertTrue(descriptor.sizeBytes() > 0);
        assertEquals("image/jpeg", descriptor.contentType());
        assertNotNull(descriptor.sha256());
        assertEquals(64, descriptor.sha256().length());

        Path stored = tempDir.resolve("chat-attachments")
            .resolve(descriptor.storageKey().substring("/uploads/chat-attachments/".length()));
        assertTrue(Files.exists(stored));
    }

    @Test
    void uploadChatAttachment_storesAudio() throws IOException {
        byte[] payload = com.example.hms.testsupport.UploadSamples.ogg(1024);
        MockMultipartFile file = new MockMultipartFile(
            "file", "memo.ogg", "audio/ogg", payload);

        FileUploadService.StoredFileDescriptor descriptor =
            service.uploadChatAttachment(file, ChatAttachmentKind.AUDIO, UPLOADER);

        assertTrue(descriptor.storageKey().contains("/chat-attachments/"));
        assertTrue(descriptor.storageKey().endsWith(".ogg"));
        assertEquals("audio/ogg", descriptor.contentType());
    }

    @Test
    void uploadChatAttachment_rejectsNullKind() {
        MockMultipartFile file = new MockMultipartFile("file", "x.jpg", "image/jpeg", new byte[]{1});
        assertThrows(IllegalArgumentException.class,
            () -> service.uploadChatAttachment(file, null, UPLOADER));
    }

    @Test
    void uploadChatAttachment_rejectsEmptyFile() {
        MockMultipartFile file = new MockMultipartFile("file", "x.jpg", "image/jpeg", new byte[0]);
        assertThrows(IllegalArgumentException.class,
            () -> service.uploadChatAttachment(file, ChatAttachmentKind.PHOTO, UPLOADER));
    }

    @Test
    void uploadChatAttachment_rejectsPhotoOverTenMegabytes() {
        byte[] huge = new byte[(10 * 1024 * 1024) + 1];
        MockMultipartFile file = new MockMultipartFile("file", "x.jpg", "image/jpeg", huge);
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
            () -> service.uploadChatAttachment(file, ChatAttachmentKind.PHOTO, UPLOADER));
        assertTrue(ex.getMessage().contains("photo"), ex.getMessage());
    }

    @Test
    void uploadChatAttachment_rejectsAudioOverFiveMegabytes() {
        byte[] huge = new byte[(5 * 1024 * 1024) + 1];
        MockMultipartFile file = new MockMultipartFile("file", "x.ogg", "audio/ogg", huge);
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
            () -> service.uploadChatAttachment(file, ChatAttachmentKind.AUDIO, UPLOADER));
        assertTrue(ex.getMessage().contains("voice"), ex.getMessage());
    }

    @Test
    void uploadChatAttachment_rejectsUnsupportedPhotoExtension() {
        MockMultipartFile file = new MockMultipartFile("file", "x.gif", "image/gif", new byte[]{1});
        assertThrows(IllegalArgumentException.class,
            () -> service.uploadChatAttachment(file, ChatAttachmentKind.PHOTO, UPLOADER));
    }

    @Test
    void uploadChatAttachment_storesTheTypeOfTheContentWhateverTheClientDeclared() throws IOException {
        MockMultipartFile file = new MockMultipartFile("file", "x.jpg", "application/pdf", com.example.hms.testsupport.UploadSamples.decodableJpeg());
        assertEquals("image/jpeg",
            service.uploadChatAttachment(file, ChatAttachmentKind.PHOTO, UPLOADER).contentType());
    }

    @Test
    void uploadChatAttachment_rejectsContentThatIsNotWhatTheNameSays() throws IOException {
        MockMultipartFile html = new MockMultipartFile("file", "x.jpg", "image/jpeg", com.example.hms.testsupport.UploadSamples.html());
        assertThrows(IllegalArgumentException.class,
            () -> service.uploadChatAttachment(html, ChatAttachmentKind.PHOTO, UPLOADER));
        MockMultipartFile photoAsVoice = new MockMultipartFile("file", "x.ogg", "audio/ogg", com.example.hms.testsupport.UploadSamples.decodableJpeg());
        assertThrows(IllegalArgumentException.class,
            () -> service.uploadChatAttachment(photoAsVoice, ChatAttachmentKind.AUDIO, UPLOADER));
    }

    @Test
    void uploadChatAttachment_rejectsUnsupportedAudioExtension() {
        MockMultipartFile file = new MockMultipartFile("file", "x.flac", "audio/flac", new byte[]{1});
        assertThrows(IllegalArgumentException.class,
            () -> service.uploadChatAttachment(file, ChatAttachmentKind.AUDIO, UPLOADER));
    }

    // ---- resolveChatAttachment: server-side re-derivation from disk ----

    @Test
    void resolveChatAttachment_rebuildsDescriptorFromDiskForPhoto() throws IOException {
        byte[] payload = com.example.hms.testsupport.UploadSamples.decodableJpeg();
        MockMultipartFile file = new MockMultipartFile(
            "file", "rash.jpg", "image/jpeg", payload);
        FileUploadService.StoredFileDescriptor uploaded =
            service.uploadChatAttachment(file, ChatAttachmentKind.PHOTO, UPLOADER);

        FileUploadService.StoredFileDescriptor resolved =
            service.resolveChatAttachment(uploaded.storageKey(), ChatAttachmentKind.PHOTO);

        assertEquals(uploaded.storageKey(), resolved.storageKey());
        assertEquals("image/jpeg", resolved.contentType());
        assertEquals(uploaded.sizeBytes(), resolved.sizeBytes());
        // SHA-256 must match — proves it's recomputed from disk, not echoed from caller.
        assertEquals(uploaded.sha256(), resolved.sha256());
    }

    @Test
    void resolveChatAttachment_rejectsBlankStorageKey() {
        assertThrows(IllegalArgumentException.class,
            () -> service.resolveChatAttachment("   ", ChatAttachmentKind.PHOTO));
    }

    @Test
    void resolveChatAttachment_rejectsKeyWithoutExpectedPrefix() {
        assertThrows(IllegalArgumentException.class,
            () -> service.resolveChatAttachment("/uploads/chart-attachments/x.jpg", ChatAttachmentKind.PHOTO));
    }

    @Test
    void resolveChatAttachment_rejectsPathTraversalInKey() {
        assertThrows(IllegalArgumentException.class,
            () -> service.resolveChatAttachment("/uploads/chat-attachments/../../etc/passwd", ChatAttachmentKind.PHOTO));
    }

    @Test
    void resolveChatAttachment_rejectsMissingFileOnDisk() {
        assertThrows(IllegalArgumentException.class,
            () -> service.resolveChatAttachment("/uploads/chat-attachments/does-not-exist.jpg", ChatAttachmentKind.PHOTO));
    }

    @Test
    void resolveChatAttachment_rejectsKindMismatchAgainstStoredFile() throws IOException {
        MockMultipartFile file = new MockMultipartFile(
            "file", "v.ogg", "audio/ogg", com.example.hms.testsupport.UploadSamples.ogg());
        FileUploadService.StoredFileDescriptor uploaded =
            service.uploadChatAttachment(file, ChatAttachmentKind.AUDIO, UPLOADER);
        String storageKey = uploaded.storageKey();

        // Caller declares PHOTO but the on-disk file is .ogg → must reject.
        assertThrows(IllegalArgumentException.class,
            () -> service.resolveChatAttachment(storageKey, ChatAttachmentKind.PHOTO));
    }
}
