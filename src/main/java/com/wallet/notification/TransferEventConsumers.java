package com.wallet.notification;

import com.wallet.audit.AuditLog;
import com.wallet.audit.AuditLogRepository;
import com.wallet.event.WalletEvents;
import com.wallet.event.WalletEvents.PaymentCompletedEvent;
import com.wallet.event.WalletEvents.TransferCompletedEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * Fan-out consumers. Each has its OWN consumer group, so each receives every
 * event independently — notification, audit and analytics all see every
 * transfer, at their own pace, with their own offsets.
 *
 * This is why Kafka (and not a direct method call) sits between the transfer
 * and its side effects: the transfer commits in milliseconds regardless of
 * how slow email is, and a crashed consumer resumes from its last offset
 * instead of losing work.
 *
 * Failures retry with exponential backoff, then land in <topic>.DLT
 * (see KafkaConfig). Consumers are idempotent-friendly: everything is keyed
 * by transactionId.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TransferEventConsumers {

    private final NotificationRepository notificationRepository;
    private final AuditLogRepository auditLogRepository;
    private final EmailService emailService;
    private final SmsService smsService;

    // ---------------- notification service ----------------
    @KafkaListener(topics = WalletEvents.TOPIC_TRANSFER_COMPLETED, groupId = "notification-service")
    public void notifyUsers(TransferCompletedEvent event) {
        notificationRepository.save(Notification.builder()
                .userId(event.sourceUserId())
                .channel(Notification.Channel.PUSH)
                .subject("Transfer sent")
                .body("You sent %s %s (txn %s)".formatted(event.amount(), event.currency(), event.transactionId()))
                .status("SENT")
                .build());
        notificationRepository.save(Notification.builder()
                .userId(event.targetUserId())
                .channel(Notification.Channel.PUSH)
                .subject("Money received")
                .body("You received %s %s (txn %s)".formatted(event.amount(), event.currency(), event.transactionId()))
                .status("SENT")
                .build());
        smsService.send(event.targetUserId(), "You received " + event.amount() + " " + event.currency());
    }

    // ---------------- email service ----------------
    @KafkaListener(topics = WalletEvents.TOPIC_TRANSFER_COMPLETED, groupId = "email-service")
    public void sendEmails(TransferCompletedEvent event) {
        emailService.send("user-" + event.sourceUserId(), "Transfer confirmation",
                "Your transfer of %s %s completed. Txn: %s"
                        .formatted(event.amount(), event.currency(), event.transactionId()));
    }

    // ---------------- audit service ----------------
    @KafkaListener(topics = WalletEvents.TOPIC_TRANSFER_COMPLETED, groupId = "audit-service")
    public void audit(TransferCompletedEvent event) {
        auditLogRepository.save(AuditLog.builder()
                .actorId(event.sourceUserId())
                .action("TRANSFER_COMPLETED")
                .entityType("TRANSACTION")
                .entityId(event.transactionId().toString())
                .detail("%s %s from wallet %s to wallet %s".formatted(
                        event.amount(), event.currency(), event.sourceWalletId(), event.targetWalletId()))
                .build());
    }

    // ---------------- analytics service (mock: just logs/metrics) ----------------
    @KafkaListener(topics = WalletEvents.TOPIC_TRANSFER_COMPLETED, groupId = "analytics-service")
    public void analytics(TransferCompletedEvent event) {
        log.info("[ANALYTICS] transfer amount={} currency={} at={}",
                event.amount(), event.currency(), event.occurredAt());
    }

    // ---------------- payment events → audit ----------------
    @KafkaListener(topics = WalletEvents.TOPIC_PAYMENT_COMPLETED, groupId = "audit-service")
    public void auditPayment(PaymentCompletedEvent event) {
        auditLogRepository.save(AuditLog.builder()
                .actorId(event.userId())
                .action("PAYMENT_" + event.status())
                .entityType("PAYMENT_ORDER")
                .entityId(event.paymentOrderId().toString())
                .detail("Top-up %s %s to wallet %s".formatted(
                        event.amount(), event.currency(), event.walletId()))
                .build());
    }
}
