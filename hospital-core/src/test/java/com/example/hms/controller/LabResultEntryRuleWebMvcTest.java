package com.example.hms.controller;

import com.example.hms.exception.UnauthorizedAccessException;
import com.example.hms.service.CriticalValueNotificationService;
import com.example.hms.service.LabResultService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * QA D6501: when the entry rule refuses a result (a nurse on a CRP, a doctor on a blood grouping),
 * POST and PUT /lab-results answer 403, not 201. The rule itself is {@code LabResultEntryGuardTest};
 * that every write path reaches it is {@code LabResultValueWritePathsGuardTest}.
 */
@AutoConfigureMockMvc(addFilters = false)
@WebMvcTest(
    controllers = LabResultController.class,
    excludeFilters = @ComponentScan.Filter(
        type = FilterType.REGEX,
        pattern = "com\\.example\\.hms\\.security\\..*"
    )
)
@DisplayName("POST/PUT /lab-results: a refused entry is a 403")
class LabResultEntryRuleWebMvcTest {

    @Autowired private MockMvc mockMvc;
    @MockitoBean private LabResultService labResultService;
    @MockitoBean private CriticalValueNotificationService criticalValueNotificationService;

    private static final String BODY = """
        {"labOrderId":"%s","assignmentId":"%s","patientId":"%s",
         "resultValue":"12","resultDate":"2026-12-06T08:00:00"}
        """.formatted(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());

    @Test
    @DisplayName("POST refused by the entry rule → 403")
    void createRefused() throws Exception {
        when(labResultService.createLabResult(any(), any()))
            .thenThrow(new UnauthorizedAccessException("lab.result.entryLabStaffOnly", "CRP"));

        mockMvc.perform(post("/lab-results").contentType(MediaType.APPLICATION_JSON).content(BODY))
            .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("PUT refused by the entry rule → 403")
    void updateRefused() throws Exception {
        UUID id = UUID.randomUUID();
        when(labResultService.updateLabResult(eq(id), any(), any()))
            .thenThrow(new UnauthorizedAccessException("lab.result.entryLabStaffOnly", "Groupe sanguin"));

        mockMvc.perform(put("/lab-results/" + id).contentType(MediaType.APPLICATION_JSON).content(BODY))
            .andExpect(status().isForbidden());
    }
}
