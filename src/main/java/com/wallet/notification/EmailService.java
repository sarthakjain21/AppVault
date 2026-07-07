package com.wallet.notification;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * Mock email sender — logs instead of calling an SMTP/SES provider.
 * The interface stays realistic so swapping in a real provider is a
 * one-class change (and in prod this call would be behind Kafka anyway).
 */
@Slf4j
@Service
public class EmailService {

    public void send(String to, String subject, String body) {
        log.info("[EMAIL →{}] {} | {}", to, subject, body);
    }
}
