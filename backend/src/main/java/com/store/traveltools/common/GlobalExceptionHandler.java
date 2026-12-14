package com.store.traveltools.common;

import java.sql.SQLException;
import java.time.Instant;
import java.util.List;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

import com.store.traveltools.common.dto.ErrorResponse;
import com.store.traveltools.common.dto.FieldErrorDetail;
import com.store.traveltools.common.exception.ConflictException;
import com.store.traveltools.common.exception.FieldValidationException;
import com.store.traveltools.common.exception.NotFoundException;
import com.store.traveltools.media.InvalidImageException;

@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    // PostgreSQL's SQL state for a unique constraint violation.
    private static final String UNIQUE_VIOLATION = "23505";

    @ExceptionHandler(NotFoundException.class)
    public ResponseEntity<Object> handleNotFound(NotFoundException ex) {
        ErrorResponse body = new ErrorResponse(
                Instant.now(), HttpStatus.NOT_FOUND.value(), "NOT_FOUND", ex.getMessage(), List.of());
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(body);
    }

    @ExceptionHandler(ConflictException.class)
    public ResponseEntity<Object> handleConflict(ConflictException ex) {
        ErrorResponse body = new ErrorResponse(
                Instant.now(), HttpStatus.CONFLICT.value(), "CONFLICT", ex.getMessage(), List.of());
        return ResponseEntity.status(HttpStatus.CONFLICT).body(body);
    }

    // A check only the service can make (e.g. a wrong current password), reported in the same shape as a
    // Bean Validation failure so a form can show it next to its field.
    @ExceptionHandler(FieldValidationException.class)
    public ResponseEntity<Object> handleFieldValidation(FieldValidationException ex) {
        ErrorResponse body = new ErrorResponse(
                Instant.now(), HttpStatus.BAD_REQUEST.value(), "VALIDATION_ERROR", "Validation failed.",
                List.of(new FieldErrorDetail(ex.getField(), ex.getMessage())));
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(body);
    }

    // An upload that isn't an acceptable image. The message says what is wrong (size, format, damage) and contains
    // nothing but the limits.
    @ExceptionHandler(InvalidImageException.class)
    public ResponseEntity<Object> handleInvalidImage(InvalidImageException ex) {
        HttpStatus status = switch (ex.getProblem()) {
            case TOO_LARGE -> HttpStatus.CONTENT_TOO_LARGE;
            case UNSUPPORTED_TYPE -> HttpStatus.UNSUPPORTED_MEDIA_TYPE;
            case EMPTY, DIMENSIONS_TOO_LARGE, CORRUPT -> HttpStatus.BAD_REQUEST;
        };
        String code = switch (ex.getProblem()) {
            case TOO_LARGE -> "IMAGE_TOO_LARGE";
            case UNSUPPORTED_TYPE -> "UNSUPPORTED_IMAGE_TYPE";
            case EMPTY, DIMENSIONS_TOO_LARGE, CORRUPT -> "INVALID_IMAGE";
        };
        ErrorResponse body = new ErrorResponse(Instant.now(), status.value(), code, ex.getMessage(), List.of());
        return ResponseEntity.status(status).body(body);
    }

    // A unique constraint rejected a write that the service's own "already exists?" check let through: two
    // requests used the same unique value at the same moment. That is a conflict (409). Any other integrity
    // violation - a CHECK, foreign key or NOT NULL constraint - means the service let invalid data through,
    // which is a bug, not something the client can resolve, so it is handled like any unexpected error (500).
    // Either way the message stays generic: the exception's own text contains database details (constraint
    // names, values) that must not leak.
    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<Object> handleDataIntegrityViolation(DataIntegrityViolationException ex) {
        if (!isUniqueViolation(ex)) {
            return handleUnexpected(ex);
        }
        log.debug("Unique constraint violation", ex);
        ErrorResponse body = new ErrorResponse(
                Instant.now(), HttpStatus.CONFLICT.value(), "CONFLICT",
                "The request conflicts with existing data.", List.of());
        return ResponseEntity.status(HttpStatus.CONFLICT).body(body);
    }

    // Spring's JPA translation reports every constraint violation as a plain DataIntegrityViolationException;
    // the SQL state of the underlying SQLException (23505 = unique_violation) tells them apart.
    private static boolean isUniqueViolation(Throwable ex) {
        for (Throwable cause = ex; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sqlException && UNIQUE_VIOLATION.equals(sqlException.getSQLState())) {
                return true;
            }
        }
        return false;
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Object> handleUnexpected(Exception ex) {
        log.error("Unhandled exception while processing request", ex);
        ErrorResponse body = new ErrorResponse(
                Instant.now(), HttpStatus.INTERNAL_SERVER_ERROR.value(), "INTERNAL_ERROR",
                "An unexpected error occurred.", List.of());
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(body);
    }

    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(
            MethodArgumentNotValidException ex, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        List<FieldErrorDetail> fieldErrors = ex.getBindingResult().getFieldErrors().stream()
                .map(fieldError -> new FieldErrorDetail(fieldError.getField(), fieldError.getDefaultMessage()))
                .toList();
        ErrorResponse body = new ErrorResponse(
                Instant.now(), status.value(), "VALIDATION_ERROR", "Validation failed.", fieldErrors);
        return super.handleExceptionInternal(ex, body, headers, status, request);
    }

    // The servlet's multipart limit (spring.servlet.multipart.max-file-size) rejected the upload before it was
    // read: the same answer as ImageValidator's own size check.
    @Override
    protected ResponseEntity<Object> handleMaxUploadSizeExceededException(
            MaxUploadSizeExceededException ex, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        ErrorResponse body = new ErrorResponse(Instant.now(), HttpStatus.CONTENT_TOO_LARGE.value(), "IMAGE_TOO_LARGE",
                "The file is larger than 5 MB.", List.of());
        return super.handleExceptionInternal(ex, body, headers, HttpStatus.CONTENT_TOO_LARGE, request);
    }

    @Override
    protected ResponseEntity<Object> handleExceptionInternal(
            Exception ex, @Nullable Object body, HttpHeaders headers, HttpStatusCode statusCode, WebRequest request) {
        ErrorResponse errorResponse = new ErrorResponse(
                Instant.now(), statusCode.value(), "REQUEST_ERROR", "The request could not be processed.", List.of());
        return super.handleExceptionInternal(ex, errorResponse, headers, statusCode, request);
    }
}
