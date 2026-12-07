package com.nansogong.dto;

import com.nansogong.model.MemberLockDevice;

import java.time.Instant;
import java.util.UUID;

/** 간편 로그인 기기 목록의 한 줄. 기기 키는 내려주지 않는다. lastUsedAt 은 간편 로그인에 쓴 적이 없으면 null */
public record LockDeviceListResponse(UUID deviceId, Instant createdAt, Instant lastUsedAt) {
    public static LockDeviceListResponse from(MemberLockDevice device) {
        return new LockDeviceListResponse(device.getId(), device.getCreatedAt(), device.getLastUsedAt());
    }
}
