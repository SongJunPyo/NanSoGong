package com.nansogong;

import com.nansogong.controller.CouponPerformanceController;
import com.nansogong.common.GlobalExceptionHandler;
import com.nansogong.service.CouponPerformanceService;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.core.MethodParameter;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.containsString;

/** DB 장애는 예외 주입으로 검증한다. 실제 공용 DB를 중단하지 않는다. */
class CouponPerformanceErrorTest {
    private void verify(RuntimeException error,int status,String code) throws Exception {
        CouponPerformanceService service=mock(CouponPerformanceService.class);
        when(service.list(any(),any(),any(),any(),any(),anyInt(),anyInt())).thenThrow(error);
        var mvc=MockMvcBuilders.standaloneSetup(new CouponPerformanceController(service))
                .setControllerAdvice(new GlobalExceptionHandler(), new GlobalExceptionHandler.Legacy())
                .setCustomArgumentResolvers(new HandlerMethodArgumentResolver() {
                    public boolean supportsParameter(MethodParameter p){return p.getParameterType()==Jwt.class;}
                    public Object resolveArgument(MethodParameter p,ModelAndViewContainer c,NativeWebRequest r,WebDataBinderFactory f){return Jwt.withTokenValue("test").header("alg","none").subject("1").build();}
                }).build();
        mvc.perform(get("/api/stores/1/coupons?from=2026-10-01&to=2026-10-31"))
                .andExpect(status().is(status)).andExpect(jsonPath("$.code").value(code))
                .andExpect(jsonPath("$.message").isNotEmpty()).andExpect(content().string(not(containsString("private-error"))));
    }
    @Test void transactionFailure503() throws Exception {verify(new CannotCreateTransactionException("private-error"),503,"COUPON_UNAVAILABLE");}
    @Test void resourceFailure503() throws Exception {verify(new DataAccessResourceFailureException("private-error"),503,"COUPON_UNAVAILABLE");}
    @Test void transientFailure503() throws Exception {verify(new TransientDataAccessResourceException("private-error"),503,"COUPON_UNAVAILABLE");}
    @Test void programmingFailure500() throws Exception {verify(new IllegalStateException("private-error"),500,"COUPON_INTERNAL_ERROR");}
}
