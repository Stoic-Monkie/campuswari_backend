package io.github.stoicmonkie.campuswari.exception;

import org.springframework.http.HttpStatus;

/** 409: the request conflicts with current state (for example a unique constraint). */
public class ConflictException extends ApiException {

    public ConflictException(String clientSafeDetail) {
        super(HttpStatus.CONFLICT, ErrorCode.CONFLICT, clientSafeDetail);
    }
}
