package io.github.stoicmonkie.campuswari.exception;

import org.springframework.http.HttpStatus;

/**
 * 403 with its own code so clients can offer "resend verification email". Only ever thrown after
 * the correct password was presented, so it reveals nothing to someone guessing.
 */
public class EmailNotVerifiedException extends ApiException {

    public EmailNotVerifiedException() {
        super(HttpStatus.FORBIDDEN, ErrorCode.EMAIL_NOT_VERIFIED,
                "Verify your email address to sign in. You can request a new verification link.");
    }
}
