package com.nansogong.repository;

import com.nansogong.model.Approval;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface ApprovalRepository extends JpaRepository<Approval, Long> {

    /** 이 제안의 가장 최근 결정 */
    Optional<Approval> findFirstBySuggestionIdOrderByIdDesc(Long suggestionId);
}
