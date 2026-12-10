package com.oozly.infra.minio;

import io.minio.BucketExistsArgs;
import io.minio.GetObjectArgs;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.StatObjectArgs;
import io.minio.errors.ErrorResponseException;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * Idempotent MinIO object storage helper for immutable segment files and shard manifests.
 */
public final class MinioObjectHelper {

    private final MinioClient minioClient;
    private final String bucket;
    private volatile boolean bucketEnsured = false;

    public MinioObjectHelper(MinioClient minioClient, String bucket) {
        this.minioClient = minioClient;
        this.bucket = bucket;
    }

    public void ensureBucket() {
        if (bucketEnsured) {
            return;
        }
        synchronized (this) {
            if (bucketEnsured) {
                return;
            }
            try {
                boolean exists = minioClient.bucketExists(BucketExistsArgs.builder().bucket(bucket).build());
                if (!exists) {
                    minioClient.makeBucket(MakeBucketArgs.builder().bucket(bucket).build());
                }
                bucketEnsured = true;
            } catch (Exception ex) {
                throw new IllegalStateException("Failed to verify/create MinIO bucket " + bucket, ex);
            }
        }
    }

    public void uploadFileIdempotently(String objectKey, Path localFile) {
        ensureBucket();
        if (exists(objectKey)) {
            return;
        }
        try {
            long size = Files.size(localFile);
            try (InputStream in = Files.newInputStream(localFile)) {
                minioClient.putObject(PutObjectArgs.builder()
                        .bucket(bucket)
                        .object(objectKey)
                        .stream(in, size, -1)
                        .contentType("application/octet-stream")
                        .build());
            }
        } catch (Exception ex) {
            throw new IllegalStateException("Failed uploading " + objectKey + " to MinIO bucket " + bucket, ex);
        }
    }

    public void putUtf8String(String objectKey, String content, String contentType) {
        ensureBucket();
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        try (ByteArrayInputStream in = new ByteArrayInputStream(bytes)) {
            minioClient.putObject(PutObjectArgs.builder()
                    .bucket(bucket)
                    .object(objectKey)
                    .stream(in, bytes.length, -1)
                    .contentType(contentType)
                    .build());
        } catch (Exception ex) {
            throw new IllegalStateException("Failed writing object " + objectKey + " to MinIO bucket " + bucket, ex);
        }
    }

    public String getUtf8String(String objectKey) {
        try (InputStream in = minioClient.getObject(
                GetObjectArgs.builder().bucket(bucket).object(objectKey).build())) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed reading object " + objectKey + " from MinIO bucket " + bucket, ex);
        }
    }

    public void downloadFile(String objectKey, Path targetFile) {
        try {
            Files.createDirectories(targetFile.getParent());
            Path tmp = targetFile.resolveSibling(targetFile.getFileName() + ".tmp");
            try (InputStream in = minioClient.getObject(
                    GetObjectArgs.builder().bucket(bucket).object(objectKey).build())) {
                Files.copy(in, tmp, StandardCopyOption.REPLACE_EXISTING);
            }
            Files.move(tmp, targetFile, StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed downloading " + objectKey + " from MinIO bucket " + bucket, ex);
        }
    }

    public boolean exists(String objectKey) {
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

    public String bucket() {
        return bucket;
    }
}
