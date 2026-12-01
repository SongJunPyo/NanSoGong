package com.nansogong.dto;

import org.springframework.data.domain.Page;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * 실제 재고·미입고 발주의 조회 결과다. dataSummary는 서버의 사실 요약이며 AI 생성문이 아니다.
 * inventoryPage/inventorySize와 receivingPage/receivingSize로 두 목록을 각각 조회한다.
 * 미입고가 실제 도착을 뜻하지는 않는다.
 */
public record HomeBriefingResponse(
        Long storeId, LocalDate businessDate, Instant fetchedAt, String summarySource, List<String> dataSummary,
        HomeDataSection<Page<InventoryStockSummaryResponse>> inventory,
        HomeDataSection<Page<PurchaseOrderSummaryResponse>> receiving,
        HomeDataSection<Void> aiAnalysis, HomeDataSection<Void> suggestions
) {}
