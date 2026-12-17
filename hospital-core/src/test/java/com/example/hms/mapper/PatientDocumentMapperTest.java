package com.example.hms.mapper;

import com.example.hms.enums.PatientDocumentType;
import com.example.hms.model.Hospital;
import com.example.hms.model.PatientUploadedDocument;
import com.example.hms.payload.dto.portal.PatientDocumentResponseDTO;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA R107-04: the patient portal names, on every document row, the hospital that
 * issued it — the document's own issuing hospital, never the reader's — as it
 * already does for visits and invoices. The patient's own upload has none.
 */
class PatientDocumentMapperTest {

    private final PatientDocumentMapper mapper = new PatientDocumentMapper();

    @Test
    void issuedDocumentCarriesItsIssuingHospital() {
        Hospital issuing = new Hospital();
        issuing.setId(UUID.randomUUID());
        issuing.setName("Test Hospital B");
        PatientUploadedDocument doc = document(PatientDocumentType.MEDICAL_CERTIFICATE);
        doc.setIssuingHospital(issuing);

        PatientDocumentResponseDTO dto = mapper.toDto(doc);

        assertThat(dto.isIssuedByHospital()).isTrue();
        assertThat(dto.getHospitalId()).isEqualTo(issuing.getId());
        assertThat(dto.getHospitalName()).isEqualTo("Test Hospital B");
    }

    @Test
    void patientsOwnUploadNamesNoHospital() {
        PatientDocumentResponseDTO dto = mapper.toDto(document(PatientDocumentType.LAB_RESULT));

        assertThat(dto.isIssuedByHospital()).isFalse();
        assertThat(dto.getHospitalId()).isNull();
        assertThat(dto.getHospitalName()).isNull();
    }

    private static PatientUploadedDocument document(PatientDocumentType type) {
        PatientUploadedDocument doc = new PatientUploadedDocument();
        doc.setId(UUID.randomUUID());
        doc.setDocumentType(type);
        doc.setDisplayName("document.pdf");
        return doc;
    }
}
