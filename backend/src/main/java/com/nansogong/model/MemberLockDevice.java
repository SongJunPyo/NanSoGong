package com.nansogong.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.CreationTimestamp;

import java.time.Instant;
import java.util.UUID;

/** 잠금 비밀번호만으로 로그인할 수 있게 등록한 기기 (member_lock_device 표). 기기 키 원문은 저장하지 않는다. */
@Entity
@Table(name = "member_lock_device")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class MemberLockDevice {

    @Id
    @Column(name = "device_id")
    private UUID id;

    @Column(nullable = false)
    private Long memberId;

    @Column(nullable = false, length = 64)
    private String keyHash;

    @Column(nullable = false, length = 64)
    private String credentialVersion;

    @CreationTimestamp
    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    private Instant lastUsedAt;

    public void used() { this.lastUsedAt = Instant.now(); }

    public static MemberLockDevice create(UUID id, Long memberId, String keyHash, String credentialVersion) {
        MemberLockDevice device = new MemberLockDevice();
        device.id = id;
        device.memberId = memberId;
        device.keyHash = keyHash;
        device.credentialVersion = credentialVersion;
        return device;
    }
}
