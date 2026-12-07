package com.nansogong.repository;

import com.nansogong.model.MemberLockDevice;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.UUID;

public interface MemberLockDeviceRepository extends JpaRepository<MemberLockDevice, UUID> {

    List<MemberLockDevice> findAllByMemberIdOrderByCreatedAtDesc(Long memberId);

    @Modifying
    @Query("delete from MemberLockDevice device where device.memberId = :memberId")
    void deleteAllOfMember(@Param("memberId") Long memberId);

    @Modifying
    @Query("delete from MemberLockDevice device where device.id = :id and device.memberId = :memberId")
    int deleteOfMember(@Param("id") UUID id, @Param("memberId") Long memberId);
}
