package com.example.hms.architecture;

import com.example.hms.controller.PatientStoryboardController;
import com.example.hms.controller.pharmacy.DispenseController;
import com.example.hms.payload.dto.pharmacy.DispensePatientStripDTO;
import com.example.hms.security.ClinicalActor;
import com.example.hms.testsupport.ControllerMappingRegistry;
import com.example.hms.testsupport.SourceScan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerExecutionChain;
import org.springframework.web.servlet.HandlerMapping;

import java.io.IOException;
import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * R116-RT1-M1: the pharmacy verifier could fill an order and was refused the patient summary, so the dispense form
 * showed them no age, weight or allergies. The class: a role that dispenses without the patient strip. Every
 * dispensing role is admitted to the form's own strip, the form asks for it for every role but the ones the chart
 * summary admits, and the strip stays the few fields a fill needs.
 */
@DisplayName("R116-RT1-M1: every role that dispenses sees the patient strip on the dispense form")
class DispensePatientStripGuardTest {

    private static final Path PHARMACY = Path.of("../hospital-portal/src/app/pharmacy");
    private static final Pattern QUOTED_ROLE = Pattern.compile("'(?:ROLE_)?([A-Z_]+)'");

    @Test
    @DisplayName("the strip has the gate of the fill, which names every dispensing role")
    void theStripHasTheGateOfTheFill() {
        String strip = gate(DispenseController.class, "getPatientStrip");
        assertThat(strip).isEqualTo(gate(DispenseController.class, "dispense"));
        assertThat(rolesOf(strip)).as("a role added to DISPENSING_ROLES" + SourceScan.MANDATE).isEqualTo(dispensingRoles());
    }

    @Test
    @DisplayName("the dispense form offers the fill to those roles and reads the strip or the chart for each")
    void theFormReadsAStripForEveryDispensingRole() throws IOException {
        String page = read("dispensing.ts");
        assertThat(rolesOf(between(page, "readsOnly(): boolean {", "\n  }"))).isEqualTo(dispensingRoles());

        Set<String> chartReaders = rolesOf(between(page, "readsChart(): boolean {", "\n  }"));
        assertThat(rolesOf(gate(PatientStoryboardController.class, "getStoryboard")))
            .as("a role sent to the chart summary is one it admits").containsAll(chartReaders);

        String header = between(read("dispensing.html"), "<app-patient-safety-header", "/>");
        assertThat(header).contains("[patientId]=\"selectedPrescription?.patient?.id\"")
            .contains("[dispensePrescriptionId]=\"readsChart() ? null : selectedPrescription?.id\"");
    }

    @Test
    @DisplayName("the strip carries what a fill needs and nothing else of the record")
    void theStripStaysMinimal() {
        assertThat(componentsOf(DispensePatientStripDTO.class)).containsExactlyInAnyOrder("patientId", "dateOfBirth",
            "ageYears", "gender", "latestWeightKg", "latestWeightRecordedAt", "latestWeightHospitalName", "allergies",
            "allergiesWithheld");
        assertThat(componentsOf(DispensePatientStripDTO.Allergy.class))
            .containsExactlyInAnyOrder("id", "allergenDisplay", "severity");
    }

    /** The access audit and the restricted-chart check both find the patient by this path variable. */
    @Test
    @DisplayName("the route names the patient, so the read is audited as a patient read")
    void theRouteNamesThePatient() throws Exception {
        UUID patient = UUID.randomUUID();
        MockHttpServletRequest request = new MockHttpServletRequest("GET",
            "/pharmacy/dispense/prescription/" + UUID.randomUUID() + "/patient/" + patient + "/strip");
        HandlerExecutionChain chain = ControllerMappingRegistry.mapping().getHandler(request);
        assertThat(chain).isNotNull();
        assertThat(((HandlerMethod) chain.getHandler()).getMethod().getName()).isEqualTo("getPatientStrip");
        Map<?, ?> variables = (Map<?, ?>) request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
        assertThat(variables.get("patientId")).isEqualTo(patient.toString());
    }

    private static Set<String> dispensingRoles() {
        return ClinicalActor.DISPENSING_ROLES.stream().map(role -> role.replaceFirst("^ROLE_", ""))
            .collect(Collectors.toCollection(TreeSet::new));
    }

    private static Set<String> componentsOf(Class<?> type) {
        return Arrays.stream(type.getRecordComponents()).map(RecordComponent::getName).collect(Collectors.toSet());
    }

    private static String gate(Class<?> controller, String methodName) {
        Method method = Arrays.stream(controller.getDeclaredMethods())
            .filter(m -> m.getName().equals(methodName)).findFirst().orElseThrow();
        return method.getAnnotation(PreAuthorize.class).value();
    }

    private static Set<String> rolesOf(String expression) {
        Set<String> roles = new TreeSet<>();
        Matcher matcher = QUOTED_ROLE.matcher(expression);
        while (matcher.find()) {
            roles.add(matcher.group(1));
        }
        return roles;
    }

    private static String between(String text, String from, String to) {
        int start = text.indexOf(from);
        assertThat(start).as(from).isNotNegative();
        return text.substring(start, text.indexOf(to, start));
    }

    private static String read(String file) throws IOException {
        return Files.readString(PHARMACY.resolve(file), StandardCharsets.UTF_8).replace("\r\n", "\n");
    }
}
