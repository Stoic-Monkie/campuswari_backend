package io.github.stoicmonkie.campuswari.exception;

import org.springframework.http.HttpStatus;

import java.time.Duration;

/** 429: carries how long the client should wait; the handler turns it into a {@code Retry-After} header. */
public class TooManyRequestsException extends ApiException {

    private final Duration retryAfter;

    public TooManyRequestsException(Duration retryAfter) {
        super(HttpStatus.TOO_MANY_REQUESTS, ErrorCode.RATE_LIMITED, "Too many requests. Please try again later.");
        this.retryAfter = retryAfter;
    }

    public Duration getRetryAfter() {
        return retryAfter;
    }
}
