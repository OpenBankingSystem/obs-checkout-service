package ua.obs.checkout.interfaces.http;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.NoHandlerFoundException;
import ua.obs.checkout.domain.CheckoutProblem;

/** Every error is a stable code. The message of an unreadable request may quote a card number, so it is never logged. */
@RestControllerAdvice
class HttpErrors {
    private static final Logger LOG = LoggerFactory.getLogger(HttpErrors.class);
    record ErrorResponse(String code) { }

    static int status(CheckoutProblem.Kind kind) {
        return switch (kind) {
            case INVALID -> 400;
            case UNAUTHENTICATED -> 401;
            case FORBIDDEN -> 403;
            case NOT_FOUND -> 404;
            case CONFLICT -> 409;
            case UNPROCESSABLE -> 422;
            case LIMITED -> 429;
            case UNAVAILABLE -> 503;
        };
    }

    @ExceptionHandler ResponseEntity<ErrorResponse> problem(CheckoutProblem problem) {
        return ResponseEntity.status(status(problem.kind())).body(new ErrorResponse(problem.code()));
    }
    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class})
    ResponseEntity<ErrorResponse> invalid(Exception error) { return answer(400, "INVALID_REQUEST"); }
    @ExceptionHandler ResponseEntity<ErrorResponse> method(HttpRequestMethodNotSupportedException error) { return answer(405, "METHOD_NOT_ALLOWED"); }
    @ExceptionHandler ResponseEntity<ErrorResponse> media(HttpMediaTypeNotSupportedException error) { return answer(415, "UNSUPPORTED_MEDIA_TYPE"); }
    @ExceptionHandler ResponseEntity<ErrorResponse> missing(NoHandlerFoundException error) { return answer(404, "RESOURCE_NOT_FOUND"); }
    @ExceptionHandler({DataAccessException.class, CannotCreateTransactionException.class})
    ResponseEntity<ErrorResponse> store(Exception error) {
        LOG.error("Checkout store failed: {}", error.getClass().getName());
        return answer(503, "STORE_UNAVAILABLE");
    }
    @ExceptionHandler ResponseEntity<ErrorResponse> unexpected(Exception error) {
        LOG.error("Checkout request failed: {}", error.getClass().getName());
        return answer(500, "INTERNAL_ERROR");
    }
    private static ResponseEntity<ErrorResponse> answer(int status, String code) { return ResponseEntity.status(status).body(new ErrorResponse(code)); }
}
