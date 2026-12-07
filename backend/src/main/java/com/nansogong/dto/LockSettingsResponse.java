package com.nansogong.dto;

import com.nansogong.model.LockScreen;

import java.util.List;

/**
 * 민감 정보 잠금 설정.
 * pinSet: 잠금 비밀번호를 정했는지 · pinLocked: 5번 틀려서 다시 정해야 하는지
 */
public record LockSettingsResponse(boolean enabled, List<LockScreen> screens, boolean pinSet, boolean pinLocked) {}
