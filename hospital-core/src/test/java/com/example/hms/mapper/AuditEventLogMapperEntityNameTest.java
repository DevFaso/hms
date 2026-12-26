package com.example.hms.mapper;

import com.example.hms.model.AuditEventLog;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** The audit log names the record a row is about, from the row's own column, and never a person. */
class AuditEventLogMapperEntityNameTest {

    private static final String ID = "7f1c0d5e-0000-4000-8000-000000000001";

    private static AuditEventLog row(String entityType, String resourceName) {
        return AuditEventLog.builder().entityType(entityType).resourceId(ID).resourceName(resourceName).build();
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
