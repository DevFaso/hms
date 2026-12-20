package com.example.hms.service.support;

import com.example.hms.payload.dto.LabResultResponseDTO;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA D4152 (coordinator's decision 2026-11-28): an administrator's copy of a critical result carries the test, the
 * patient's identity, the times, the acknowledgement and who gave it — never the value or anything clinical. Every
 * field of the clinical DTO is filled; a field that comes out must be on the list below, so a clinical field added
 * to the DTO later stays off the administrator's copy until someone decides otherwise.
 */
class LabResultAdministrativeViewTest {

    private static final Set<String> ADMINISTRATOR_READS = Set.of(
        "id", "labOrderId", "labOrderCode", "orderPriority", "labTestCode", "labTestName",
        "labTestDefinitionMissing", "patientId", "patientFullName", "patientMrn", "hospitalId", "hospitalName",
        "performingHospitalId", "performingLabName", "orderedByName", "resultDate", "released", "releasedAt",
        "acknowledged", "acknowledgedAt", "acknowledgedBy", "criticalNotifiedAt", "criticalEscalatedAt",
        "criticalEscalationLevel", "criticalReadBackAt", "criticalReadBackBy", "criticalAckRole",
        "criticalAckChannel", "createdAt", "updatedAt", "supersedesResultId",
        // QA D5020: the copy says so, for the « Non affiché » cell.
        "valueWithheld");

    private static final Set<String> NEVER = Set.of(
        "resultValue", "resultUnit", "referenceRanges", "gradedReferenceRange", "severityFlag", "notes",
        "trendHistory", "criticalReadBackValue", "criticalReadBackRefusedValue", "components",
        "workflowVersion", "supersededResultValue", "correctionReason", "criticalCommunicationReadBack");

    @Test
    void anAdministratorsCopyCarriesOnlyTheFieldsTheyRead() throws Exception {
        LabResultResponseDTO clinical = new LabResultResponseDTO();
        for (Field field : fields()) {
            field.setAccessible(true);
            Object value = sample(field.getType());
            if (value != null) {
                field.set(clinical, value);
            }
        }

        LabResultResponseDTO admin = LabResultAdministrativeView.criticalResult(clinical);

        assertThat(admin.getWorkflowVersion()).isNull();
        Set<String> leaked = new TreeSet<>();
        for (Field field : fields()) {
            field.setAccessible(true);
            Object value = field.get(admin);
            boolean set = value != null && !Boolean.FALSE.equals(value) && !(value instanceof List<?> list && list.isEmpty())
                && !(value instanceof Short s && s == 0);
            if (set && !ADMINISTRATOR_READS.contains(field.getName())) {
                leaked.add(field.getName());
            }
        }
        assertThat(leaked).as("clinical fields on the administrator's copy").isEmpty();
        assertThat(ADMINISTRATOR_READS).doesNotContainAnyElementsOf(NEVER);
        assertThat(admin.getLabTestName()).isEqualTo(clinical.getLabTestName());
        assertThat(admin.getCriticalReadBackBy()).isEqualTo(clinical.getCriticalReadBackBy());
        // Review of #1411 (F2): the correction badge needs the id of the replaced result.
        assertThat(admin.getSupersedesResultId()).isEqualTo(clinical.getSupersedesResultId()).isNotNull();
    }

    private static List<Field> fields() {
        List<Field> out = new ArrayList<>();
        for (Field field : LabResultResponseDTO.class.getDeclaredFields()) {
            if (!Modifier.isStatic(field.getModifiers())) {
                out.add(field);
            }
        }
        return out;
    }

    private static Object sample(Class<?> type) {
        if (type == String.class) {
            return "x";
        }
        if (type == boolean.class || type == Boolean.class) {
            return true;
        }
        if (type == Long.class || type == long.class) return 3L;
        if (type == short.class || type == Short.class) {
            return (short) 2;
        }
        if (type == LocalDateTime.class) {
            return LocalDateTime.of(2026, 11, 28, 16, 52);
        }
        if (type == LocalDate.class) {
            return LocalDate.of(1981, 6, 14);
        }
        if (type == List.class) {
            return List.of(new Object());
        }
        try {
            return type.getDeclaredConstructor().newInstance();
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }
}
