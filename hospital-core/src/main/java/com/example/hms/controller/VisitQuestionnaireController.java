package com.example.hms.controller;

import com.example.hms.service.VisitQuestionnaires;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/hospitals/{hospitalId}/visit-questionnaires")
@RequiredArgsConstructor
@PreAuthorize("T(com.example.hms.security.ClinicalActor).actsWithOwnRole(authentication, 'HOSPITAL_ADMIN')")
public class VisitQuestionnaireController {
    private final VisitQuestionnaires questionnaireService;

    public record Form(@NotBlank @Size(max = 255) String title,
                       @Size(min = 1, max = 30) @jakarta.validation.constraints.NotNull
                       List<@NotBlank @Size(max = 500) String> questions) {}

    @PostMapping
    public VisitQuestionnaires.Summary publish(@PathVariable UUID hospitalId, @Valid @RequestBody Form form) {
        return questionnaireService.publish(hospitalId, form.title(), form.questions());
    }

    @GetMapping
    public List<VisitQuestionnaires.Summary> list(@PathVariable UUID hospitalId) {
        return questionnaireService.list(hospitalId);
    }

    @PatchMapping("/{id}/retire")
    public void retire(@PathVariable UUID hospitalId, @PathVariable UUID id) {
        questionnaireService.retire(hospitalId, id);
    }
}
