package com.example.hms.mapper;

import com.example.hms.exception.FieldBusinessException;
import com.example.hms.i18n.TestMessageSources;
import com.example.hms.model.LabInstrument;
import com.example.hms.payload.dto.LabInstrumentRequestDTO;
import org.junit.jupiter.api.Test;

import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LabInstrumentMapperStatusTest {
    @Test
    void invalidStatusIsNamedAndLocalizedOnCreateAndUpdate() {
        var mapper = new LabInstrumentMapper();
        var request = LabInstrumentRequestDTO.builder().status("BROKEN").build();
        assertThatThrownBy(() -> mapper.toEntity(request, null, null))
            .isInstanceOfSatisfying(FieldBusinessException.class, e -> {
                assertThat(e.getField()).isEqualTo("status");
                assertThat(e.getMessageKey()).isEqualTo("lab.instrument.invalidStatus");
            });
        assertThatThrownBy(() -> mapper.updateEntity(new LabInstrument(), request, null))
            .isInstanceOfSatisfying(FieldBusinessException.class, e -> assertThat(e.getMessageKey()).isEqualTo("lab.instrument.invalidStatus"));
        var messages = TestMessageSources.bundles();
        assertThat(messages.getMessage("lab.instrument.invalidStatus", null, Locale.FRENCH)).contains("statut");
        assertThat(messages.getMessage("lab.instrument.invalidStatus", null, Locale.ENGLISH)).contains("status");
    }

    /** The overdue flags are computed from the next dates, whatever the status says: an ACTIVE instrument too. */
    @Test
    void calibrationOverdueIsComputedFromTheNextCalibrationDate() {
        var mapper = new LabInstrumentMapper();
        var today = java.time.LocalDate.now();
        var instrument = new LabInstrument();
        instrument.setStatus(com.example.hms.enums.InstrumentStatus.ACTIVE);

        instrument.setNextCalibrationDate(today.minusDays(1));
        assertThat(mapper.toDto(instrument).isCalibrationOverdue()).isTrue();
        assertThat(mapper.toDto(instrument).getStatus()).isEqualTo("ACTIVE");
        // Due today: the calibration is owed today, the flag is already up.
        instrument.setNextCalibrationDate(today);
        assertThat(mapper.toDto(instrument).isCalibrationOverdue()).isTrue();
        instrument.setNextCalibrationDate(today.plusDays(1));
        assertThat(mapper.toDto(instrument).isCalibrationOverdue()).isFalse();
        // No date planned: nothing is known to be overdue.
        instrument.setNextCalibrationDate(null);
        assertThat(mapper.toDto(instrument).isCalibrationOverdue()).isFalse();
    }
}
