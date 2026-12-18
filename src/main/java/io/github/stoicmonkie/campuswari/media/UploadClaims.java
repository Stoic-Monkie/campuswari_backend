package io.github.stoicmonkie.campuswari.media;

import io.github.stoicmonkie.campuswari.exception.BadRequestException;
import io.github.stoicmonkie.campuswari.exception.ErrorCode;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * Lets a post or a profile use an upload, once. Kept separate from {@link UploadService} so the post and user
 * services can depend on it without a circular dependency.
 *
 * <p>Joins the caller's transaction: if saving the post fails afterwards, the claim rolls back and the upload can
 * be used again.
 */
@Service
public class UploadClaims {

    private final UploadRepository uploads;
    private final MediaProperties props;

    UploadClaims(UploadRepository uploads, MediaProperties props) {
        this.uploads = uploads;
        this.props = props;
    }

    /**
     * @return the public URL of the image, or null when {@code uploadId} is null
     * @throws BadRequestException (same message for every failure) if the upload does not exist, is not yours, is
     *                             not finished, was already used, or is meant for something else, so the answer
     *                             reveals nothing about other people's uploads
     */
    @Transactional
    public String claim(UUID ownerId, UUID uploadId, UploadPurpose purpose) {
        if (uploadId == null) {
            return null;
        }
        String key = uploads.claim(uploadId, ownerId, purpose).orElseThrow(() ->
                new BadRequestException(ErrorCode.VALIDATION_FAILED, "The image upload is not valid or was already used."));
        return props.publicBaseUrl() + "/" + key;
    }
}
