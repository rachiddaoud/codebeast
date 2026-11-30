package com.bank.cardenrichment.exception;

import com.bank.cardenrichment.p7m.P7mException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.client.RestClientException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/** Validation errors and unreadable .p7m files come out as 400 problem details, Tapix failures as 502. */
@Slf4j
@RestControllerAdvice
public class ApiExceptionHandler extends ResponseEntityExceptionHandler {

    @ExceptionHandler({RestClientException.class, TapixException.class})
    ProblemDetail tapixFailure(RuntimeException e) {
        log.error("Tapix call failed", e);
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY, "Tapix enrichment failed");
    }

    @ExceptionHandler(P7mException.class)
    ProblemDetail p7mFailure(P7mException e) {
        log.warn("Cannot open .p7m: {}", e.getMessage());
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
    }
}
