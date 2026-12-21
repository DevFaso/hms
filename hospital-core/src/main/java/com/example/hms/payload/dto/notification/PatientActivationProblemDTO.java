package com.example.hms.payload.dto.notification;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * One patient's activation message that did not reach them, as the hospital's administrators see it on the patient
 * notifications page (QA R115-P3-02). Who, which channel, how it went and when: never the activation code, the
 * number, the address or their masked form. The record's own card shows and re-sends the code.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PatientActivationProblemDTO {

    private UUID id;

    private UUID patientId;

    private String patientName;

    /** SMS or EMAIL. */
    private String channel;

    /** FAILED, SKIPPED or UNKNOWN. */
    private String outcome;

    /** A fixed code such as RECIPIENT_NOT_ALLOWED or PROVIDER_UNREACHABLE; may be null. */
    private String reasonCode;

    private LocalDateTime attemptedAt;

    private int attemptCount;
}
