package io.github.stoicmonkie.campuswari.exception;

import org.springframework.http.HttpStatus;

/** 400: the request is syntactically or semantically unacceptable. */
public class BadRequestException extends ApiException {

    public BadRequestException(String clientSafeDetail) {
        this(ErrorCode.BAD_REQUEST, clientSafeDetail);
    }

    public BadRequestException(ErrorCode code, String clientSafeDetail) {
        super(HttpStatus.BAD_REQUEST, code, clientSafeDetail);
    }
}
