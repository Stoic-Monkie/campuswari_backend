package io.github.stoicmonkie.campuswari.media;

import io.github.stoicmonkie.campuswari.exception.BadRequestException;
import io.github.stoicmonkie.campuswari.exception.EmailNotVerifiedException;
import io.github.stoicmonkie.campuswari.exception.ErrorCode;
import io.github.stoicmonkie.campuswari.exception.NotFoundException;
import io.github.stoicmonkie.campuswari.media.ObjectStorage.Area;
import io.github.stoicmonkie.campuswari.media.UploadRepository.Upload;
import io.github.stoicmonkie.campuswari.user.User;
import io.github.stoicmonkie.campuswari.user.UserService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Asking for an upload slot, and finishing an upload.
 *
 * <p>Not {@code @Transactional}: it does network I/O to storage, and a database transaction must not be held open
 * across that. Each repository call is its own short transaction (or joins the test's).
 *
 * <p>Nothing the client typed is ever part of an object key: keys are random. The client's file is never served;
 * only the re-encoded copy is.
 */
@Service
public class UploadService {

    private static final Logger log = LoggerFactory.getLogger(UploadService.class);
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Map<String, String> ALLOWED_TYPES = Map.of("image/jpeg", "jpg", "image/png", "png");

    public record Ticket(UUID uploadId, String method, String uploadUrl, Map<String, String> headers, Instant expiresAt) {
    }

    public record State(UUID id, UploadStatus status, UploadPurpose purpose, String url, Integer width, Integer height) {
    }

    private final UploadRepository uploads;
    private final ObjectStorage storage;
    private final MediaProperties props;
    private final UserService users;
    private final Clock clock;

    UploadService(UploadRepository uploads, ObjectStorage storage, MediaProperties props, UserService users,
                  Clock clock) {
        this.uploads = uploads;
        this.storage = storage;
        this.props = props;
        this.users = users;
        this.clock = clock;
    }

    public Ticket requestUpload(UUID userId, String rawPurpose, String contentType, long size) {
        User user = users.getActiveUser(userId);
        if (!user.isEmailVerified()) {
            throw new EmailNotVerifiedException();
        }
        UploadPurpose purpose = parsePurpose(rawPurpose);
        if (contentType == null || !ALLOWED_TYPES.containsKey(contentType)) {
            throw new BadRequestException(ErrorCode.VALIDATION_FAILED, "contentType must be image/jpeg or image/png.");
        }
        if (size < 1 || size > props.maxImageSize().toBytes()) {
            throw new BadRequestException(ErrorCode.VALIDATION_FAILED,
                    "size must be between 1 and " + props.maxImageSize().toBytes() + " bytes.");
        }

        String incomingKey = "in/" + randomToken();
        Instant now = clock.instant();
        ObjectStorage.PresignedUpload presigned = storage.presignUpload(incomingKey, contentType, size, props.uploadUrlTtl());
        Upload upload = uploads.insert(userId, purpose, contentType, size, incomingKey, now.plus(props.uploadWindow()));
        return new Ticket(upload.id(), "PUT", presigned.url(), presigned.headers(), now.plus(props.uploadUrlTtl()));
    }

    public State complete(UUID userId, UUID uploadId) {
        Upload upload = uploads.findById(uploadId)
                .filter(u -> u.ownerId().equals(userId))
                .orElseThrow(() -> new NotFoundException("Upload not found."));

        switch (upload.status()) {
            case READY, ATTACHED -> {
                return toState(upload);
            }
            case REJECTED -> throw new BadRequestException(ErrorCode.VALIDATION_FAILED, "This upload was rejected.");
            case PENDING -> {
                // continue below
            }
        }

        if (!clock.instant().isBefore(upload.expiresAt())) {
            discardIncoming(upload);
            uploads.markRejected(upload.id());
            throw new BadRequestException(ErrorCode.VALIDATION_FAILED, "This upload expired. Ask for a new one.");
        }

        long max = props.maxImageSize().toBytes();
        Optional<ObjectStorage.StoredObject> head = safeHead(upload);
        if (head.isEmpty()) {
            // Not uploaded yet (or not finished). The slot stays PENDING so the client can retry.
            throw new BadRequestException(ErrorCode.VALIDATION_FAILED, "The file has not been uploaded yet.");
        }
        if (head.get().size() > max || head.get().size() < 1) {
            throw reject(upload, "The file is too large.");
        }

        byte[] raw;
        try {
            raw = storage.read(Area.INCOMING, upload.incomingKey(), max);
        } catch (ObjectStorage.ObjectTooLargeException e) {
            throw reject(upload, "The file is too large.");
        } catch (ObjectStorage.StorageException e) {
            log.warn("upload_read_failed uploadId={}", upload.id());
            throw new BadRequestException(ErrorCode.VALIDATION_FAILED, "The file could not be read. Try again.");
        }

        ImageProcessor.Processed image;
        try {
            image = ImageProcessor.process(raw, upload.declaredContentType(), props.maxPixels(), props.maxOutputDimension());
        } catch (ImageRejectedException e) {
            throw reject(upload, e.getMessage());
        }

        String publicKey = "img/" + randomToken() + "." + image.extension();
        storage.put(Area.PUBLIC, publicKey, image.contentType(), image.bytes());

        boolean won = uploads.markReady(upload.id(), publicKey, image.width(), image.height(), image.bytes().length);
        if (!won) {
            // Another request finished this upload first. Remove our extra copy and report the real state.
            storage.delete(Area.PUBLIC, publicKey);
            return uploads.findById(upload.id()).map(this::toState)
                    .orElseThrow(() -> new NotFoundException("Upload not found."));
        }
        discardIncoming(upload);
        return new State(upload.id(), UploadStatus.READY, upload.purpose(), props.publicBaseUrl() + "/" + publicKey,
                image.width(), image.height());
    }

    // ---- helpers ----

    private BadRequestException reject(Upload upload, String message) {
        uploads.markRejected(upload.id());
        discardIncoming(upload);
        return new BadRequestException(ErrorCode.VALIDATION_FAILED, message);
    }

    private Optional<ObjectStorage.StoredObject> safeHead(Upload upload) {
        try {
            return storage.head(Area.INCOMING, upload.incomingKey());
        } catch (ObjectStorage.StorageException e) {
            log.warn("upload_head_failed uploadId={}", upload.id());
            throw new BadRequestException(ErrorCode.VALIDATION_FAILED, "The file could not be checked. Try again.");
        }
    }

    private void discardIncoming(Upload upload) {
        try {
            storage.delete(Area.INCOMING, upload.incomingKey());
        } catch (RuntimeException e) {
            // Best effort: the cleanup job of Patch 11 removes leftovers.
            log.warn("upload_incoming_delete_failed uploadId={}", upload.id());
        }
    }

    private State toState(Upload u) {
        String url = u.publicKey() == null ? null : props.publicBaseUrl() + "/" + u.publicKey();
        return new State(u.id(), u.status(), u.purpose(), url, u.width(), u.height());
    }

    private static UploadPurpose parsePurpose(String raw) {
        try {
            return UploadPurpose.valueOf(raw == null ? "" : raw.strip().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new BadRequestException(ErrorCode.VALIDATION_FAILED, "purpose must be POST_IMAGE or AVATAR.");
        }
    }

    private static String randomToken() {
        byte[] bytes = new byte[24];
        RANDOM.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }
}
