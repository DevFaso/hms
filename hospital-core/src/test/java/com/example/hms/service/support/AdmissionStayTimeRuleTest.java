package com.example.hms.service.support;

import com.example.hms.enums.AdmissionStatus;
import com.example.hms.enums.DischargeDisposition;
import com.example.hms.exception.ConflictException;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.model.Admission;
import com.example.hms.payload.dto.AdmissionRequestDTO;
import com.example.hms.validation.NotInClinicalFutureValidator;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.LocalDateTime;
import java.util.TimeZone;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** QA R117 RT-F-02: a stay does not open in the future, and does not end before it began. */
class AdmissionStayTimeRuleTest {

    @Test
    @DisplayName("An admission time of tomorrow is refused on its field; now, the past and a clock a few minutes ahead are not")
    void aStayDoesNotOpenInTheFuture() {
        LocalDateTime now = LocalDateTime.now();
        assertThatThrownBy(() -> StayTimeRule.requireNotOpenedInFuture(now.plusDays(1)))
            .isInstanceOf(FieldBusinessException.class)
            .satisfies(e -> {
                assertThat(((FieldBusinessException) e).getField()).isEqualTo("admissionDateTime");
                assertThat(((FieldBusinessException) e).getMessageKey()).isEqualTo("clinical.timestamp.future");
            });
        assertThatThrownBy(() -> StayTimeRule.requireNotOpenedInFuture(
            now.plus(NotInClinicalFutureValidator.CLOCK_SKEW).plusMinutes(2)))
            .isInstanceOf(FieldBusinessException.class);
        assertThatCode(() -> StayTimeRule.requireNotOpenedInFuture(now)).doesNotThrowAnyException();
        assertThatCode(() -> StayTimeRule.requireNotOpenedInFuture(now.minusDays(3))).doesNotThrowAnyException();
        assertThatCode(() -> StayTimeRule.requireNotOpenedInFuture(now.plusMinutes(5))).doesNotThrowAnyException();
        // A missing time is the required-field rule's to refuse, not this one's.
        assertThat(StayTimeRule.opensInFuture(null)).isFalse();
    }

    @Test
    @DisplayName("The admission request says the same to the screen: a future admission time is a violation of that field")
    void theRequestRefusesAFutureAdmissionTime() {
        try (ValidatorFactory factory = Validation.buildDefaultValidatorFactory()) {
            Validator validator = factory.getValidator();
            AdmissionRequestDTO request = new AdmissionRequestDTO();
            request.setAdmissionDateTime(LocalDateTime.now().plusDays(1));
            assertThat(validator.validateProperty(request, "admissionDateTime")).hasSize(1);
            request.setAdmissionDateTime(LocalDateTime.now().minusHours(1));
            assertThat(validator.validateProperty(request, "admissionDateTime")).isEmpty();
        }
    }

    @Test
    @DisplayName("A stay dated in the future is not discharged before its admission time, and the refusal changes nothing")
    void aStayIsNotDischargedBeforeItBegan() {
        Admission stay = new Admission();
        stay.setStatus(AdmissionStatus.ACTIVE);
        stay.setAdmissionDateTime(LocalDateTime.now().plusDays(1));

        assertThatThrownBy(() -> stay.discharge(DischargeDisposition.HOME, "summary", "rest", null))
            .isInstanceOf(ConflictException.class)
            .hasMessage("admission.discharge.beforeAdmission");
        assertThat(stay.getStatus()).isEqualTo(AdmissionStatus.ACTIVE);
        assertThat(stay.getActualDischargeDateTime()).isNull();
        assertThat(stay.getDischargeSummary()).isNull();
    }

    @Test
    @DisplayName("A stay admitted from a clock a few minutes ahead and ended at once ends at its admission time, never before")
    void aStayWithinTheClockLeadEndsAtItsAdmissionTime() {
        Admission stay = new Admission();
        stay.setStatus(AdmissionStatus.ACTIVE);
        LocalDateTime admittedAt = LocalDateTime.now().plusMinutes(5);
        stay.setAdmissionDateTime(admittedAt);

        stay.discharge(DischargeDisposition.HOME, "summary", "rest", null);

        assertThat(stay.getStatus()).isEqualTo(AdmissionStatus.DISCHARGED);
        assertThat(stay.getActualDischargeDateTime()).isEqualTo(admittedAt);
    }

    @Test
    @DisplayName("An ordinary discharge ends the stay now")
    void anOrdinaryDischargeEndsNow() {
        Admission stay = new Admission();
        stay.setStatus(AdmissionStatus.ACTIVE);
        stay.setAdmissionDateTime(LocalDateTime.now().minusDays(2));
        LocalDateTime before = LocalDateTime.now();

        stay.discharge(DischargeDisposition.HOME, "summary", "rest", null);

        assertThat(stay.getActualDischargeDateTime()).isAfterOrEqualTo(before);
        // The end rule itself: a time after the admission is kept, one long before it has no answer.
        LocalDateTime admittedAt = stay.getAdmissionDateTime();
        assertThat(stay.endNotBeforeAdmission(admittedAt.plusHours(1))).contains(admittedAt.plusHours(1));
        assertThat(stay.endNotBeforeAdmission(admittedAt)).contains(admittedAt);
        assertThat(stay.endNotBeforeAdmission(admittedAt.minusHours(1))).isEmpty();
    }

