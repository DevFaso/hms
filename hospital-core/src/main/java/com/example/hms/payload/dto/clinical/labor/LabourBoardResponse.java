package com.example.hms.payload.dto.clinical.labor;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.List;

/** The labour board of one hospital: every woman in labour there, most urgent first, and when it was read. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class LabourBoardResponse {

    /** When the server read the board (server time, like every time on it). */
    private LocalDateTime generatedAt;
    private List<LabourBoardRowResponse> rows;
}
