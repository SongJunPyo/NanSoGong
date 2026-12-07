package com.nansogong.dto;

import com.nansogong.model.LockScreen;
import jakarta.validation.constraints.NotNull;

import java.util.Set;

/** 민감 정보 잠금 설정 저장: 사용 여부 · 잠글 화면 */
public record LockSettingsRequest(
        @NotNull(message = "잠금 사용 여부를 보내 주세요") Boolean enabled,
        @NotNull(message = "잠글 화면 목록을 보내 주세요") Set<@NotNull LockScreen> screens
) {}
