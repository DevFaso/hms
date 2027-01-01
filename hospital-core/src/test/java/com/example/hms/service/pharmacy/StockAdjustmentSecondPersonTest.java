package com.example.hms.service.pharmacy;

import com.example.hms.exception.FieldBusinessException;
import com.example.hms.model.Hospital;
import com.example.hms.model.User;
import com.example.hms.model.pharmacy.InventoryItem;
import com.example.hms.model.pharmacy.Pharmacy;
import com.example.hms.model.pharmacy.StockWitnessConfirmation;
import com.example.hms.payload.dto.pharmacy.StockWitnessCandidateDTO;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * QA R117-D-13: the second person of a manual stock adjustment. These pin who may be one, that a name alone is
 * not one, and what a hospital with nobody else does.
 */
@DisplayName("QA R117-D-13: the second person of a manual stock adjustment")
class StockAdjustmentSecondPersonTest {

    private final UserRoleHospitalAssignmentRepository assignments = mock(UserRoleHospitalAssignmentRepository.class);
    private final ControlledWitnessConfirmation confirmation = mock(ControlledWitnessConfirmation.class);
    private final StockAdjustmentSecondPerson rule = new StockAdjustmentSecondPerson(assignments, confirmation);

    private final UUID hospitalId = UUID.randomUUID();
    private User performer;
    private User colleague;
    private InventoryItem item;

    @BeforeEach
    void people() {
        performer = person("Awa", "Counter");
        colleague = person("Binta", "Store");
        Hospital hospital = new Hospital();
        hospital.setId(hospitalId);
        item = InventoryItem.builder().pharmacy(Pharmacy.builder().hospital(hospital).name("Main").build()).build();
    }

    private static User person(String first, String last) {
        User user = new User();
        user.setId(UUID.randomUUID());
        user.setFirstName(first);
        user.setLastName(last);
        user.setUsername((first + "." + last).toLowerCase());
        return user;
    }

    private void holders(User... users) {
        when(assignments.findLiveUsersAtHospitalWithRoleCodes(hospitalId, StockCountService.CONFIRMER_ROLE_CODES))
            .thenReturn(List.of(users));
    }

    private void refused(UUID named, String key) {
        assertThatThrownBy(() -> rule.require(named, item, performer))
            .isInstanceOfSatisfying(FieldBusinessException.class, ex -> {
                assertThat(ex.getField()).isEqualTo("witnessedBy");
                assertThat(ex.getMessageKey()).isEqualTo(key);
            });
    }

    @Test
    @DisplayName("the colleagues are read at the hospital that owns the stock, for the roles that confirm a count")
    void readsTheOwningHospital() {
        holders(performer);

        rule.require(null, item, performer);

        verify(assignments).findLiveUsersAtHospitalWithRoleCodes(hospitalId, StockCountService.CONFIRMER_ROLE_CODES);
        assertThat(StockCountService.CONFIRMER_ROLE_CODES)
            .contains("PHARMACIST", "INVENTORY_CLERK", "STORE_MANAGER", "HOSPITAL_ADMIN");
    }

    @Test
    void aloneWhenTheOnlyOtherHolderCannotConfirm() {
        holders(performer, colleague);
        when(confirmation.methodFor(colleague)).thenReturn(ControlledWitnessConfirmation.METHOD_UNAVAILABLE);
        assertThat(rule.require(null, item, performer).recordedAlone()).isTrue();
    }

    @Test
    @DisplayName("nobody else holds a stock role: recorded alone, and any name sent is not kept")
    void aloneWhereNobodyElse() {
        holders(performer);

        assertThat(rule.require(null, item, performer).recordedAlone()).isTrue();
        assertThat(rule.require(UUID.randomUUID(), item, performer).secondPerson()).isNull();
        verify(confirmation, never()).consumeAdjustment(any(), any(), any());
    }

    @Test
    @DisplayName("somebody else holds a stock role: an adjustment naming nobody is refused")
    void requiredWhenSomebodyElse() {
        holders(performer, colleague);

        refused(null, StockAdjustmentSecondPerson.REQUIRED_KEY);
    }

    @Test
    @DisplayName("whoever records is not their own second person")
    void notSelf() {
        holders(performer, colleague);

        refused(performer.getId(), StockAdjustmentSecondPerson.NOT_SELF_KEY);
    }

