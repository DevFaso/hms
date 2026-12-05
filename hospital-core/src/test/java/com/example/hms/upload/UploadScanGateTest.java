package com.example.hms.upload;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import com.example.hms.exception.GlobalExceptionHandler;
import com.example.hms.i18n.TestMessageSources;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.service.AuditEventLogService;
import com.example.hms.testsupport.UploadSamples;
import com.example.hms.utility.MessageUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.context.MessageSource;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The malware scan in front of every upload handler, with ClamAV talking to a
 * clamd stand-in: an infected file and a file the scanner could not check are
 * both refused before the handler runs (so nothing is stored), in the
 * caller's language; an infected one is audited without its content.
 */
@DisplayName("ClamAV: an upload the scanner does not clear never reaches its handler")
class UploadScanGateTest {

    private static final AtomicInteger HANDLED = new AtomicInteger();

    @RestController
    static class Endpoints {
        @PostMapping(value = "/files/m16-scan-photo", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
        @UploadPolicy(UploadKind.PATIENT_PHOTO)
        String photo(@RequestParam("file") MultipartFile file) {
            HANDLED.incrementAndGet();
            return "stored";
        }
    }

    private final AuditEventLogService audit = mock(AuditEventLogService.class);
    private FakeClamd clamd;
    private MockMvc mvc;
    private MessageSource previous;

    @BeforeEach
    void setUp() throws IOException {
        previous = (MessageSource) ReflectionTestUtils.getField(MessageUtil.class, "messageSource");
        MessageUtil.setMessageSource(TestMessageSources.bundles());
        HANDLED.set(0);
        clamd = new FakeClamd(FakeClamd.Mode.SCAN, 1024 * 1024);
        ClamAvUploadScanner scanner = new ClamAvUploadScanner(
            new ClamAvClient(clamd.host(), clamd.port(), 500, 1024 * 1024));
        DefaultListableBeanFactory beans = new DefaultListableBeanFactory();
        beans.registerSingleton("auditEventLogService", audit);
        beans.registerSingleton("uploadScanGate",
            new UploadScanGate(scanner, beans.getBeanProvider(AuditEventLogService.class)));
        mvc = MockMvcBuilders.standaloneSetup(new Endpoints())
            .addInterceptors(new UploadAdmissionInterceptor(beans.getBeanProvider(UploadLimiter.class),
                beans.getBeanProvider(UploadScanGate.class)))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
    }

    @AfterEach
    void restore() throws IOException {
        MessageUtil.setMessageSource(previous);
        clamd.close();
    }

    /** A real JPEG (the content check passes) that also carries the EICAR test string. */
    private static MockMultipartFile infectedPhoto() {
        byte[] jpeg = UploadSamples.jpeg();
        byte[] eicar = FakeClamd.eicar();
        byte[] both = Arrays.copyOf(jpeg, jpeg.length + eicar.length);
        System.arraycopy(eicar, 0, both, jpeg.length, eicar.length);
        return new MockMultipartFile("file", "visage.jpg", "image/jpeg", both);
    }

    @Test
    @DisplayName("a clean file is scanned and reaches its handler")
    void cleanPasses() throws Exception {
        byte[] jpeg = UploadSamples.jpeg();

        mvc.perform(multipart("/files/m16-scan-photo").file(new MockMultipartFile("file", "visage.jpg",
                "image/jpeg", jpeg)))
            .andExpect(status().isOk());

        assertThat(HANDLED).hasValue(1);
        assertThat(clamd.lastStream()).isEqualTo(jpeg);
        verify(audit, never()).logEvent(any());
    }

