package com.nansogong.service;

import com.nansogong.dto.PurchaseCheckoutLine;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** 실행기 명령 모양 (contracts/executor) — 순수 함수 (#408) */
class PurchaseCheckoutCommandsTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Instant ISSUED = Instant.parse("2026-12-07T01:05:00Z");

    @Test
    void createCheckoutMatchesContractShape() throws Exception {
        UUID commandId = UUID.randomUUID();
        List<PurchaseCheckoutLine> lines = List.of(
                new PurchaseCheckoutLine(11L, 301L, 1L, "B-3101", "OPT-B", "기본", 9, "새벽곳간", LocalDate.of(2026, 12, 9)),
                new PurchaseCheckoutLine(12L, 305L, 2L, "B-5001", "OPT-A", "홀빈", 10, "새벽곳간", LocalDate.of(2026, 12, 9)));

        Map<String, Object> command = PurchaseCheckoutCommands.createCheckout(commandId, 7L, 501L, lines, 431000, ISSUED);

        JsonNode ours = JSON.valueToTree(command);
        JsonNode contract = JSON.readTree(Files.readString(Path.of("../contracts/executor/command.create-checkout.json")));
        assertThat(keys(ours)).isEqualTo(keys(contract));
        assertThat(keys(ours.get("payload"))).isEqualTo(keys(contract.get("payload")));
        assertThat(keys(ours.get("payload").get("items").get(0))).isEqualTo(keys(contract.get("payload").get("items").get(0)));
        assertThat(ours.get("commandId").asString()).isEqualTo(commandId.toString());
        assertThat(ours.get("type").asString()).isEqualTo("CREATE_CHECKOUT");
        assertThat(ours.get("storeId").isIntegralNumber()).isTrue();
        assertThat(ours.get("payload").get("executionId").asLong()).isEqualTo(501L);
        assertThat(ours.get("payload").get("maxTotalAmount").isIntegralNumber()).isTrue();
        assertThat(ours.get("payload").get("items").get(0).get("qty").isIntegralNumber()).isTrue();
        assertThat(ours.get("payload").get("items").get(0).get("deliverBy").asString()).isEqualTo("2026-12-09");
        assertThat(ours.get("payload").get("items").get(1).get("optionName").asString()).isEqualTo("홀빈");
        OffsetDateTime issued = OffsetDateTime.parse(ours.get("issuedAt").asString());
        OffsetDateTime expires = OffsetDateTime.parse(ours.get("expiresAt").asString());
        assertThat(Duration.between(issued, expires)).isEqualTo(Duration.ofMinutes(10));
        assertThat(issued.toInstant()).isEqualTo(ISSUED);
    }

    @Test
    void listOrdersExpiresInFiveMinutes() {
        Map<String, Object> command = PurchaseCheckoutCommands.listOrders(UUID.randomUUID(), 7L, Instant.parse("2026-12-07T00:00:00Z"), ISSUED);

        JsonNode node = JSON.valueToTree(command);
        assertThat(node.get("type").asString()).isEqualTo("LIST_ORDERS");
        assertThat(keys(node.get("payload"))).containsExactly("orderedFrom");
        assertThat(Duration.between(OffsetDateTime.parse(node.get("issuedAt").asString()), OffsetDateTime.parse(node.get("expiresAt").asString())))
                .isEqualTo(Duration.ofMinutes(5));
    }

    @Test
    void commandEntryStartsUndispatched() {
        Map<String, Object> command = PurchaseCheckoutCommands.listOrders(UUID.randomUUID(), 7L, ISSUED, ISSUED);

        Map<String, Object> entry = PurchaseCheckoutCommands.commandEntry(command);

        assertThat(entry.get("commandId")).isEqualTo(command.get("commandId"));
        assertThat(entry.get("type")).isEqualTo("LIST_ORDERS");
        assertThat(entry.get("dispatch")).isEqualTo("PENDING");
        assertThat(entry.get("sendAttempts")).isEqualTo(0);
        assertThat(entry.get("resentBeforeExpiry")).isEqualTo(false);
        assertThat(entry.get("result")).isNull();
        assertThat(entry.get("command")).isEqualTo(command);
    }

    // ---- 결과 대조 (Task 7) ----

    @Test
    @SuppressWarnings("unchecked")
    void checkCheckoutAcceptsContractExample() throws Exception {
        Map<String, Object> result = JSON.readValue(Files.readString(Path.of("../contracts/executor/result.create-checkout.succeeded.json")), Map.class);
        Map<String, Object> payload = Map.of("maxTotalAmount", 52000, "items", List.of(
                Map.of("productId", "P-1001", "optionId", "OPT-WHOLE", "qty", 1),
                Map.of("productId", "P-1002", "optionId", "OPT-DEFAULT", "qty", 1)));

        assertThat(PurchaseCheckoutCommands.checkCheckout(payload, (Map<String, Object>) result.get("data"), "https://mall-a.example.com")).isEmpty();
    }

    @Test
    @SuppressWarnings("unchecked")
    void checkCheckoutRejectsOverLimitUnknownProductAndBadUrl() throws Exception {
        Map<String, Object> data = (Map<String, Object>) JSON.readValue(Files.readString(Path.of("../contracts/executor/result.create-checkout.succeeded.json")), Map.class).get("data");
        Map<String, Object> payload = Map.of("maxTotalAmount", 25999, "items", List.of(
                Map.of("productId", "P-1001", "optionId", "OPT-WHOLE", "qty", 1),
                Map.of("productId", "P-1002", "optionId", "OPT-DEFAULT", "qty", 1)));
        assertThat(PurchaseCheckoutCommands.checkCheckout(payload, data, "https://mall-a.example.com")).isPresent();

        Map<String, Object> onlyOne = Map.of("maxTotalAmount", 52000, "items", List.of(Map.of("productId", "P-1002", "optionId", "OPT-DEFAULT", "qty", 1)));
        assertThat(PurchaseCheckoutCommands.checkCheckout(onlyOne, data, "https://mall-a.example.com")).isPresent();

        Map<String, Object> badUrl = new java.util.HashMap<>(data);
        badUrl.put("checkoutUrl", "javascript:alert(1)");
        Map<String, Object> both = Map.of("maxTotalAmount", 52000, "items", List.of(
                Map.of("productId", "P-1001", "optionId", "OPT-WHOLE", "qty", 1), Map.of("productId", "P-1002", "optionId", "OPT-DEFAULT", "qty", 1)));
        assertThat(PurchaseCheckoutCommands.checkCheckout(both, badUrl, "https://mall-a.example.com")).isPresent();
        // 다른 주소의 링크 (링크 바꿔치기)
        assertThat(PurchaseCheckoutCommands.checkCheckout(both, data, "https://mall-b.example.com")).isPresent();
        assertThat(PurchaseCheckoutCommands.checkCheckout(both, data, "https://mall-a.example.com")).isEmpty();
    }

    @Test
    @SuppressWarnings("unchecked")
    void paidOrderMatchesCheckoutIdAndIgnoresPendingOrOtherCheckout() throws Exception {
        Map<String, Object> data = (Map<String, Object>) JSON.readValue(Files.readString(Path.of("../contracts/executor/result.list-orders.paid.json")), Map.class).get("data");

        assertThat(PurchaseCheckoutCommands.paidOrder(data, "CK-8F21")).get().satisfies(paid -> {
            assertThat(paid.orderNo()).isEqualTo("ORD-CK8F21");
            assertThat(paid.paidAmount()).isEqualTo(26000);
            assertThat(paid.orderedAt()).isEqualTo(Instant.parse("2026-11-30T01:12:40Z"));
        });
        assertThat(PurchaseCheckoutCommands.paidOrder(data, "CK-OTHER")).isEmpty();
        Map<String, Object> order = new java.util.HashMap<>(((List<Map<String, Object>>) data.get("orders")).get(0));
        order.put("paymentStatus", "PENDING");
        assertThat(PurchaseCheckoutCommands.paidOrder(Map.of("orders", List.of(order)), "CK-8F21")).isEmpty();
    }

    private static Set<String> keys(JsonNode node) {
        Set<String> keys = new TreeSet<>();
        node.propertyNames().forEach(keys::add);
        return keys;
    }
}
