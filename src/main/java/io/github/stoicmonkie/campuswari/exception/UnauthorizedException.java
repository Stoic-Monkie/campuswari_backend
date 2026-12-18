package io.github.stoicmonkie.campuswari.exception;

import org.springframework.http.HttpStatus;

/** 401: not authenticated, or credentials/token are invalid. Keep the detail generic. */
public class UnauthorizedException extends ApiException {

    public UnauthorizedException(String clientSafeDetail) {
        super(HttpStatus.UNAUTHORIZED, ErrorCode.UNAUTHORIZED, clientSafeDetail);
    }
}
