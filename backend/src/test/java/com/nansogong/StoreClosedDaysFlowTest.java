package com.nansogong;

import com.nansogong.dto.StoreUpdateRequest;
import com.nansogong.model.Member;
import com.nansogong.model.Store;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.StoreRepository;
import com.nansogong.service.StoreService;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 스케줄러용 매장 계약 (#268): DB 저장 → 전체 매장 휴무일 조회 → 설정 변경 후 재조회. */
@SpringBootTest
@Import(TestcontainersConfig.class)
@Transactional
class StoreClosedDaysFlowTest {
    @Autowired StoreService stores;
    @Autowired StoreRepository storeRepository;
    @Autowired MemberRepository memberRepository;
    @Autowired EntityManager entityManager;
    @Autowired JdbcTemplate jdbc;

    private Long ownerId;
    private Long otherOwnerId;
    private Long storeId;
    private Long otherStoreId;
    private Long unsetStoreId;
    private Long emptyStoreId;

    @BeforeEach
    void setUp() {
        ownerId = memberRepository.save(Member.create("closed-days-owner", "hash", "테스트", "010-0000-0001")).getId();
        otherOwnerId = memberRepository.save(Member.create("closed-days-other", "hash", "테스트", "010-0000-0002")).getId();
        storeId = store(ownerId, 1);
        otherStoreId = store(otherOwnerId, 1);
        unsetStoreId = store(ownerId, 2);
        emptyStoreId = store(ownerId, 3);
        configure(ownerId, storeId, List.of("mon", "wed"));
        configure(otherOwnerId, otherStoreId, List.of("sun"));
        configure(ownerId, emptyStoreId, List.of());
        entityManager.flush();
        entityManager.clear();
    }

    @Test
    void readsAllOwnersStoresAndPreservesUnsetAndEmptyDaysFromTheDatabase() {
        var result = stores.closedDaysByStore();

        assertThat(result).containsEntry(storeId, List.of("mon", "wed"))
                .containsEntry(otherStoreId, List.of("sun"))
                .containsEntry(unsetStoreId, List.of())
                .containsEntry(emptyStoreId, List.of());
        assertThat(storeRepository.findById(unsetStoreId).orElseThrow().getClosedDays()).isNull();
    }

    @Test
    void filtersNullElementsFromLegacyJsonWithoutLosingOtherStores() {
        jdbc.update("UPDATE store SET closed_days = CAST(? AS jsonb) WHERE store_id = ?",
                "[\"sun\", null]", otherStoreId);
        jdbc.update("UPDATE store SET closed_days = CAST(? AS jsonb) WHERE store_id = ?",
                "[null, null]", emptyStoreId);
        entityManager.clear();

        assertThat(stores.closedDaysByStore())
                .containsEntry(storeId, List.of("mon", "wed"))
                .containsEntry(otherStoreId, List.of("sun"))
                .containsEntry(unsetStoreId, List.of())
                .containsEntry(emptyStoreId, List.of());
        entityManager.flush();
        entityManager.clear();
        assertThat(storeRepository.findById(otherStoreId).orElseThrow().getClosedDays())
                .containsExactly("sun", null);
    }

    @Test
    void theNextReadReflectsChangedClosedDaysWithoutChangingThePreviousResult() {
        var before = stores.closedDaysByStore();

        configure(ownerId, storeId, List.of("fri", "sat"));
        entityManager.flush();
        entityManager.clear();

        assertThat(stores.closedDaysByStore()).containsEntry(storeId, List.of("fri", "sat"));
        assertThat(before.get(storeId)).containsExactly("mon", "wed");
    }

    @Test
    void theSchedulerContractDoesNotRemoveTheExistingMemberReadPermissionCheck() {
        assertThat(stores.closedDaysByStore()).containsKeys(storeId, otherStoreId);

        assertThatThrownBy(() -> stores.getMine(otherOwnerId, storeId))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));
    }

    private Long store(Long memberId, int number) {
        return storeRepository.save(Store.create(memberId, "%09d%d".formatted(memberId, number),
                "휴무일 테스트 매장", "테스트", LocalDate.of(2026, 1, 1))).getId();
    }

    private void configure(Long memberId, Long id, List<String> days) {
        stores.updateBasics(memberId, id, new StoreUpdateRequest("휴무일 테스트 매장", "카페", "테스트 주소",
                "09:00", "18:00", days));
    }
}