    @Test
    @DisplayName("an infected file is refused in French before the handler, and audited without its content")
    void infectedIsRefusedAndAudited() throws Exception {
        MockMultipartFile infected = infectedPhoto();

        mvc.perform(multipart("/files/m16-scan-photo").file(infected).locale(Locale.FRENCH))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.message").value("Ce fichier a été refusé par le contrôle de sécurité."));

        assertThat(HANDLED).hasValue(0);
        ArgumentCaptor<AuditEventRequestDTO> event = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(audit).logEvent(event.capture());
        assertThat(event.getValue().getEventType()).isEqualTo(AuditEventType.SECURITY_ALERT_TRIGGERED);
        assertThat(event.getValue().getStatus()).isEqualTo(AuditStatus.FAILURE);
        assertThat(event.getValue().getDetails()).isInstanceOf(Map.class);
        @SuppressWarnings("unchecked")
        Map<String, Object> details = (Map<String, Object>) event.getValue().getDetails();
        assertThat(details).containsEntry("uploadKind", "PATIENT_PHOTO")
            .containsEntry("sizeBytes", infected.getSize())
            .containsEntry("fileNameSha256", UploadScanGate.hashOf("visage.jpg"));
        String recorded = String.valueOf(details) + event.getValue().getEventDescription();
        assertThat(recorded).as("no file name, no signature, no content in the audit")
            .doesNotContain("visage").doesNotContain("Eicar").doesNotContain("EICAR");
    }

    @Test
    @DisplayName("a scanner that does not answer refuses the upload (503, Retry-After) in Spanish: fail closed")
    void unavailableFailsClosed() throws Exception {
        clamd.mode(FakeClamd.Mode.SILENT);

        mvc.perform(multipart("/files/m16-scan-photo").file(new MockMultipartFile("file", "visage.jpg",
                "image/jpeg", UploadSamples.jpeg())).locale(Locale.forLanguageTag("es")))
            .andExpect(status().isServiceUnavailable())
            .andExpect(header().string("Retry-After", "30"))
            .andExpect(jsonPath("$.message").value(
                "El control de seguridad de archivos no está disponible en este momento. No se guardó nada; "
                    + "inténtelo de nuevo en un momento."));

        assertThat(HANDLED).hasValue(0);
    }

    @Test
    @DisplayName("an error reply from the scanner refuses the upload too")
    void errorReplyFailsClosed() throws Exception {
        clamd.mode(FakeClamd.Mode.ERROR);

        mvc.perform(multipart("/files/m16-scan-photo").file(new MockMultipartFile("file", "visage.jpg",
                "image/jpeg", UploadSamples.jpeg())).locale(Locale.ENGLISH))
            .andExpect(status().isServiceUnavailable());

        assertThat(HANDLED).hasValue(0);
    }

    @Test
    @DisplayName("a file longer than the scanner accepts is refused, in French")
    void tooLongToScanIsRefused() throws Exception {
        ClamAvUploadScanner small = new ClamAvUploadScanner(new ClamAvClient(clamd.host(), clamd.port(), 500, 16));
        DefaultListableBeanFactory beans = new DefaultListableBeanFactory();
        beans.registerSingleton("uploadScanGate", new UploadScanGate(small, beans.getBeanProvider(
            AuditEventLogService.class)));
        MockMvc limited = MockMvcBuilders.standaloneSetup(new Endpoints())
            .addInterceptors(new UploadAdmissionInterceptor(beans.getBeanProvider(UploadLimiter.class),
                beans.getBeanProvider(UploadScanGate.class)))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();

        limited.perform(multipart("/files/m16-scan-photo").file(new MockMultipartFile("file", "visage.jpg",
                "image/jpeg", UploadSamples.jpeg())).locale(Locale.FRENCH))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.message").value(
                "Ce fichier est trop volumineux pour le contrôle de sécurité. Envoyez un fichier plus petit."));

        assertThat(HANDLED).hasValue(0);
    }

    @Test
    @DisplayName("without CLAMAV_HOST nothing is scanned and nothing is refused")
    void noScannerConfigured() throws Exception {
        UploadScanner none = mock(UploadScanner.class);
        when(none.enforced()).thenReturn(false);
        UploadScanGate gate = new UploadScanGate(none, null);

        gate.admit(infectedPhoto(), UploadKind.PATIENT_PHOTO);

        verify(none, never()).scan(any());
    }
}
