package com.instanceguard.problemapi.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;

/**
 * Writes RFC 9457 problem responses from outside Spring MVC (security entry points/access-denied
 * handlers). MVC errors use the same {@link ProblemFactory} through {@code ApiExceptionHandler}.
 */
@Component
public class SecurityProblemWriter {

    private final ProblemFactory problemFactory;
    private final JsonMapper jsonMapper;

    public SecurityProblemWriter(ProblemFactory problemFactory, JsonMapper jsonMapper) {
        this.problemFactory = problemFactory;
        this.jsonMapper = jsonMapper;
    }

    public void write(HttpServletRequest request,
                      HttpServletResponse response,
                      int status,
                      String code,
                      String title,
                      String detail) throws IOException {
        ProblemDetail problem = problemFactory.create(HttpStatus.valueOf(status), code, title, detail,
                URI.create(request.getRequestURI()));
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        if (status == HttpStatus.UNAUTHORIZED.value()) {
            response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
        }
        response.getOutputStream().write(jsonMapper.writeValueAsBytes(problem));
        response.flushBuffer();
    }
}
