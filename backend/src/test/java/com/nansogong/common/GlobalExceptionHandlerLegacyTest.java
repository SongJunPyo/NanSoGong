package com.nansogong.common;

import com.nansogong.controller.InventoryStockController;
import com.nansogong.controller.SalesSummaryController;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerMapping;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;

/** {@link GlobalExceptionHandler.Legacy} 의 컨트롤러 목록 · 로그가 예전 도메인별 변환기와 같은지 확인한다 */
@ExtendWith(OutputCaptureExtension.class)
class GlobalExceptionHandlerLegacyTest {

    @Test
    void assignableTypes_와_도메인_목록이_같다() {
        var advice = GlobalExceptionHandler.Legacy.class.getAnnotation(RestControllerAdvice.class);
        assertThat(Set.of(advice.assignableTypes()))
                .containsExactlyInAnyOrderElementsOf(GlobalExceptionHandler.Legacy.DOMAINS.keySet());
    }

    @Test
    void 재고_예상_못한_오류는_스택_트레이스_전체를_남긴다(CapturedOutput output) throws Exception {
        var response = handle(InventoryStockController.class, new IllegalStateException("boom"));

        assertThat(response.getStatusCode().value()).isEqualTo(500);
        assertThat(output).contains("재고 API 처리 실패").contains("java.lang.IllegalStateException: boom")
                .contains("\tat ");
    }

    @Test
    void 재고_저장_충돌은_원인을_경고로_남긴다(CapturedOutput output) throws Exception {
        var response = handle(InventoryStockController.class, new DataIntegrityViolationException("duplicate key"));

        assertThat(response.getStatusCode().value()).isEqualTo(409);
        assertThat(output).contains("재고 저장 충돌").contains("duplicate key");
    }

    @Test
    void 매출_DB_일시_오류는_클래스_이름만_남긴다(CapturedOutput output) throws Exception {
        var response = handle(SalesSummaryController.class, new QueryTimeoutException("sensitive-sql"));

        assertThat(response.getStatusCode().value()).isEqualTo(503);
        assertThat(output).contains("매출 · 입출금 조회 DB 일시 오류: QueryTimeoutException")
                .doesNotContain("sensitive-sql");
    }

    private static org.springframework.http.ResponseEntity<?> handle(Class<?> controller, Exception exception)
            throws Exception {
        var request = new MockHttpServletRequest();
        var handler = mock(HandlerMethod.class);
        doReturn(controller).when(handler).getBeanType();
        request.setAttribute(HandlerMapping.BEST_MATCHING_HANDLER_ATTRIBUTE, handler);
        return new GlobalExceptionHandler.Legacy().handle(exception, request);
    }
}
