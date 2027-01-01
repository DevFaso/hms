package com.example.hms.service.pharmacy;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.exception.MfaStepUpRefusedException;
import com.example.hms.model.User;
import com.example.hms.model.pharmacy.StockWitnessConfirmation;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.repository.pharmacy.StockWitnessConfirmationRepository;
import com.example.hms.security.LoginAttemptService;
import com.example.hms.service.AuditEventLogService;
import com.example.hms.service.MfaService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * QA D2679: the witness of a controlled-drug movement confirms with their OWN factor. A name picked in a list
 * confirmed nothing; these pin that a confirmation exists only after the witness's password or authenticator
 * code was verified, and that every outcome is audited against the witness.
 */
@DisplayName("QA D2679: the witness's own confirmation")
class ControlledWitnessConfirmationTest {

    private final StockWitnessConfirmationRepository confirmations = mock(StockWitnessConfirmationRepository.class);
    private final MfaService mfaService = mock(MfaService.class);
    private final PasswordEncoder passwordEncoder = mock(PasswordEncoder.class);
    private final LoginAttemptService loginAttempts = mock(LoginAttemptService.class);
    private final AuditEventLogService audit = mock(AuditEventLogService.class);

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-16T08:00:00Z"), ZoneOffset.ofHours(2));

    private final ControlledWitnessConfirmation confirmation =
        new ControlledWitnessConfirmation(confirmations, mfaService, passwordEncoder, loginAttempts, audit, CLOCK);

    private final UUID hospitalId = UUID.randomUUID();
    private User witness;
    private User performer;

    @BeforeEach
    void people() {
        witness = new User();
        witness.setId(UUID.randomUUID());
        witness.setPasswordHash("{bcrypt}witness-hash");
        performer = new User();
        performer.setId(UUID.randomUUID());
        when(confirmations.save(any(StockWitnessConfirmation.class))).thenAnswer(call -> call.getArgument(0));
        // The bucket runs the comparison it is handed, as the real one does.
        when(loginAttempts.checkColleaguePassword(eq(witness.getId()), any(BooleanSupplier.class))).thenAnswer(call ->
            ((BooleanSupplier) call.getArgument(1)).getAsBoolean()
                ? LoginAttemptService.PasswordCheck.ACCEPTED : LoginAttemptService.PasswordCheck.REJECTED);
    }

    private AuditEventRequestDTO audited() {
        ArgumentCaptor<AuditEventRequestDTO> event = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(audit).logEvent(event.capture());
        return event.getValue();
    }

    @Test
    @DisplayName("QA R117-D-13: the second person of an adjustment confirms for that purpose only, and the audit row says which")
    void theSecondPersonOfAnAdjustmentHasItsOwnPurpose() {
        when(passwordEncoder.matches("s3cret", "{bcrypt}witness-hash")).thenReturn(true);

        StockWitnessConfirmation saved = confirmation.confirmForAdjustment(witness, performer, hospitalId, "s3cret");

        assertThat(saved.getPurpose()).isEqualTo(com.example.hms.enums.WitnessConfirmationPurpose.STOCK_ADJUSTMENT);
        var adjustmentEvent = audited();
        assertThat(adjustmentEvent.getEntityType()).isEqualTo("StockAdjustmentConfirmation");
        assertThat(adjustmentEvent.getEventDescription()).isEqualTo("Stock adjustment second person confirmed by PASSWORD");
        // It stands for an adjustment, never for a controlled drug's movement or a bedside dose.
        when(confirmations.consumeStockAdjustment(eq(witness.getId()), eq(performer.getId()), eq(hospitalId),
            any(LocalDateTime.class))).thenReturn(1, 0);
        // One confirmation, one adjustment: spent by the first, absent for the second.
        assertThat(confirmation.consumeAdjustment(witness.getId(), performer.getId(), hospitalId)).isTrue();
        assertThat(confirmation.consumeAdjustment(witness.getId(), performer.getId(), hospitalId)).isFalse();
        assertThat(confirmation.consumeAdjustment(witness.getId(), null, hospitalId)).isFalse();
        assertThat(confirmation.isConfirmed(witness.getId(), performer.getId(), hospitalId)).isFalse();
        assertThat(confirmation.isConfirmedForAdministration(witness.getId(), performer.getId(), hospitalId)).isFalse();
    }

    @Test
    @DisplayName("QA R117-D-13: a second person's wrong password confirms nothing and is audited as theirs")
    void theSecondPersonsWrongPasswordIsRefused() {
        when(passwordEncoder.matches("wrong", "{bcrypt}witness-hash")).thenReturn(false);

        assertThatThrownBy(() -> confirmation.confirmForAdjustment(witness, performer, hospitalId, "wrong"))
            .isInstanceOf(FieldBusinessException.class);

        verify(confirmations, never()).save(any());
        assertThat(audited().getEventDescription())
            .isEqualTo("Stock adjustment second person confirmation refused (PASSWORD_INVALID)");
    }

