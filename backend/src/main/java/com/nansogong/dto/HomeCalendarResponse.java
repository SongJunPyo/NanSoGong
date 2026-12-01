package com.nansogong.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.data.domain.Page;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** entries는 성공한 출처만 합친 결과다. complete=false이면 총 건수를 전체 일정 건수로 단정하지 않는다. */
public record HomeCalendarResponse(
        Long storeId, int year, int month, int radiusMeters, Instant fetchedAt, boolean complete,
        Page<Entry> entries, List<Source> sources
) {
    @Schema(name = "HomeCalendarEntry")
    public record Entry(String id, String type, String source, boolean mock, String title,
                        LocalDate startDate, LocalDate endDate, Long purchaseOrderId, String externalId) {}

    @Schema(name = "HomeCalendarSource")
    public record Source(String source, boolean available, Boolean mock, Instant fetchedAt,
                         int omittedCount, HomeDataSection.Error error) {}
}
