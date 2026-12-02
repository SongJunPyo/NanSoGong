package com.nansogong.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * 입출금 조회 (#69, UF-17 5단계). 금융 거래일(한국 시간) 기준. 매출(POS 판매일 기준)과 합산하지 않는다.
 * 받지 못한 날은 0 이 아니라 null 이다 (동기화 실패 · 미연동을 입출금 없음으로 보여 주지 않는다).
 *
 * @param inAmount    기간 입금 합계. 받은 날이 하루도 없으면 null
 * @param outAmount   기간 출금 합계. 받은 날이 하루도 없으면 null
 * @param netAmount   순입출금 = 입금 − 출금 (예상 이익과 다르다). 받은 날이 하루도 없으면 null
 * @param receivedFrom 받은 범위의 시작일 (조회에 넣기로 한 계좌의 가장 이른 거래 날짜). 그 전은 수집 시작 전이다. 거래가 없으면 null
 * @param syncedUntil  이 시각까지의 거래를 받았다고 보는 기준. 금융 연동이 없거나 한 번도 받지 않았으면 null
 * @param connections  매장의 금융(OPEN_BANKING) 연동 상태. 비어 있으면 연동 안 됨
 * @param days         from ~ to 하루도 빠짐없이. 받은 범위(receivedFrom ~ syncedUntil) 안에서 거래 없는 날은 0, 밖은 금액이 null
 */
public record SalesCashflowResponse(
        LocalDate from,
        LocalDate to,
        BigDecimal inAmount,
        BigDecimal outAmount,
        BigDecimal netAmount,
        LocalDate receivedFrom,
        Instant syncedUntil,
        List<IntegrationConnectionResponse> connections,
        List<Day> days,
        IntegrationFinancialOriginResponse origin
) {
    /** 하루치. 받지 못한 날(수집 시작 전 · 마지막 동기화 이후 · 미연동)은 세 금액이 모두 null */
    @Schema(name = "SalesCashflowDay")   // Swagger 이름 (Day 가 다른 응답과 겹치지 않게)
    public record Day(LocalDate date, BigDecimal inAmount, BigDecimal outAmount, BigDecimal netAmount) {}
}
