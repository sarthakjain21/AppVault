package com.wallet.event;

import com.wallet.event.WalletEvents.PaymentCompletedEvent;
import com.wallet.event.WalletEvents.TransferCompletedEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Bridges in-process Spring events to Kafka, ONLY after the DB transaction
 * commits (TransactionPhase.AFTER_COMMIT).
 *
 * Why: if we published to Kafka inside the transaction and the commit then
 * failed, consumers would send "money received" emails for money that never
 * moved. After-commit publishing means at-least-once from the app's view;
 * consumers must be idempotent (they key off transactionId).
 *
 * The remaining gap (commit succeeds, process dies before publish) is what a
 * transactional outbox pattern solves — called out in the interview guide.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DomainEventPublisher {

    private final KafkaTemplate<String, Object> kafkaTemplate;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void on(TransferCompletedEvent event) {
        // Key by source wallet → all events of one wallet land in one partition, in order.
        kafkaTemplate.send(WalletEvents.TOPIC_TRANSFER_COMPLETED,
                event.sourceWalletId().toString(), event);
        log.debug("Published transfer event {}", event.transactionId());
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void on(PaymentCompletedEvent event) {
        kafkaTemplate.send(WalletEvents.TOPIC_PAYMENT_COMPLETED,
                event.walletId().toString(), event);
        log.debug("Published payment event {}", event.paymentOrderId());
    }
}
