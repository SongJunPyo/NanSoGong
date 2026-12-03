package com.nansogong.controller;

import com.nansogong.service.IntegrationWebhookService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;

/**
 * 토스플레이스 웹훅 수신 (#353). 로그인 없이 받고, 대신 서명(x-toss-signature)으로 토스가 보낸 것인지 확인한다.
 * 받으면 바로 200 (같은 이벤트를 다시 받아도 200). 본문이 1MB 를 넘으면 413, 서명 · 시각이 틀리면 401, 본문 모양이 틀리면 400.
 * 본문은 @RequestBody 대신 직접 읽는다 (서명 확인 전에 크기부터 막으려고).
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
                                        HttpServletRequest request) throws IOException {
        byte[] body = webhookService.readBody(request.getContentLengthLong(), request.getInputStream());
        webhookService.receive(webhookId, deliveryId, timestamp, signature, body);
        return ResponseEntity.ok().build();
    }
}
