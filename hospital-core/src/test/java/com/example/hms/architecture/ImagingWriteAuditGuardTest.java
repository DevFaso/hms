package com.example.hms.architecture;

import com.example.hms.controller.ImagingOrderController;
import com.example.hms.controller.ImagingResultController;
import com.example.hms.controller.ImagingStudyImageController;
import com.example.hms.controller.InvoicePayerShareController;
import com.example.hms.enums.AuditEventType;
import com.example.hms.security.audit.WriteAudited;
import com.example.hms.testsupport.SourceScan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA R115: the audit journal read every imaging write (the patient's arrival, a report written, a
 * report signed) as « created: imaging order ». The laboratory's writes are each named; imaging's
 * are too:
 * <ul>
 *   <li>every write handler of the imaging controllers names an {@code IMAGING_*} event and its
 *       entity ({@link WriteAudited}), or opts out because its service audits the write itself,
 *       with the reason;</li>
 *   <li>every {@code IMAGING_*} event has its name in the portal's three languages, and none of
 *       them shares a name with another: two different acts never read the same.</li>
 * </ul>
 */
@DisplayName("Audit journal: every imaging write is named for what was done")
class ImagingWriteAuditGuardTest {

    private static final List<Class<?>> IMAGING_WRITE_CONTROLLERS =
        List.of(ImagingOrderController.class, ImagingResultController.class, ImagingStudyImageController.class);

    private static final Path PORTAL_I18N = Path.of("../hospital-portal/src/assets/i18n");

    private static boolean isWrite(Method method) {
        return method.isAnnotationPresent(PostMapping.class) || method.isAnnotationPresent(PutMapping.class)
            || method.isAnnotationPresent(PatchMapping.class) || method.isAnnotationPresent(DeleteMapping.class);
    }

    /** What is wrong with a write handler's audit naming, or null. */
    private static String unnamed(Method method) {
        WriteAudited audited = AnnotatedElementUtils.findMergedAnnotation(method, WriteAudited.class);
        if (audited == null) {
            return "names no event (@WriteAudited)";
        }
        if (audited.skip()) {
            // Its service audits the write itself: the reason says with what.
            return audited.reason().isBlank() ? "opts out without saying which event replaces the row" : null;
        }
        if (audited.eventType().length != 1 || !audited.eventType()[0].name().startsWith("IMAGING_")) {
            return "names no IMAGING_ event";
        }
        return audited.entity().startsWith("IMAGING_") ? null : "names no imaging entity";
    }

    @Test
    void everyImagingWriteHandlerNamesItsEvent() throws NoSuchMethodException {
        List<String> offenders = new ArrayList<>();
        int writes = 0;
        List<Method> handlers = new ArrayList<>();
        for (Class<?> controller : IMAGING_WRITE_CONTROLLERS) {
            Arrays.stream(controller.getDeclaredMethods()).filter(ImagingWriteAuditGuardTest::isWrite)
                .forEach(handlers::add);
        }
        // The desk's write on an imaging order lives with billing.
        handlers.add(InvoicePayerShareController.class.getDeclaredMethod("recordImagingPreAuthorisation",
            java.util.UUID.class, com.example.hms.payload.dto.billing.PreAuthorisationRequestDTO.class));
        for (Method handler : handlers) {
            writes++;
            String problem = unnamed(handler);
            if (problem != null) {
                offenders.add(handler.getDeclaringClass().getSimpleName() + "." + handler.getName() + " " + problem);
            }
        }
        assertThat(writes).as("the imaging writes were found").isGreaterThan(15);
        assertThat(offenders)
            .as("an imaging write the audit journal would read as « created / updated: imaging order »: name its"
                + " event with @WriteAudited(entity, eventType = IMAGING_...) and state the record written"
                + " (ImagingWriteAudit)" + SourceScan.MANDATE)
            .isEmpty();
    }

    @Test
    void everyImagingEventIsNamedInThePortalsThreeLanguages_andNoTwoReadTheSame() throws IOException {
        List<String> events = Arrays.stream(AuditEventType.values()).map(Enum::name)
            .filter(name -> name.startsWith("IMAGING_")).toList();
        assertThat(events).contains("IMAGING_REPORT_SIGNED", "IMAGING_PATIENT_CHECKED_IN", "IMAGING_REPORT_CREATED");
        JsonMapper json = JsonMapper.builder().build();
        for (String language : List.of("en", "fr", "es")) {
            JsonNode names = json.readTree(Files.readString(PORTAL_I18N.resolve(language + ".json"),
                StandardCharsets.UTF_8)).path("PORTAL").path("ENUM").path("AUDIT_EVENT_TYPE");
            Set<String> seen = new TreeSet<>();
            for (String event : events) {
                String name = names.path(event).asString("");
                assertThat(name).as("%s.json names the audit event %s", language, event).isNotBlank();
                assertThat(seen.add(name)).as("%s.json: the name of %s (« %s ») is another imaging event's too",
                    language, event, name).isTrue();
            }
        }
    }
}
