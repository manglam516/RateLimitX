package com.ratelimitx.common;

import java.io.IOException;

import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.*;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.http.converter.HttpMessageNotReadableException;
import tools.jackson.databind.ObjectMapper;

@RestControllerAdvice
public class ApiErrors {
    private final ObjectMapper mapper;

    public ApiErrors(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    public void write(HttpServletResponse response, HttpStatus status) throws IOException {
        write(response, status, "Bearer");
    }

    public void write(HttpServletResponse response, HttpStatus status, String scheme) throws IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        if (status == HttpStatus.UNAUTHORIZED) response.setHeader(HttpHeaders.WWW_AUTHENTICATE, scheme);
        mapper.writeValue(response.getOutputStream(), problem(status));
    }

    private void challengeIfUnauthorized(HttpServletResponse response, HttpStatus status) {
        if (status == HttpStatus.UNAUTHORIZED) {
            response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
        }
    }

    @ExceptionHandler(Exception.class)
    ProblemDetail handle(Exception error, HttpServletResponse servletResponse) {
        HttpStatus status = switch (error) {
            case AuthenticationServiceException ignored -> HttpStatus.INTERNAL_SERVER_ERROR;
            case AuthenticationException ignored -> HttpStatus.UNAUTHORIZED;
            case AccessDeniedException ignored -> HttpStatus.FORBIDDEN;
            case HttpMessageNotReadableException ignored -> HttpStatus.BAD_REQUEST;
            case MethodArgumentTypeMismatchException ignored -> HttpStatus.BAD_REQUEST;
            case ErrorResponse response -> HttpStatus.valueOf(response.getStatusCode().value());
            default -> HttpStatus.INTERNAL_SERVER_ERROR;
        };
        challengeIfUnauthorized(servletResponse, status);
        return problem(status);
    }

    private ProblemDetail problem(HttpStatus status) {
        String detail = switch (status) {
            case BAD_REQUEST -> "Invalid request.";
            case CONFLICT -> "Resource already exists.";
            case UNAUTHORIZED -> "Authentication failed.";
            case FORBIDDEN -> "Insufficient permissions.";
            default -> status.getReasonPhrase();
        };
        return ProblemDetail.forStatusAndDetail(status, detail);
    }
}
