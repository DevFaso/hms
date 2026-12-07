package com.example.hms.controller;

import com.example.hms.payload.dto.FrontDeskVisitPageDTO;
import com.example.hms.security.chart.RestrictedChartPolicy;
import com.example.hms.service.FrontDeskVisitHistoryService;
import jakarta.validation.constraints.Min;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Validated
@RequiredArgsConstructor
public class FrontDeskVisitHistoryController {
    private final FrontDeskVisitHistoryService history;

    @GetMapping("/reception/patients/{patientId}/visit-history")
    @PreAuthorize("hasAnyAuthority('ROLE_SUPER_ADMIN','ROLE_HOSPITAL_ADMIN','ROLE_RECEPTIONIST')")
    @RestrictedChartPolicy(value = RestrictedChartPolicy.Mode.MASK,
        reason = "D6219: administrative visit dates, types, services and statuses; no clinical content. "
            + "The rows carry no patient id, so the service neutralises restricted charts and sensitive visits")
    public FrontDeskVisitPageDTO read(@PathVariable UUID patientId,
                                     @RequestParam(defaultValue = "0") @Min(0) int page) {
        return history.read(patientId, page);
    }
}
