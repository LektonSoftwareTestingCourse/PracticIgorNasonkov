package com.processing.transactionlogger.exception;

import com.processing.transactionlogger.controller.TransactionController;
import com.processing.transactionlogger.service.TransactionService;
import org.junit.jupiter.api.Test;
import org.springframework.core.MethodParameter;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.FieldError;
import org.springframework.validation.ObjectError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class GlobalExceptionHandlerTest {
    @Test
    void invertedDateRangeReturnsObjectValidationMessageThroughMvc() throws Exception {
        var service = mock(TransactionService.class);
        var mvc = MockMvcBuilders.standaloneSetup(new TransactionController(service))
                .setControllerAdvice(new GlobalExceptionHandler()).build();

        mvc.perform(get("/api/transactions/search")
                        .param("dateFrom", "2026-12-02").param("dateTo", "2026-12-01"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.serviceName").value("transaction-logger"))
                .andExpect(jsonPath("$.message").value(containsString("dateFrom must not be after dateTo")));

        verifyNoInteractions(service);
    }

    @Test
    void validationIncludesBothFieldAndObjectLevelErrors() throws Exception {
        var binding = new BeanPropertyBindingResult(new Object(), "filter");
        binding.addError(new FieldError("filter", "limit", "must be positive"));
        binding.addError(new ObjectError("filter", "dateFrom must not be after dateTo"));
        var parameter = new MethodParameter(getClass().getDeclaredMethod("accept", Object.class), 0);
        var exception = new MethodArgumentNotValidException(parameter, binding);

        var response = new GlobalExceptionHandler().handleValidation(exception);

        assertThat(response.getStatusCode().value()).isEqualTo(400);
        assertThat(response.getBody().message()).contains("limit: must be positive", "dateFrom must not be after dateTo");
    }

    private void accept(Object filter) {
    }
}
