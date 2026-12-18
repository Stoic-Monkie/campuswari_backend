package io.github.stoicmonkie.campuswari.media;

import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Storage inside the JVM, for tests and for starting the app without a bucket ({@code app.media.mode=memory}).
 * Everything is lost on restart, and the URL it hands out is not reachable, so a real client cannot upload to it.
 */
final class InMemoryObjectStorage implements ObjectStorage {

    private record Stored(byte[] bytes, String contentType) {
    }

    private final Map<String, Stored> incoming = new ConcurrentHashMap<>();
    private final Map<String, Stored> published = new ConcurrentHashMap<>();

    private Map<String, Stored> area(Area area) {
        return area == Area.INCOMING ? incoming : published;
    }

    @Override
    public PresignedUpload presignUpload(String key, String contentType, long contentLength, Duration ttl) {
        return new PresignedUpload("memory://incoming/" + key,
                Map.of("Content-Type", contentType, "Content-Length", Long.toString(contentLength)));
    }

    @Override
    public Optional<StoredObject> head(Area area, String key) {
        Stored stored = area(area).get(key);
        return stored == null ? Optional.empty() : Optional.of(new StoredObject(stored.bytes().length, stored.contentType()));
    }

    @Override
    public byte[] read(Area area, String key, long maxBytes) {
        Stored stored = area(area).get(key);
        if (stored == null) {
            throw new StorageException("no such object", null);
        }
        if (stored.bytes().length > maxBytes) {
            throw new ObjectTooLargeException();
        }
        return stored.bytes().clone();
    }

    @Override
    public void put(Area area, String key, String contentType, byte[] bytes) {
        area(area).put(key, new Stored(bytes.clone(), contentType));
    }

    @Override
    public void delete(Area area, String key) {
        area(area).remove(key);
    }

    /** Test helper: what a client's {@code PUT} to the presigned URL would have stored. */
    void simulateClientUpload(String incomingKey, String contentType, byte[] bytes) {
        put(Area.INCOMING, incomingKey, contentType, bytes);
    }

    /** Test helper: this storage outlives each test's rolled-back transaction, so tests start from empty. */
    void clear() {
        incoming.clear();
        published.clear();
    }

    int count(Area area) {
        return area(area).size();
    }

    boolean exists(Area area, String key) {
        return area(area).containsKey(key);
    }
}
