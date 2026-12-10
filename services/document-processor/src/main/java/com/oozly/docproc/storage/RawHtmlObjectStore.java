package com.oozly.docproc.storage;

/**
 * Port for storing raw HTML snapshots in object storage (MinIO/S3).
 */
public interface RawHtmlObjectStore {

    String storeRawHtml(
            int shardId,
            String docId,
            String rawHtmlSha256,
            String canonicalUrl,
            String pipelineVersion,
            String rawHtml
    );
}
