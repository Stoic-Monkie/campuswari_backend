package io.github.stoicmonkie.campuswari.media;

import java.time.Duration;
import java.util.Map;
import java.util.Optional;

/**
 * The few things the application needs from object storage, so the rest of the code never sees an SDK and
 * tests can swap in {@link InMemoryObjectStorage}.
 *
 * <p>Two areas, two buckets: raw uploads land in {@link Area#INCOMING}, which is <b>private</b> (nobody can
 * read it by URL); only validated, re-encoded images are written to {@link Area#PUBLIC}.
 */
interface ObjectStorage {

    enum Area {
        INCOMING,
        PUBLIC
    }

    /** A URL the client may {@code PUT} the file to, plus the headers it must send exactly as given. */
    record PresignedUpload(String url, Map<String, String> headers) {
    }

    record StoredObject(long size, String contentType) {
    }

    /** Thrown when an object is bigger than the caller allowed. */
    class ObjectTooLargeException extends RuntimeException {
        ObjectTooLargeException() {
            super("object exceeds the allowed size");
        }
    }

    /** Thrown for any storage failure other than "not found". The message never contains credentials. */
    class StorageException extends RuntimeException {
        StorageException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** A one-shot upload URL into {@link Area#INCOMING}. The signature pins the content type and length. */
    PresignedUpload presignUpload(String key, String contentType, long contentLength, Duration ttl);

    Optional<StoredObject> head(Area area, String key);

    /** The whole object, or {@link ObjectTooLargeException} if it is larger than {@code maxBytes}. Never reads more than {@code maxBytes + 1}. */
    byte[] read(Area area, String key, long maxBytes);

    void put(Area area, String key, String contentType, byte[] bytes);

    /** Deleting something that is not there is not an error. */
    void delete(Area area, String key);
}
