package com.nansogong;

import com.nansogong.dto.ExpenseConfirmationRequest;
import com.nansogong.dto.ExpenseCreateRequest;
import com.nansogong.dto.SalesDailyExpenseResponse;
import com.nansogong.model.ExpenseAllocation;
import com.nansogong.model.ExpenseCategory;
import com.nansogong.model.ExpenseConfirmationStatus;
import com.nansogong.model.Member;
import com.nansogong.model.Store;
import com.nansogong.repository.ExpenseConfirmationRepository;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.StoreRepository;
import com.nansogong.service.ExpenseService;
import com.nansogong.service.SalesDailyExpenseService;
import org.junit.jupiter.api.Test;
import org.mockito.stubbing.Answer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mockingDetails;

/**
 * 재무 캘린더 비용 조회 중에 비용 수정 · 확인이 끼어들어도 금액과 확인 상태는 같은 시점 기준이다 (#211 리뷰).
 * 읽기 스레드를 비용을 읽은 뒤 · 확인 상태를 읽기 전에 멈추고, 그 사이 다른 스레드가 1,000 → 2,000 원 수정 + 확인을 커밋한다.
 * 다른 스레드가 커밋한 값을 봐야 하므로 테스트 트랜잭션을 쓰지 않는다 (매장마다 새로 만들어 서로 겹치지 않는다).
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
class SalesCalendarExpenseSnapshotTest {

    private static final String READER = "calendar-reader";

    @Autowired SalesDailyExpenseService calendar;
    @Autowired ExpenseService expenseService;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired JdbcTemplate jdbc;
    @MockitoSpyBean ExpenseConfirmationRepository confirmations;   // 읽기 스레드를 멈추는 데만 쓴다. 평소에는 실제 동작 그대로

    @Test
    void 조회_중_수정과_확인이_끼어들어도_금액과_확인_상태는_같은_시점이다() throws Exception {
        Long memberId = memberRepository.saveAndFlush(
                Member.create("s" + UUID.randomUUID().toString().substring(0, 20), "hash", "테스트", "010-0000-0000")).getId();
        Long storeId = storeRepository.saveAndFlush(
                Store.create(memberId, "%09d3".formatted(memberId), "비용카페", "테스트", LocalDate.of(2026, 1, 1))).getId();
        Long expenseId = jdbc.queryForObject("""
                INSERT INTO expense (store_id, category, amount, period_start, period_end, source, allocation, status)
                VALUES (?, 'RENT', 1000, DATE '2026-11-02', DATE '2026-11-02', 'MANUAL', 'ON_DATE', 'APPLIED') RETURNING expense_id
                """, Long.class, storeId);

        Answer<?> real = mockingDetails(confirmations).getMockCreationSettings().getDefaultAnswer();   // 저장소 프록시라 callRealMethod 대신 원래 동작에 넘긴다
        CountDownLatch paused = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        doAnswer(call -> {
            if (READER.equals(Thread.currentThread().getName())) {   // 비용은 이미 읽었고, 확인 상태는 아직 안 읽음
                paused.countDown();
                assertThat(resume.await(20, TimeUnit.SECONDS)).isTrue();
            }
            return real.answer(call);
        }).when(confirmations).findByStoreIdAndMonthBetween(anyLong(), any(), any());

        SalesDailyExpenseResponse during;
        try (var pool = Executors.newSingleThreadExecutor(r -> new Thread(r, READER))) {
            var read = pool.submit(() -> calendar.getMonth(memberId, storeId, YearMonth.of(2026, 11)));
            assertThat(paused.await(20, TimeUnit.SECONDS)).isTrue();

            expenseService.update(memberId, storeId, expenseId, new ExpenseCreateRequest(ExpenseCategory.RENT, new BigDecimal("2000"),
                    LocalDate.of(2026, 11, 2), LocalDate.of(2026, 11, 2), ExpenseAllocation.ON_DATE, null));
            expenseService.confirmMonth(memberId, storeId, 2026, 11, ExpenseCategory.RENT,
                    new ExpenseConfirmationRequest(ExpenseConfirmationStatus.CONFIRMED));
            resume.countDown();
            during = read.get(20, TimeUnit.SECONDS);
        }

        // 조회를 시작한 시점: 1,000 원 + 월세 미확인 (새 확인 상태만 섞이면 안 된다)
        assertThat(during.total()).isEqualByComparingTo("1000");
        assertThat(during.unconfirmed()).anyMatch(c -> c.category() == ExpenseCategory.RENT);

        // 다음 조회는 수정 · 확인을 함께 본다
        SalesDailyExpenseResponse after = calendar.getMonth(memberId, storeId, YearMonth.of(2026, 11));
        assertThat(after.total()).isEqualByComparingTo("2000");
        assertThat(after.unconfirmed()).noneMatch(c -> c.category() == ExpenseCategory.RENT);
    }
}
