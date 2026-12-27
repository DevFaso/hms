package com.example.hms.service;

import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.Hospital;
import com.example.hms.model.Questionnaire;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.QuestionnaireRepository;
import com.example.hms.security.tenant.TenantOwnership;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class VisitQuestionnairesTest {
    @Test
    void publishesTextQuestionsAtTheSelectedHospitalOnly() {
        var hospitals = mock(HospitalRepository.class);
        var forms = mock(QuestionnaireRepository.class);
        var json = new ObjectMapper();
        var service = new VisitQuestionnaires(hospitals, forms, json);
        var id = UUID.randomUUID();
        var hospital = new Hospital();
        hospital.setId(id);
        when(hospitals.findById(id)).thenReturn(Optional.of(hospital));
        when(forms.save(any(Questionnaire.class))).thenAnswer(call -> call.getArgument(0));
        try (var scope = mockStatic(TenantOwnership.class)) {
            scope.when(TenantOwnership::actingHospitalIdOrNullForGlobal).thenReturn(id);
            assertThatThrownBy(() -> service.publish(UUID.randomUUID(), "Title", List.of("Example")))
                .isInstanceOf(ResourceNotFoundException.class);
            service.publish(id, "Title", List.of("Example", "Second"));
            var saved = org.mockito.ArgumentCaptor.forClass(Questionnaire.class);
            verify(forms).save(saved.capture());
            assertThat(saved.getValue().getHospital()).isSameAs(hospital);
            var formId = UUID.randomUUID();
            when(forms.findByIdAndHospital_IdAndDepartmentIsNull(formId, id))
                .thenReturn(Optional.of(saved.getValue()));
            service.retire(id, formId);
            assertThat(saved.getValue().getActive()).isFalse();
            assertThatThrownBy(() -> service.retire(id, formId)).isInstanceOf(ResourceNotFoundException.class);
            var questions = json.readTree(saved.getValue().getQuestions());
            assertThat(questions.get(1).get("id").asString()).isEqualTo("q2");
            assertThat(questions.get(0).get("type").asString()).isEqualTo("TEXT");
        }
    }
}
