package com.example.hms.service.billing;

import com.example.hms.event.BillableOrderServedEvent;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * QA r115: bills an order carried out that no visit bills, after the clinical write commits and in its own
 * transaction, so a failed charge never undoes the act. A failure is logged with ids only, and the order stays on the
 * cashier's list ({@link OrderChargeService#unbilled}).
 */
@Slf4j
@Component
public class OrderServedChargeListener {

    private final OrderChargeService orderChargeService;
    private final TransactionTemplate chargeTx;

    public OrderServedChargeListener(OrderChargeService orderChargeService,
                                     PlatformTransactionManager transactionManager) {
        this.orderChargeService = orderChargeService;
        this.chargeTx = new TransactionTemplate(transactionManager);
        this.chargeTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onServed(BillableOrderServedEvent event) {
        try {
            chargeTx.executeWithoutResult(status ->
                orderChargeService.charge(event.type(), event.orderId(), event.hospitalId()));
        } catch (RuntimeException ex) {
            log.warn("{} {} was not billed when carried out: {}", event.type(), event.orderId(),
                ex.getClass().getSimpleName());
        }
    }
}
