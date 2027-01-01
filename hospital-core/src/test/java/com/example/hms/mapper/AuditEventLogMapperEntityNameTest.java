package com.example.hms.mapper;

import com.example.hms.model.AuditEventLog;
import com.example.hms.payload.dto.AuditEventLogResponseDTO;
import com.example.hms.repository.EncounterRepository;
import com.example.hms.repository.PatientProxyRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.security.audit.AuditSubjectNames;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/** The audit log names the record a row is about, from the row's own column, and never a person. */
class AuditEventLogMapperEntityNameTest {

    private static final String ID = "7f1c0d5e-0000-4000-8000-000000000001";

    private static AuditEventLog row(String entityType, String resourceName) {
        return AuditEventLog.builder().entityType(entityType).resourceId(ID).resourceName(resourceName).build();
    }

    private final AuditEventLogMapper mapper = new AuditEventLogMapper(
        new AuditSubjectNames(mock(PatientRepository.class), mock(UserRepository.class),
            mock(UserRoleHospitalAssignmentRepository.class), mock(PatientProxyRepository.class)),
        mock(EncounterRepository.class));

    /** Every view the portal reads carries the name: the audit log's page, the search, one row. */
    @Test
    void everyViewCarriesTheNameOfAHospitalRowAndNoneForAPatientRow() {
        var rows = List.of(row("HOSPITAL", "Clinique du Fleuve"), row("PATIENT", "Awa Traoré"));

        assertThat(mapper.toPage(new PageImpl<>(rows)).getContent())
            .extracting(AuditEventLogResponseDTO::getEntityName)
            .containsExactly("Clinique du Fleuve", null);
        assertThat(mapper.toDtosLite(rows))
            .extracting(AuditEventLogResponseDTO::getEntityName)
            .containsExactly("Clinique du Fleuve", null);
        assertThat(mapper.toDto(rows.get(0)).getEntityName()).isEqualTo("Clinique du Fleuve");
        assertThat(mapper.toDtoLite(rows.get(1)).getEntityName()).isNull();
    }

    /** The cross-tenant read audit keeps the view it served as both the id and the name of a HOSPITAL row. */
    @Test
    void theRouteOfAReadIsNotAName() {
        String view = "hospitals/search?q=fleuve";
        var read = AuditEventLog.builder().entityType("HOSPITAL").resourceId(view).resourceName(view).build();
        assertThat(AuditEventLogMapper.entityName(read)).isNull();
        assertThat(AuditEventLogMapper.entityName(row("HOSPITAL", "hospitals/search?q=fleuve"))).isNull();
        assertThat(AuditEventLogMapper.entityName(row("HOSPITAL", "/hospitals/{id}"))).isNull();
        // A slash inside a real name is kept.
        assertThat(AuditEventLogMapper.entityName(row("HOSPITAL", "CMA / Clinique du Fleuve")))
            .isEqualTo("CMA / Clinique du Fleuve");
    }

    @Test
    void aHospitalOrAnOrganisationRowIsNamed() {
        assertThat(AuditEventLogMapper.entityName(row("HOSPITAL", "Clinique du Fleuve"))).isEqualTo("Clinique du Fleuve");
        assertThat(AuditEventLogMapper.entityName(row("hospital", " Clinique du Fleuve "))).isEqualTo("Clinique du Fleuve");
        assertThat(AuditEventLogMapper.entityName(row("ORGANIZATION", "Groupe Santé"))).isEqualTo("Groupe Santé");
        assertThat(AuditEventLogMapper.entityName(row("PLATFORM_RELEASE_WINDOW", "Nuit du 12"))).isEqualTo("Nuit du 12");
        assertThat(AuditEventLogMapper.entityName(row("PRO_INSTRUMENT", "PHQ-9"))).isEqualTo("PHQ-9");
    }

    @Test
    void aRowAboutAPersonIsNeverNamedHere() {
        assertThat(AuditEventLogMapper.entityName(row("PATIENT", "Awa Traoré"))).isNull();
        assertThat(AuditEventLogMapper.entityName(row("USER", "Awa Traoré"))).isNull();
        assertThat(AuditEventLogMapper.entityName(row("USER_ROLE_ASSIGNMENT", "Awa Traoré"))).isNull();
        assertThat(AuditEventLogMapper.entityName(row("HOSPITAL", "{user:" + ID + "}"))).isNull();
        assertThat(AuditEventLogMapper.entityName(row("HOSPITAL", "for {patient:" + ID + "}"))).isNull();
    }

    @Test
    void aRowThatKeepsNoNameShowsNone() {
        assertThat(AuditEventLogMapper.entityName(row("HOSPITAL", null))).isNull();
        assertThat(AuditEventLogMapper.entityName(row("HOSPITAL", " "))).isNull();
        assertThat(AuditEventLogMapper.entityName(row("HOSPITAL", "Unknown Resource"))).isNull();
        assertThat(AuditEventLogMapper.entityName(row("HOSPITAL", "HOSPITAL"))).isNull();
        assertThat(AuditEventLogMapper.entityName(row("HOSPITAL", ID))).isNull();
        assertThat(AuditEventLogMapper.entityName(row("HOSPITAL", "Hospital " + ID))).isNull();
        assertThat(AuditEventLogMapper.entityName(row(null, "Clinique du Fleuve"))).isNull();
        assertThat(AuditEventLogMapper.entityName(row("DEPARTMENT", "Cardiologie"))).isNull();
    }
}
