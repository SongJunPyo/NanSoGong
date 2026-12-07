package com.nansogong;

import com.nansogong.common.GlobalExceptionHandler;
import com.nansogong.controller.ExpenseController;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.doReturn;

@ExtendWith(OutputCaptureExtension.class)
class ExpenseExceptionHandlerTest {
    @Test
    void unexpectedErrorLogsLocationWithoutExceptionMessage(CapturedOutput output) throws Exception {
        Exception exception = new IllegalStateException("sensitive-bank-row-do-not-log");
        exception.setStackTrace(new StackTraceElement[]{
                new StackTraceElement("com.nansogong.service.ExpenseService", "update", "ExpenseService.java", 123)
        });
        var request = new MockHttpServletRequest();
        var handler = mock(HandlerMethod.class);
        doReturn(ExpenseController.class).when(handler).getBeanType();
        request.setAttribute(HandlerMapping.BEST_MATCHING_HANDLER_ATTRIBUTE, handler);
        var response = new GlobalExceptionHandler.Legacy().handle(exception, request);

        assertThat(response.getStatusCode().value()).isEqualTo(500);
        assertThat(((com.nansogong.dto.ErrorResponse) response.getBody()).code()).isEqualTo("EXPENSE_INTERNAL_ERROR");
        assertThat(output.getOut()).contains("IllegalStateException", "ExpenseService.update(ExpenseService.java:123)")
                .doesNotContain(exception.getMessage());
        assertThat(((com.nansogong.dto.ErrorResponse) response.getBody()).message()).doesNotContain(exception.getMessage());
    }
}