    @Test
    @DisplayName("QA R117 RT-K: a typed end before the start is refused on its field; the same day, a later one and a missing value are not")
    void aTypedEndIsNeverBeforeTheStart() {
        LocalDateTime admittedAt = LocalDateTime.of(2026, 12, 20, 14, 30);
        assertThatThrownBy(() -> StayTimeRule.requireEndNotBeforeStart("dischargeDate",
                admittedAt.toLocalDate().minusDays(1), admittedAt))
            .isInstanceOf(FieldBusinessException.class)
            .satisfies(e -> assertThat(((FieldBusinessException) e).getField()).isEqualTo("dischargeDate"));
        assertThatThrownBy(() -> StayTimeRule.requireEndNotBeforeStart("dischargeTime",
                admittedAt.minusMinutes(1), admittedAt))
            .isInstanceOf(FieldBusinessException.class);
        assertThatCode(() -> StayTimeRule.requireEndNotBeforeStart("dischargeDate",
            admittedAt.toLocalDate(), admittedAt)).doesNotThrowAnyException();
        assertThatCode(() -> StayTimeRule.requireEndNotBeforeStart("dischargeDate",
            admittedAt.toLocalDate().plusDays(4), admittedAt)).doesNotThrowAnyException();
        assertThatCode(() -> StayTimeRule.requireEndNotBeforeStart("dischargeTime", admittedAt, admittedAt))
            .doesNotThrowAnyException();
        assertThatCode(() -> StayTimeRule.requireEndNotBeforeStart("dischargeDate", (java.time.LocalDate) null, admittedAt))
            .doesNotThrowAnyException();
        assertThatCode(() -> StayTimeRule.requireEndNotBeforeStart("dischargeTime", admittedAt, (LocalDateTime) null))
            .doesNotThrowAnyException();
    }

    /**
     * Review of #1802. A zone-less time is read everywhere against the server's own clock and zone: the
     * shared {@code @NotInClinicalFuture} validator, {@code LocalDateTime.now()} for every time the server
     * writes, the shared {@code Clock} bean. The stay rules keep to that one source, so whatever zone the
     * server runs in, the time the server stamps on a stay is never refused as future by the rule that
     * judges it, and a stay the server opens now can be closed now. Reading the admission time alone in
     * another zone (UTC, say) would break exactly this on a server that is not in UTC: these run west and
     * east of it.
     */
    @ParameterizedTest(name = "server zone {0}")
    @ValueSource(strings = {"America/Los_Angeles", "Asia/Kolkata", "Pacific/Auckland"})
    @DisplayName("In a server zone west or east of UTC, the stay rules and the times the server writes agree")
    void theStayRulesAndTheServersOwnTimesAgreeInAnyServerZone(String zone) {
        TimeZone original = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone(zone));
        try (ValidatorFactory factory = Validation.buildDefaultValidatorFactory()) {
            Validator validator = factory.getValidator();
            LocalDateTime now = LocalDateTime.now();
            LocalDateTime withinLead = now.plus(NotInClinicalFutureValidator.CLOCK_SKEW).minusMinutes(2);
            LocalDateTime beyondLead = now.plus(NotInClinicalFutureValidator.CLOCK_SKEW).plusMinutes(2);

            // The time the server would write is accepted; the tolerance is ten minutes, not the zone's offset.
            assertThat(StayTimeRule.opensInFuture(now)).isFalse();
            assertThat(StayTimeRule.opensInFuture(withinLead)).isFalse();
            assertThat(StayTimeRule.opensInFuture(beyondLead)).isTrue();
            assertThat(StayTimeRule.opensInFuture(now.minusHours(1))).isFalse();

            // The request's own check says the same of the same value.
            AdmissionRequestDTO request = new AdmissionRequestDTO();
            for (LocalDateTime value : new LocalDateTime[] {now, withinLead, beyondLead, now.minusHours(1)}) {
                request.setAdmissionDateTime(value);
                assertThat(validator.validateProperty(request, "admissionDateTime").isEmpty())
                    .as("the request and the rule on %s", value)
                    .isEqualTo(!StayTimeRule.opensInFuture(value));
            }

            // A stay the server opened now is closed now, at a time not before its admission.
            Admission stay = new Admission();
            stay.setStatus(AdmissionStatus.ACTIVE);
            stay.setAdmissionDateTime(now);
            stay.discharge(DischargeDisposition.HOME, "summary", "rest", null);
            assertThat(stay.getStatus()).isEqualTo(AdmissionStatus.DISCHARGED);
            assertThat(stay.getActualDischargeDateTime()).isAfterOrEqualTo(now);
            assertThat(stay.getActualDischargeDateTime()).isBefore(now.plusMinutes(5));
        } finally {
            TimeZone.setDefault(original);
        }
    }
}
