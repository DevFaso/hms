package com.example.hms.integration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The shared world of the cross-hospital guards, through the real filters: each side reads its own. */
class CrossHospitalWorldPostgresIT extends CrossHospitalPostgresSupport {

    @Test
    @DisplayName("A's doctor reads A's patient; B's doctor, before the patient is seen at B, gets no such patient")
    void eachHospitalSeesItsOwnPatient() throws Exception {
        mvc.perform(get("/patients/{id}", patient.getId()).with(as(atA.get(StaffRole.DOCTOR))))
            .andExpect(status().isOk());
        mvc.perform(get("/patients/{id}", patient.getId()).with(as(atB.get(StaffRole.DOCTOR))))
            .andExpect(status().isNotFound());
    }
}
