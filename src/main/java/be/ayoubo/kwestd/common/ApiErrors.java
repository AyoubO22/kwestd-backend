package be.ayoubo.kwestd.common;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/** Every error leaves as an RFC 9457 problem document. */
@RestControllerAdvice
class ApiErrors extends ResponseEntityExceptionHandler {

    @ExceptionHandler
    ResponseEntity<ProblemDetail> api(ApiException e) {
        return ResponseEntity.of(ProblemDetail.forStatusAndDetail(e.status(), e.getMessage())).build();
    }

    // The database constraints are the last line of defence; their text stays in the logs.
    @ExceptionHandler
    ResponseEntity<ProblemDetail> integrity(DataIntegrityViolationException e) {
        logger.warn("Constraint violation", e);
        return ResponseEntity.of(ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, "conflicts with existing data")).build();
    }
}
