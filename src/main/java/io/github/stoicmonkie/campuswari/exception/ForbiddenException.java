package io.github.stoicmonkie.campuswari.exception;

import org.springframework.http.HttpStatus;

/** 403: authenticated, but not allowed to do this. */
public class ForbiddenException extends ApiException {

    public ForbiddenException(String clientSafeDetail) {
        super(HttpStatus.FORBIDDEN, ErrorCode.FORBIDDEN, clientSafeDetail);
    }
}
