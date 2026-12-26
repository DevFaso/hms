package com.example.hms.payload.dto.notification;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.List;

/** The hospital's undelivered patient activation messages, newest first, with how many there are in all. */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PatientActivationProblemPageDTO {
    private List<PatientActivationProblemDTO> content;
    private long totalElements;
}