    @Test
    @DisplayName("the witness's right password writes a confirmation for this performer at this hospital")
    void rightPasswordConfirms() {
        when(passwordEncoder.matches("s3cret", "{bcrypt}witness-hash")).thenReturn(true);

        StockWitnessConfirmation saved = confirmation.confirm(witness, performer, hospitalId, "s3cret");

        assertThat(saved.getWitnessUserId()).isEqualTo(witness.getId());
        assertThat(saved.getPerformedByUserId()).isEqualTo(performer.getId());
        assertThat(saved.getHospitalId()).isEqualTo(hospitalId);
        assertThat(saved.getMethod()).isEqualTo(ControlledWitnessConfirmation.METHOD_PASSWORD);
        assertThat(saved.getConfirmedAt()).isEqualTo(LocalDateTime.now(CLOCK));
        assertThat(saved.getExpiresAt()).isEqualTo(saved.getConfirmedAt().plus(ControlledWitnessConfirmation.VALIDITY));
        AuditEventRequestDTO event = audited();
        assertThat(event.getStatus()).isEqualTo(AuditStatus.SUCCESS);
        assertThat(event.getUserId()).isEqualTo(witness.getId());
        assertThat(event.getHospitalId()).isEqualTo(hospitalId);
        assertThat(event.getEntityType()).isEqualTo(ControlledWitnessConfirmation.AUDIT_ENTITY);
        // Never the secret, in any field of the row.
        assertThat(event.toString()).doesNotContain("s3cret");
    }

    @Test
    @DisplayName("a wrong password confirms nothing, is counted in the witness's bucket and is audited")
    void wrongPasswordRefused() {
        when(passwordEncoder.matches(anyString(), anyString())).thenReturn(false);

        assertThatThrownBy(() -> confirmation.confirm(witness, performer, hospitalId, "guess"))
            .isInstanceOf(FieldBusinessException.class)
            .satisfies(ex -> assertThat(((FieldBusinessException) ex).getField())
                .isEqualTo(ControlledWitnessConfirmation.FIELD_SECRET));

        verify(loginAttempts).checkColleaguePassword(eq(witness.getId()), any(BooleanSupplier.class));
        verify(confirmations, never()).save(any());
        AuditEventRequestDTO event = audited();
        assertThat(event.getStatus()).isEqualTo(AuditStatus.FAILURE);
        assertThat(event.getEventType()).isEqualTo(AuditEventType.MFA_FAILURE);
        assertThat(event.getEventDescription()).contains("PASSWORD_INVALID");
    }

    @Test
    @DisplayName("a locked witness account confirms nothing")
    void lockedRefused() {
        when(loginAttempts.checkColleaguePassword(eq(witness.getId()), any(BooleanSupplier.class)))
            .thenReturn(LoginAttemptService.PasswordCheck.LOCKED);

        assertThatThrownBy(() -> confirmation.confirm(witness, performer, hospitalId, "s3cret"))
            .isInstanceOf(FieldBusinessException.class);
        verify(confirmations, never()).save(any());
    }

    @Test
    @DisplayName("review of #1926: the authenticator step-up is named for what is confirmed, one name per purpose")
    void theStepUpIsNamedForItsPurpose() {
        when(mfaService.isMfaEnabled(witness.getId())).thenReturn(true);

        confirmation.confirm(witness, performer, hospitalId, "123456");
        confirmation.confirmForAdministration(witness, performer, hospitalId, "123456");
        confirmation.confirmForAdjustment(witness, performer, hospitalId, "123456");

        verify(mfaService).requireWitnessStepUp(witness.getId(), "123456", ControlledWitnessConfirmation.ACTION);
        verify(mfaService).requireWitnessStepUp(witness.getId(), "123456",
            ControlledWitnessConfirmation.ADMINISTRATION_ACTION);
        verify(mfaService).requireWitnessStepUp(witness.getId(), "123456",
            ControlledWitnessConfirmation.ADJUSTMENT_ACTION);
        assertThat(java.util.Set.of(ControlledWitnessConfirmation.ACTION,
            ControlledWitnessConfirmation.ADMINISTRATION_ACTION, ControlledWitnessConfirmation.ADJUSTMENT_ACTION))
            .hasSize(3);
        assertThat(ControlledWitnessConfirmation.ADJUSTMENT_ACTION).doesNotContain("controlled");
    }

    @Test
    @DisplayName("a witness with an authenticator confirms with its code, never with a password")
    void authenticatorCodeConfirms() {
        when(mfaService.isMfaEnabled(witness.getId())).thenReturn(true);
        when(mfaService.requireWitnessStepUp(witness.getId(), "123456", ControlledWitnessConfirmation.ACTION))
            .thenReturn(true);

        StockWitnessConfirmation saved = confirmation.confirm(witness, performer, hospitalId, " 123456 ");

        assertThat(saved.getMethod()).isEqualTo(ControlledWitnessConfirmation.METHOD_TOTP);
        verify(loginAttempts, never()).checkColleaguePassword(any(), any());
        verify(passwordEncoder, never()).matches(anyString(), anyString());
    }

