package com.nansogong.controller;

import com.nansogong.service.IntegrationWebhookService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 토스플레이스 웹훅 수신 (#353). 로그인 없이 받고, 대신 서명(x-toss-signature)으로 토스가 보낸 것인지 확인한다.
 * 받으면 바로 200 (같은 이벤트를 다시 받아도 200). 서명 · 시각이 틀리면 401, 본문 모양이 틀리면 400.
 */
@RestController
@RequestMapping("/api/webhooks/tossplace")
@RequiredArgsConstructor
public class IntegrationWebhookController {

    private final IntegrationWebhookService webhookService;

    @PostMapping
    public ResponseEntity<Void> receive(@RequestHeader(value = "x-toss-webhook-id", required = false) String webhookId,
                                        @RequestHeader(value = "x-toss-delivery-id", required = false) String deliveryId,
                                        @RequestHeader(value = "x-toss-timestamp", required = false) String timestamp,
                                        @RequestHeader(value = "x-toss-signature", required = false) String signature,
                                        @RequestBody byte[] body) {
        webhookService.receive(webhookId, deliveryId, timestamp, signature, body);
        return ResponseEntity.ok().build();
    }
}
