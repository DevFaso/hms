package com.example.hms.payload.dto;

import java.util.UUID;

/**
 * Test only: a query filter object of a payload type, as a handler binds one
 * from the query string. {@code PatientAccessByParameterAndAnswerDispatchTest}
 * drives a handler that takes it.
 */
public class AuditDispatchPatientFilter {

    private UUID patientId;
    private String status;

    public UUID getPatientId() {
        return patientId;
    }

    public void setPatientId(UUID patientId) {
        this.patientId = patientId;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }
}
