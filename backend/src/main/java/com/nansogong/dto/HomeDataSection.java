package com.nansogong.dto;

import io.swagger.v3.oas.annotations.media.Schema;

/** 정상적으로 받은 빈 값과 조회 실패를 구분한다. data가 null이면 0건으로 표시하지 않는다. */
public record HomeDataSection<T>(boolean available, T data, Error error) {
    public static <T> HomeDataSection<T> available(T data) {
        return new HomeDataSection<>(true, data, null);
    }

    public static <T> HomeDataSection<T> unavailable(String code, String message) {
        return new HomeDataSection<>(false, null, new Error(code, message));
    }

    @Schema(name = "HomeSectionError")
    public record Error(String code, String message) {}
}
