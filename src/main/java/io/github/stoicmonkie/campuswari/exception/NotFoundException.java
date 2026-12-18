package io.github.stoicmonkie.campuswari.exception;

import org.springframework.http.HttpStatus;

/**
 * 404. Also use this (not 403) when the caller must not learn that a resource exists,
 * for example a blocked user's posts.
 */
public class NotFoundException extends ApiException {

    public NotFoundException(String clientSafeDetail) {
        super(HttpStatus.NOT_FOUND, ErrorCode.NOT_FOUND, clientSafeDetail);
    }
}
