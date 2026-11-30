package com.nansogong.dto;

import com.fasterxml.jackson.annotation.JsonFormat;
import jakarta.validation.constraints.NotNull;

import java.time.LocalTime;

/** 쿠폰을 쓰지 않을 시간대 (한국 시간, "12:00" ~ "13:00"). 시작 < 끝, 자정을 넘는 구간은 두 개로 나눠 적는다 */
public record CouponTimeRange(
        @NotNull @JsonFormat(pattern = "HH:mm") LocalTime start,
        @NotNull @JsonFormat(pattern = "HH:mm") LocalTime end
) {}
