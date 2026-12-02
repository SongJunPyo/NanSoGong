package com.nansogong.common;

import com.nansogong.exception.BusinessException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.server.ResponseStatusException;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 공용 변환기가 도메인별 변환기보다 먼저 서는지 확인한다 (#259).
 * <p>
 * Spring 은 맞는 메서드가 있는 첫 advice 를 쓰므로, {@code @Order} 가 없으면 {@code BusinessException} 이
 * 도메인 변환기의 {@code ResponseStatusException} 핸들러에 먼저 잡혀 코드가 덮인다.
 * 여기서는 도메인 변환기를 흉내낸 advice 를 <b>먼저 등록</b>해 두고, 그래도 예외가 들고 온 코드가 살아남는지 본다.
 */
class GlobalExceptionHandlerTest {

    /** 기존 16개 변환기와 같은 모양: @Order 가 없고 ResponseStatusException 을 받아 자기 코드로 응답한다 */
    @RestControllerAdvice(assignableTypes = TestController.class)
    static class DomainStyleHandler {
        @ExceptionHandler(ResponseStatusException.class)
        ResponseEntity<DomainError> business(ResponseStatusException exception) {
            return ResponseEntity.status(exception.getStatusCode()).body(new DomainError("DOMAIN_CONFLICT", "도메인 변환기"));
        }

        record DomainError(String code, String message) {}
    }

    @RestController
    static class TestController {
        @GetMapping("/test/business")
        String business() {
            throw new BusinessException(HttpStatus.CONFLICT, "INVENTORY_ITEM_IN_USE", "레시피에 쓰는 품목이에요");
        }

        @GetMapping("/test/status")
        String status() {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 있어요");
        }
    }

    /** 도메인 변환기를 먼저 등록해도 공용 변환기가 @Order 로 맨 앞에 선다 */
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new TestController())
            .setControllerAdvice(new DomainStyleHandler(), new GlobalExceptionHandler())
            .build();

    @Test
    void 도메인_변환기가_걸린_컨트롤러에서도_BusinessException_의_코드가_유지된다() throws Exception {
        mvc.perform(get("/test/business"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVENTORY_ITEM_IN_USE"))   // 변환기의 DOMAIN_CONFLICT 가 아니다
                .andExpect(jsonPath("$.message").value("레시피에 쓰는 품목이에요"));
    }

    @Test
    void BusinessException_이_아닌_예외는_도메인_변환기가_그대로_처리한다() throws Exception {
        mvc.perform(get("/test/status"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DOMAIN_CONFLICT"));        // 공용 변환기가 가로채지 않는다
    }
}
