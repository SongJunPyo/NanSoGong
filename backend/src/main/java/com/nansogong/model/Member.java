package com.nansogong.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.UpdateTimestamp;
import org.hibernate.type.SqlTypes;

import java.time.Instant;

/** 사장님 계정 (member 표). lock_settings · lock_pin_* 는 민감 정보 잠금 (MemberLockService). */
@Entity
@Table(name = "member")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Member {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "member_id")
    private Long id;

    @Column(nullable = false, unique = true, length = 50)
    private String loginId;

    @Column(nullable = false)
    private String passwordHash;

    @Column(nullable = false, length = 50)
    private String name;

    @Column(nullable = false, length = 20)
    private String phone;

    @JdbcTypeCode(SqlTypes.JSON)
    private String lockSettings;

    private String lockPinHash;

    @Column(nullable = false)
    private short lockPinFailures;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private MemberStatus status;

    @Column(nullable = false)
    private Instant phoneVerifiedAt;

    @CreationTimestamp
    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(nullable = false)
    private Instant updatedAt;

    public void resetPassword(String passwordHash) { this.passwordHash = passwordHash; }

    public void changeName(String name) { this.name = name; }

    public void changeLockSettings(String json) { this.lockSettings = json; }

    /** 잠금 비밀번호를 새로 정하면 틀린 횟수도 처음부터 센다 */
    public void changeLockPin(String hash) {
        this.lockPinHash = hash;
        this.lockPinFailures = 0;
    }

    public void lockPinFailed() { this.lockPinFailures++; }

    public void lockPinPassed() { this.lockPinFailures = 0; }

    public void changePhone(String phone, Instant verifiedAt) {
        this.phone = phone;
        this.phoneVerifiedAt = verifiedAt;
    }

    /** 내부 데모 생성용. 실제 가입 API는 서버가 확인한 인증 시각을 받는 오버로드를 쓴다. */
    public static Member create(String loginId, String passwordHash, String name, String phone) {
        return create(loginId, passwordHash, name, phone, Instant.now());
    }

    public static Member create(String loginId, String passwordHash, String name, String phone, Instant phoneVerifiedAt) {
        Member member = new Member();
        member.loginId = loginId;
        member.passwordHash = passwordHash;
        member.name = name;
        member.phone = phone;
        member.status = MemberStatus.ACTIVE;
        member.phoneVerifiedAt = phoneVerifiedAt;
        return member;
    }
}
