package org.moera.search.data;

public record PostingForClassification(
    String nodeName, String postingId, String documentId, String revisionId, long classificationVersion, long createdAt
) {
}
