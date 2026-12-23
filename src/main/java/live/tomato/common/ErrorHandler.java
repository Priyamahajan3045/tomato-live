package live.tomato.common;

import java.util.List;
import java.util.Map;

import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/** Every error has the same shape: {"error": {"code", "message", "details"}}. */
@RestControllerAdvice
public class ErrorHandler extends ResponseEntityExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(ErrorHandler.class);

    @ExceptionHandler(ApiException.class)
    public ResponseEntity<Object> onApiException(ApiException e) {
        return ResponseEntity.status(e.getStatus()).contentType(MediaType.APPLICATION_JSON)
                .body(body(e.getCode(), e.getMessage(), List.of()));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Object> onUnexpected(Exception e, HttpServletResponse response) {
        if (response.isCommitted()) {
            return null; // a live tracking client went away: there is nobody left to answer
        }
        log.error("Unexpected error", e);
        return ResponseEntity.status(500).contentType(MediaType.APPLICATION_JSON)
                .body(body("INTERNAL_ERROR", "Something went wrong", List.of()));
    }

    /** All standard Spring errors (bad JSON, wrong method, unknown URL...) pass through here. */
    @Override
    protected ResponseEntity<Object> handleExceptionInternal(
            Exception ex, Object ignored, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        if (ex instanceof MethodArgumentNotValidException invalid) {
            List<String> details = invalid.getBindingResult().getFieldErrors().stream()
                    .map(f -> f.getField() + ": " + f.getDefaultMessage())
                    .toList();
            return ResponseEntity.status(400).headers(headers).contentType(MediaType.APPLICATION_JSON)
                    .body(body("VALIDATION_ERROR", "Request is not valid", details));
        }
        HttpStatus known = HttpStatus.resolve(status.value());
        String code = known == null ? "ERROR" : known.name();
        String message = known == null ? "Request failed" : known.getReasonPhrase();
        return ResponseEntity.status(status.value()).headers(headers).contentType(MediaType.APPLICATION_JSON)
                .body(body(code, message, List.of()));
    }

    private static Map<String, Object> body(String code, String message, List<String> details) {
        return Map.of("error", Map.of("code", code, "message", message, "details", details));
    }
}
