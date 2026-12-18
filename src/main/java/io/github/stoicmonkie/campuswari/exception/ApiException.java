package io.github.stoicmonkie.campuswari.exception;

import org.springframework.http.HttpStatus;

/**
 * Base class for expected, client-caused failures.
 *
 * <p><b>The message is sent to the client.</b> Never put user input, SQL, internal ids you do not
 * want exposed, or "which part was wrong" hints (for example "no such user") in it.
 *
 * <p>Stack traces are disabled: these are normal control flow, and filling them in is wasted work
 * (and an easy way for an attacker to burn CPU).
 */
public abstract class ApiException extends RuntimeException {

    private final HttpStatus status;
    private final ErrorCode code;

    protected ApiException(HttpStatus status, ErrorCode code, String clientSafeDetail) {
        super(clientSafeDetail, null, false, false);
        this.status = status;
        this.code = code;
    }

    public HttpStatus getStatus() {
        return status;
    }

    public ErrorCode getCode() {
        return code;
    }
}
