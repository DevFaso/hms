package com.example.hms.payload.dto;

import java.util.List;

/** Bounded reading, without a patient-wide count aggregation. */
public record FrontDeskVisitPageDTO(List<FrontDeskVisitDTO> items, boolean hasNext) { }
