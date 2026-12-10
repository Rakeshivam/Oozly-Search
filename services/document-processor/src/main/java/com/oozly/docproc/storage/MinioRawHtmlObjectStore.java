package com.oozly.docproc.storage;

import com.oozly.docproc.DocProcProperties;
import io.minio.BucketExistsArgs;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.StatObjectArgs;
import io.minio.errors.ErrorResponseException;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.zip.GZIPOutputStream;

@Component
public class MinioRawHtmlObjectStore implements RawHtmlObjectStore {

    private final MinioClient minioClient;
    private final String bucket;
    private volatile boolean bucketVerified = false;

    public MinioRawHtmlObjectStore(MinioClient minioClient, DocProcProperties properties) {
        this.minioClient = minioClient;
        this.bucket = properties.rawBucket();
    }

    @Override
    public String storeRawHtml(
            int shardId,
            String docId,
            String rawHtmlSha256,
            String canonicalUrl,
            String pipelineVersion,
            String rawHtml
    ) {
        ensureBucket();
        String objectKey = "pages/" + shardId + "/" + docId + "/" + rawHtmlSha256 + ".html.gz";
        String uri = "s3://" + bucket + "/" + objectKey;

        if (exists(objectKey)) {
            return uri;
        }

        byte[] compressed = gzip(rawHtml == null ? "" : rawHtml);
        try (ByteArrayInputStream in = new ByteArrayInputStream(compressed)) {
            minioClient.putObject(PutObjectArgs.builder()
                    .bucket(bucket)
                    .object(objectKey)
                    .stream(in, compressed.length, -1)
                    .contentType("application/gzip")
                    .userMetadata(Map.of(
                            "pipeline-version", pipelineVersion,
                            "raw-sha256", rawHtmlSha256,
                            "canonical-url", canonicalUrl != null ? canonicalUrl : ""
                    ))
                    .build());
            return uri;
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to store raw HTML object in MinIO at " + uri, ex);
        }
    }

    private void ensureBucket() {
        if (bucketVerified) {
            return;
        }
        synchronized (this) {
            if (bucketVerified) {
                return;
            }
            try {
                boolean exists = minioClient.bucketExists(BucketExistsArgs.builder().bucket(bucket).build());
                if (!exists) {
                    minioClient.makeBucket(MakeBucketArgs.builder().bucket(bucket).build());
                }
                bucketVerified = true;
            } catch (Exception ex) {
                throw new IllegalStateException("Failed to verify/create MinIO bucket " + bucket, ex);
            }
        }
    }

    private boolean exists(String objectKey) {
        try {
            minioClient.statObject(StatObjectArgs.builder().bucket(bucket).object(objectKey).build());
            return true;
        } catch (ErrorResponseException ex) {
            if ("NoSuchKey".equals(ex.errorResponse().code())) {
                return false;
            }
            throw new IllegalStateException("Error checking MinIO object " + objectKey, ex);
        } catch (Exception ex) {
            throw new IllegalStateException("Error checking MinIO object " + objectKey, ex);
        }
    }

    private static byte[] gzip(String content) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(out)) {
            gz.write(content.getBytes(StandardCharsets.UTF_8));
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to gzip raw HTML", ex);
        }
        return out.toByteArray();
    }
}
