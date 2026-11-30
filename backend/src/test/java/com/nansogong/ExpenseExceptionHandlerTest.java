package com.nansogong;

import com.nansogong.controller.ExpenseExceptionHandler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import static org.assertj.core.api.Assertions.assertThat;

@ExtendWith(OutputCaptureExtension.class)
class ExpenseExceptionHandlerTest {
    @Test
    void unexpectedErrorLogsLocationWithoutExceptionMessage(CapturedOutput output) {
        Exception exception = new IllegalStateException("sensitive-bank-row-do-not-log");
        exception.setStackTrace(new StackTraceElement[]{
                new StackTraceElement("com.nansogong.service.ExpenseService", "update", "ExpenseService.java", 123)
        });
        var response = new ExpenseExceptionHandler().unexpected(exception);

        assertThat(response.getStatusCode().value()).isEqualTo(500);
        assertThat(response.getBody().code()).isEqualTo("EXPENSE_INTERNAL_ERROR");
        assertThat(output.getOut()).contains("IllegalStateException", "ExpenseService.update(ExpenseService.java:123)")
                .doesNotContain(exception.getMessage());
        assertThat(response.getBody().message()).doesNotContain(exception.getMessage());
    }
}
