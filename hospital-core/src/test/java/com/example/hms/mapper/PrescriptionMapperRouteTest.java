package com.example.hms.mapper;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.hms.model.Prescription;
import com.example.hms.payload.dto.PrescriptionRequestDTO;
import org.junit.jupiter.api.Test;

/** D109: the prescriber's route reaches the order, so the MAR route check has something to compare. */
class PrescriptionMapperRouteTest {

    private final PrescriptionMapper mapper = new PrescriptionMapper();

    private static PrescriptionRequestDTO request(String route) {
        PrescriptionRequestDTO dto = new PrescriptionRequestDTO();
        dto.setMedicationName("Ceftriaxone");
        dto.setRoute(route);
        return dto;
    }

    @Test
    void createKeepsTheRouteNormalised() {
        Prescription rx = mapper.toEntity(request(" iv "), null, null, null);
        assertThat(rx.getRoute()).isEqualTo("IV");
        assertThat(mapper.toResponseDTO(rx).getRoute()).isEqualTo("IV");
    }

    @Test
    void anEditThatOmitsTheRouteKeepsTheRecordedOne() {
        Prescription rx = mapper.toEntity(request("IM"), null, null, null);
        mapper.updateEntity(rx, request(null), null, null, null);
        assertThat(rx.getRoute()).isEqualTo("IM");
        mapper.updateEntity(rx, request("PO"), null, null, null);
        assertThat(rx.getRoute()).isEqualTo("PO");
    }

    /** Review of #1788: by account, so a record of a hospital the session no longer reaches still counts. */
    @Test
    void saysWhetherTheCallerPrescribedOrSignedIt() {
        com.example.hms.model.User caller = new com.example.hms.model.User();
        caller.setId(java.util.UUID.randomUUID());
        com.example.hms.model.Staff own = new com.example.hms.model.Staff();
        own.setId(java.util.UUID.randomUUID());
        own.setUser(caller);
        com.example.hms.model.User colleague = new com.example.hms.model.User();
        colleague.setId(java.util.UUID.randomUUID());
        com.example.hms.model.Staff theirs = new com.example.hms.model.Staff();
        theirs.setId(java.util.UUID.randomUUID());
        theirs.setUser(colleague);
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
            new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(caller, null, java.util.List.of()));
        try {
            Prescription rx = mapper.toEntity(request("PO"), null, own, null);
            rx.setSignedBy(theirs);
            assertThat(mapper.toResponseDTO(rx).getWrittenByCaller()).isTrue();
            assertThat(mapper.toResponseDTO(rx).getSignedByCaller()).isFalse();
            rx.setStaff(theirs);
            rx.setSignedBy(own);
            assertThat(mapper.toResponseDTO(rx).getWrittenByCaller()).isFalse();
            assertThat(mapper.toResponseDTO(rx).getSignedByCaller()).isTrue();
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
    }
}
