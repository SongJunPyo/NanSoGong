package com.nansogong.dto;

/** 간편 로그인 기기 등록 결과. deviceKey 는 이때 한 번만 내려준다 (서버에는 원문이 없다) */
public record LockDeviceResponse(String deviceKey) {
    @Override public String toString() { return "LockDeviceResponse[redacted]"; }
}
