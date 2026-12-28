package com.example.hms.repository.pharmacy;

import com.example.hms.enums.WitnessConfirmationPurpose;
import com.example.hms.model.pharmacy.StockWitnessConfirmation;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Review of #1926 (QA R117-D-13), on H2 with real transactions: the second person's confirmation is spent by one
 * stock adjustment, in that adjustment's transaction. An adjustment that is refused afterwards rolls the spending
 * back with it; a confirmation given for something else (a controlled drug's witness, a bedside dose) is never
 * spent by an adjustment.
 */
@DataJpaTest
@ActiveProfiles("test")
@org.springframework.context.annotation.Import(com.example.hms.security.EncryptionKeyHolder.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@DisplayName("The second person's confirmation is spent once, with the adjustment (review of #1926)")
class StockAdjustmentConfirmationSpendRepositoryTest {

    @Autowired private StockWitnessConfirmationRepository repository;
    @Autowired private PlatformTransactionManager transactionManager;

    private final UUID secondPerson = UUID.randomUUID();
    private final UUID performer = UUID.randomUUID();
    private final UUID hospital = UUID.randomUUID();

    private void confirmed(WitnessConfirmationPurpose purpose) {
        LocalDateTime now = LocalDateTime.now();
        repository.saveAndFlush(StockWitnessConfirmation.builder().witnessUserId(secondPerson)
            .performedByUserId(performer).hospitalId(hospital).method("PASSWORD").confirmedAt(now)
            .expiresAt(now.plusMinutes(5)).purpose(purpose).build());
    }

    private boolean stands(WitnessConfirmationPurpose purpose) {
        return repository.existsByWitnessUserIdAndPerformedByUserIdAndHospitalIdAndPurposeAndExpiresAtAfter(
            secondPerson, performer, hospital, purpose, LocalDateTime.now());
    }

    private int spendInATransaction(boolean thenRefuse) {
        TransactionTemplate adjustment = new TransactionTemplate(transactionManager);
        return adjustment.execute(status -> {
            int spent = repository.consumeStockAdjustment(secondPerson, performer, hospital, LocalDateTime.now());
            if (thenRefuse) {
                status.setRollbackOnly();
            }
            return spent;
        });
    }

    @Test
    @DisplayName("an adjustment refused after the spending gives the confirmation back; the next one spends it once")
    void aRefusedAdjustmentDoesNotBurnIt() {
        confirmed(WitnessConfirmationPurpose.STOCK_ADJUSTMENT);

        assertThat(spendInATransaction(true)).isEqualTo(1);
        assertThat(stands(WitnessConfirmationPurpose.STOCK_ADJUSTMENT)).as("rolled back with the adjustment").isTrue();

        assertThat(spendInATransaction(false)).isEqualTo(1);
        assertThat(stands(WitnessConfirmationPurpose.STOCK_ADJUSTMENT)).isFalse();
        assertThat(spendInATransaction(false)).as("a second adjustment has nothing to spend").isZero();
    }

    @Test
    @DisplayName("an adjustment spends no confirmation given for a controlled drug's witness or a bedside dose")
    void otherPurposesAreUntouched() {
        confirmed(WitnessConfirmationPurpose.STOCK_MOVEMENT);
        confirmed(WitnessConfirmationPurpose.ADMINISTRATION);

        assertThat(spendInATransaction(false)).isZero();
        assertThat(stands(WitnessConfirmationPurpose.STOCK_MOVEMENT)).isTrue();
        assertThat(stands(WitnessConfirmationPurpose.ADMINISTRATION)).isTrue();
    }

    @Test
    @DisplayName("a confirmation given to another performer, or at another hospital, is not spent")
    void onlyThisPairAtThisHospital() {
        confirmed(WitnessConfirmationPurpose.STOCK_ADJUSTMENT);

        TransactionTemplate adjustment = new TransactionTemplate(transactionManager);
        int byAnotherPerformer = adjustment.execute(status -> repository.consumeStockAdjustment(secondPerson,
            UUID.randomUUID(), hospital, LocalDateTime.now()));
        int atAnotherHospital = adjustment.execute(status -> repository.consumeStockAdjustment(secondPerson,
            performer, UUID.randomUUID(), LocalDateTime.now()));
        assertThat(byAnotherPerformer).isZero();
        assertThat(atAnotherHospital).isZero();
        assertThat(stands(WitnessConfirmationPurpose.STOCK_ADJUSTMENT)).isTrue();
    }
}
