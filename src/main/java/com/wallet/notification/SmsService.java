package com.wallet.notification;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.UUID;

/** Mock SMS provider — logs instead of calling Twilio/SNS. */
@Slf4j
@Service
public class SmsService {

    public void send(UUID userId, String message) {
        log.info("[SMS →user:{}] {}", userId, message);
    }
}
