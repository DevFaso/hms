package com.example.hms.service;

import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.Questionnaire;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.QuestionnaireRepository;
import com.example.hms.security.tenant.TenantOwnership;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

@Service
@RequiredArgsConstructor
public class VisitQuestionnaires {
    private final HospitalRepository hospitals;
    private final QuestionnaireRepository forms;
    private final ObjectMapper json;

    public record Summary(UUID id, String title) {}
    private record Question(String id, String text, String type) {}

    private static void check(UUID hospitalId) {
        if (!hospitalId.equals(TenantOwnership.actingHospitalIdOrNullForGlobal())) {
            throw new ResourceNotFoundException("error.hospital.notFound", hospitalId);
        }
    }

    @Transactional(readOnly = true)
    public List<Summary> list(UUID hospitalId) {
        check(hospitalId);
        return forms.findByHospital_IdAndActiveTrue(hospitalId).stream()
            .filter(form -> form.getDepartment() == null)
            .map(form -> new Summary(form.getId(), form.getTitle())).toList();
    }

    @Transactional
    public Summary publish(UUID hospitalId, String title, List<String> questions) {
        check(hospitalId);
        var hospital = hospitals.findClinicalById(hospitalId)
            .orElseThrow(() -> new ResourceNotFoundException("error.hospital.notFound", hospitalId));
        var items = IntStream.range(0, questions.size())
            .mapToObj(i -> new Question("q" + (i + 1), questions.get(i).strip(), "TEXT")).toList();
        var form = forms.save(Questionnaire.builder().hospital(hospital).title(title.strip())
            .questions(json.writeValueAsString(items)).build());
        return new Summary(form.getId(), form.getTitle());
    }

    @Transactional
    public void retire(UUID hospitalId, UUID id) {
        check(hospitalId);
        var form = forms.findByIdAndHospital_IdAndDepartmentIsNull(id, hospitalId)
            .filter(q -> Boolean.TRUE.equals(q.getActive()))
            .orElseThrow(() -> new ResourceNotFoundException("questionnaire.notfound", id));
        form.setActive(false);
    }
}
