package com.example.hms.mapper;

import com.example.hms.payload.dto.LabTestDefinitionRequestDTO;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class LabQualitativeChoicesMappingTest {
    private final LabTestDefinitionMapper mapper = new LabTestDefinitionMapper();

    @Test
    void choicesRoundTripAndOlderClientsCannotClearThem() {
        var definition = mapper.toEntity(LabTestDefinitionRequestDTO.builder()
            .qualitativeChoices("Positive\nNegative").build(), null);
        assertThat(mapper.toDto(definition).getQualitativeChoices()).isEqualTo("Positive\nNegative");
        mapper.updateEntityFromDto(LabTestDefinitionRequestDTO.builder().build(), definition);
        assertThat(definition.getQualitativeChoices()).isEqualTo("Positive\nNegative");
        mapper.updateEntityFromDto(LabTestDefinitionRequestDTO.builder().qualitativeChoices("").build(), definition);
        assertThat(definition.getQualitativeChoices()).isEmpty();
    }
}
