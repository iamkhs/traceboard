package io.github.iamkhs.traceboard.web;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Highest-precedence advice scoped exclusively to {@link TraceboardController}
 * so host {@code @RestControllerAdvice} catch-all handlers cannot mask Traceboard status codes.
 */
@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice(assignableTypes = TraceboardController.class)
public class TraceboardExceptionHandler {

    @ExceptionHandler(TraceboardApiException.class)
    public ResponseEntity<Map<String, Object>> handleApiException(TraceboardApiException ex) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", ex.getStatus().value());
        body.put("error", ex.getMessage());
        return ResponseEntity.status(ex.getStatus()).body(body);
    }
}