    @Test
    @DisplayName("a refused authenticator code confirms nothing and is audited")
    void authenticatorCodeRefused() {
        when(mfaService.isMfaEnabled(witness.getId())).thenReturn(true);
        doThrow(new MfaStepUpRefusedException(MfaStepUpRefusedException.Reason.INVALID))
            .when(mfaService).requireWitnessStepUp(any(), anyString(), anyString());

        assertThatThrownBy(() -> confirmation.confirm(witness, performer, hospitalId, "000000"))
            .isInstanceOf(FieldBusinessException.class);
        verify(confirmations, never()).save(any());
        assertThat(audited().getStatus()).isEqualTo(AuditStatus.FAILURE);
    }

    @Test
    @DisplayName("a blank secret is refused before any factor is asked")
    void blankRefused() {
        assertThatThrownBy(() -> confirmation.confirm(witness, performer, hospitalId, "  "))
            .isInstanceOf(FieldBusinessException.class);
        verify(loginAttempts, never()).checkColleaguePassword(any(), any());
        verify(confirmations, never()).save(any());
    }

    @Test
    @DisplayName("an account with neither a local password nor an authenticator cannot witness")
    void neitherFactorUnavailable() {
        witness.setPasswordHash(null);
        assertThat(confirmation.methodFor(witness)).isEqualTo(ControlledWitnessConfirmation.METHOD_UNAVAILABLE);
        witness.setPasswordHash("{bcrypt}witness-hash");
        witness.setAuthSource("keycloak");
        assertThat(confirmation.methodFor(witness)).isEqualTo(ControlledWitnessConfirmation.METHOD_UNAVAILABLE);

        assertThatThrownBy(() -> confirmation.confirm(witness, performer, hospitalId, "anything"))
            .isInstanceOf(FieldBusinessException.class);
        verify(confirmations, never()).save(any());
    }

    @Test
    @DisplayName("confirmed means: this witness, this performer, this hospital, not yet expired")
    void isConfirmedAsksForAllThree() {
        when(confirmations.existsByWitnessUserIdAndPerformedByUserIdAndHospitalIdAndPurposeAndExpiresAtAfter(
            eq(witness.getId()), eq(performer.getId()), eq(hospitalId),
            eq(com.example.hms.enums.WitnessConfirmationPurpose.STOCK_MOVEMENT), any(LocalDateTime.class)))
            .thenReturn(true);

        assertThat(confirmation.isConfirmed(witness.getId(), performer.getId(), hospitalId)).isTrue();
        assertThat(confirmation.isConfirmed(witness.getId(), UUID.randomUUID(), hospitalId)).isFalse();
        assertThat(confirmation.isConfirmed(witness.getId(), performer.getId(), UUID.randomUUID())).isFalse();
        assertThat(confirmation.isConfirmed(witness.getId(), null, hospitalId)).isFalse();
    }

    @Test
    @DisplayName("V676: a confirmation given for a stock movement never stands for a dose, nor the reverse")
    void aConfirmationAnswersOnlyItsOwnPurpose() {
        when(confirmations.existsByWitnessUserIdAndPerformedByUserIdAndHospitalIdAndPurposeAndExpiresAtAfter(
            eq(witness.getId()), eq(performer.getId()), eq(hospitalId),
            eq(com.example.hms.enums.WitnessConfirmationPurpose.STOCK_MOVEMENT), any(LocalDateTime.class)))
            .thenReturn(true);
        assertThat(confirmation.isConfirmed(witness.getId(), performer.getId(), hospitalId)).isTrue();
        assertThat(confirmation.isConfirmedForAdministration(witness.getId(), performer.getId(), hospitalId)).isFalse();

        org.mockito.Mockito.reset(confirmations);
        when(confirmations.existsByWitnessUserIdAndPerformedByUserIdAndHospitalIdAndPurposeAndExpiresAtAfter(
            eq(witness.getId()), eq(performer.getId()), eq(hospitalId),
            eq(com.example.hms.enums.WitnessConfirmationPurpose.ADMINISTRATION), any(LocalDateTime.class)))
            .thenReturn(true);
        assertThat(confirmation.isConfirmedForAdministration(witness.getId(), performer.getId(), hospitalId)).isTrue();
        assertThat(confirmation.isConfirmed(witness.getId(), performer.getId(), hospitalId)).isFalse();
        assertThat(confirmation.isConfirmedForAdministration(witness.getId(), null, hospitalId)).isFalse();
    }

    @Test
    @DisplayName("V676: each confirmation is kept with the purpose it was given for")
    void theConfirmationKeepsItsPurpose() {
        when(passwordEncoder.matches("s3cret", "{bcrypt}witness-hash")).thenReturn(true);

        assertThat(confirmation.confirm(witness, performer, hospitalId, "s3cret").getPurpose())
            .isEqualTo(com.example.hms.enums.WitnessConfirmationPurpose.STOCK_MOVEMENT);
        assertThat(confirmation.confirmForAdministration(witness, performer, hospitalId, "s3cret").getPurpose())
            .isEqualTo(com.example.hms.enums.WitnessConfirmationPurpose.ADMINISTRATION);
    }
}
