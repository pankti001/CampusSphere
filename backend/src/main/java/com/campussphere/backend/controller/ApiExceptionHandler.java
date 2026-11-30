package com.campussphere.backend.controller;

import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.RecoverableDataAccessException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import com.campussphere.backend.security.ApiError;

@RestControllerAdvice
class ApiExceptionHandler {
    @ExceptionHandler(ApiError.Failure.class)
    ResponseEntity<ApiError.Body> applicationError(ApiError.Failure failure) {
        return response(failure.error());
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class,
            MethodArgumentTypeMismatchException.class, org.springframework.validation.BindException.class})
    ResponseEntity<ApiError.Body> invalidRequest() {
        return response(ApiError.INVALID_REQUEST);
    }

    @ExceptionHandler({MissingServletRequestParameterException.class, MissingServletRequestPartException.class})
    ResponseEntity<ApiError.Body> missingInput() {
        return response(ApiError.INVALID_REQUEST);
    }

    @ExceptionHandler({MaxUploadSizeExceededException.class, MultipartException.class})
    ResponseEntity<ApiError.Body> invalidUpload() {
        return response(ApiError.MATERIAL_FILE_INVALID);
    }

    /** A database rule refused the write (for example a duplicate or a record still in use): 409, not a raw 500. */
    @ExceptionHandler(org.springframework.dao.DataIntegrityViolationException.class)
    ResponseEntity<ApiError.Body> dataConflict() {
        return response(ApiError.DATA_CONFLICT);
    }

    @ExceptionHandler({TransientDataAccessException.class, DataAccessResourceFailureException.class,
            RecoverableDataAccessException.class, CannotCreateTransactionException.class})
    ResponseEntity<ApiError.Body> databaseUnavailable() {
        return response(ApiError.DATABASE_UNAVAILABLE);
    }

    /**
     * Errors are always JSON, stated explicitly, so a request that asked for a live stream (the tutor's answers) still
     * gets the real error (for example 404 or 400) instead of a 500 because JSON wasn't in its Accept header.
     */
    private ResponseEntity<ApiError.Body> response(ApiError error) {
        var response = ResponseEntity.status(error.status()).contentType(org.springframework.http.MediaType.APPLICATION_JSON);
        if (error == ApiError.INVALID_AUTHENTICATION) {
            response.header("WWW-Authenticate", "Bearer");
        }
        return response.body(error.body());
    }
}