    @Test
    @DisplayName("a person with no current stock role at the hospital is not a second person")
    void strangerRefused() {
        holders(performer, colleague);

        refused(UUID.randomUUID(), StockAdjustmentSecondPerson.INVALID_KEY);
    }

    @Test
    @DisplayName("a colleague named but not confirmed with their own factor is refused")
    void namedIsNotConfirmed() {
        holders(performer, colleague);
        when(confirmation.consumeAdjustment(colleague.getId(), performer.getId(), hospitalId)).thenReturn(false);

        refused(colleague.getId(), StockAdjustmentSecondPerson.NOT_CONFIRMED_KEY);
    }

    @Test
    @DisplayName("a colleague who confirmed is the second person")
    void confirmedColleague() {
        holders(performer, colleague);
        when(confirmation.consumeAdjustment(colleague.getId(), performer.getId(), hospitalId)).thenReturn(true);

        StockAdjustmentSecondPerson.Decision decision = rule.require(colleague.getId(), item, performer);

        assertThat(decision.secondPerson()).isSameAs(colleague);
        assertThat(decision.recordedAlone()).isFalse();
    }

    @Test
    @DisplayName("review of #1926: one confirmation allows one adjustment; the next asks the second person again")
    void oneConfirmationOneAdjustment() {
        holders(performer, colleague);
        when(confirmation.consumeAdjustment(colleague.getId(), performer.getId(), hospitalId)).thenReturn(true, false);

        assertThat(rule.require(colleague.getId(), item, performer).secondPerson()).isSameAs(colleague);
        refused(colleague.getId(), StockAdjustmentSecondPerson.NOT_CONFIRMED_KEY);
    }

    @Test
    @DisplayName("review of #1926: a colleague who may not be the second person has no confirmation spent")
    void anIneligibleNameSpendsNothing() {
        holders(performer, colleague);

        refused(performer.getId(), StockAdjustmentSecondPerson.NOT_SELF_KEY);
        refused(UUID.randomUUID(), StockAdjustmentSecondPerson.INVALID_KEY);
        verify(confirmation, never()).consumeAdjustment(any(), any(), any());
    }

    @Test
    @DisplayName("confirming: only an eligible colleague's secret is ever checked")
    void confirmChecksEligibilityFirst() {
        holders(performer, colleague);
        StockWitnessConfirmation saved = StockWitnessConfirmation.builder().witnessUserId(colleague.getId()).build();
        when(confirmation.confirmForAdjustment(colleague, performer, hospitalId, "s3cret")).thenReturn(saved);

        assertThat(rule.confirm(colleague.getId(), "s3cret", performer, hospitalId)).isSameAs(saved);
        assertThatThrownBy(() -> rule.confirm(performer.getId(), "s3cret", performer, hospitalId))
            .isInstanceOf(FieldBusinessException.class);
        assertThatThrownBy(() -> rule.confirm(UUID.randomUUID(), "s3cret", performer, hospitalId))
            .isInstanceOf(FieldBusinessException.class);
        assertThatThrownBy(() -> rule.confirm(null, "s3cret", performer, hospitalId))
            .isInstanceOf(FieldBusinessException.class);
        verify(confirmation).confirmForAdjustment(any(), any(), any(), any());
    }

    @Test
    @DisplayName("the list offered is the colleagues, never the caller, by name")
    void candidatesExcludeTheCaller() {
        User zed = person("Zed", "Admin");
        holders(zed, performer, colleague);
        when(confirmation.methodFor(any())).thenReturn("PASSWORD");

        List<StockWitnessCandidateDTO> offered = rule.candidates(hospitalId, performer.getId());

        assertThat(offered).extracting(StockWitnessCandidateDTO::userId).containsExactly(colleague.getId(), zed.getId());
        assertThat(offered.get(0).displayName()).isEqualTo("Binta Store");
        assertThat(rule.candidates(null, performer.getId())).isEmpty();
    }

    @Test
    @DisplayName("the edge's question has the same answer as the rule")
    void mayConfirmFollowsTheRule() {
        holders(performer, colleague);

        assertThat(rule.mayConfirm(colleague.getId(), performer.getId(), hospitalId)).isTrue();
        assertThat(rule.mayConfirm(performer.getId(), performer.getId(), hospitalId)).isFalse();
        assertThat(rule.mayConfirm(UUID.randomUUID(), performer.getId(), hospitalId)).isFalse();
    }
}
