package io.github.stoicmonkie.campuswari.media;

import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.core.sync.ResponseTransformer;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.PresignedPutObjectRequest;
import software.amazon.awssdk.services.s3.presigner.model.PutObjectPresignRequest;

import java.net.URI;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Object storage over the S3 API: Cloudflare R2 or AWS S3 (R2 needs endpoint {@code https://<account>.r2.cloudflarestorage.com}
 * and region {@code auto}). Path-style addressing, so no per-bucket DNS name is needed.
 *
 * <p>The presigned URL signs the content type and content length, so the storage service itself refuses an
 * upload whose type or length differs from what the slot was issued for. The server still re-checks everything
 * after the upload; the signature is the first fence, not the only one.
 *
 * <p><b>Not covered by automated tests</b> (they use {@link InMemoryObjectStorage}): try it once against a real
 * bucket with the smoke test in the Patch 10 log.
 */
final class S3ObjectStorage implements ObjectStorage, AutoCloseable {

    private static final String PUBLIC_CACHE_CONTROL = "public, max-age=31536000, immutable";

    private final S3Client client;
    private final S3Presigner presigner;
    private final String incomingBucket;
    private final String publicBucket;

    private S3ObjectStorage(S3Client client, S3Presigner presigner, String incomingBucket, String publicBucket) {
        this.client = client;
        this.presigner = presigner;
        this.incomingBucket = incomingBucket;
        this.publicBucket = publicBucket;
    }

    static S3ObjectStorage create(MediaProperties.S3 s3) {
        var credentials = StaticCredentialsProvider.create(AwsBasicCredentials.create(s3.accessKeyId(), s3.secretAccessKey()));
        URI endpoint = URI.create(s3.endpoint());
        Region region = Region.of(s3.region());
        S3Configuration pathStyle = S3Configuration.builder().pathStyleAccessEnabled(true).build();

        S3Client client = S3Client.builder()
                .endpointOverride(endpoint).region(region)
                .credentialsProvider(credentials).serviceConfiguration(pathStyle)
                .build();
        S3Presigner presigner = S3Presigner.builder()
                .endpointOverride(endpoint).region(region)
                .credentialsProvider(credentials).serviceConfiguration(pathStyle)
                .build();
        return new S3ObjectStorage(client, presigner, s3.incomingBucket(), s3.publicBucket());
    }

    private String bucket(Area area) {
        return area == Area.INCOMING ? incomingBucket : publicBucket;
    }

    @Override
    public PresignedUpload presignUpload(String key, String contentType, long contentLength, Duration ttl) {
        try {
            PutObjectRequest put = PutObjectRequest.builder()
                    .bucket(incomingBucket).key(key)
                    .contentType(contentType).contentLength(contentLength)
                    .build();
            PresignedPutObjectRequest presigned = presigner.presignPutObject(PutObjectPresignRequest.builder()
                    .signatureDuration(ttl).putObjectRequest(put).build());
            Map<String, String> headers = new LinkedHashMap<>();
            presigned.signedHeaders().forEach((name, values) -> {
                if (!name.equalsIgnoreCase("host")) {   // the HTTP client sets Host itself
                    headers.put(name, String.join(",", values));
                }
            });
            return new PresignedUpload(presigned.url().toString(), headers);
        } catch (RuntimeException e) {
            throw new StorageException("could not create an upload URL", e);
        }
    }

    @Override
    public Optional<StoredObject> head(Area area, String key) {
        try {
            HeadObjectResponse response = client.headObject(r -> r.bucket(bucket(area)).key(key));
            return Optional.of(new StoredObject(response.contentLength(), response.contentType()));
        } catch (S3Exception e) {
            if (e.statusCode() == 404) {
                return Optional.empty();
            }
            throw new StorageException("could not read object metadata", e);
        } catch (RuntimeException e) {
            throw new StorageException("could not read object metadata", e);
        }
    }

    @Override
    public byte[] read(Area area, String key, long maxBytes) {
        try {
            // Ask for one byte more than allowed: if we get it, the object is too big, and we never download the rest.
            byte[] bytes = client.getObject(r -> r.bucket(bucket(area)).key(key).range("bytes=0-" + maxBytes),
                    ResponseTransformer.toBytes()).asByteArray();
            if (bytes.length > maxBytes) {
                throw new ObjectTooLargeException();
            }
            return bytes;
        } catch (ObjectTooLargeException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new StorageException("could not read object", e);
        }
    }

    @Override
    public void put(Area area, String key, String contentType, byte[] bytes) {
        try {
            client.putObject(r -> {
                r.bucket(bucket(area)).key(key).contentType(contentType);
                if (area == Area.PUBLIC) {
                    r.cacheControl(PUBLIC_CACHE_CONTROL);
                }
            }, RequestBody.fromBytes(bytes));
        } catch (RuntimeException e) {
            throw new StorageException("could not store object", e);
        }
    }

    @Override
    public void delete(Area area, String key) {
        try {
            client.deleteObject(r -> r.bucket(bucket(area)).key(key));
        } catch (RuntimeException e) {
            throw new StorageException("could not delete object", e);
        }
    }

    @Override
    public void close() {
        presigner.close();
        client.close();
    }
}
