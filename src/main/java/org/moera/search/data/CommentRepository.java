package org.moera.search.data;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import jakarta.inject.Inject;

import org.moera.lib.node.types.BodyFormat;
import org.moera.lib.node.types.CommentInfo;
import org.moera.lib.node.types.CommentOperations;
import org.moera.lib.node.types.body.Body;
import org.moera.lib.node.types.principal.Principal;
import org.moera.search.api.model.SearchRepliedToUtil;
import org.moera.search.util.BodyUtil;
import org.neo4j.driver.Values;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Component
public class CommentRepository {

    @Inject
    private Database database;

    @Inject
    private ObjectMapper objectMapper;

    public boolean exists(String nodeName, String postingId, String commentId) {
        return database.tx().run(
            """
            RETURN EXISTS {
                MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})
                  <-[:UNDER]-(:Comment {id: $commentId})
            } AS e
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "commentId", commentId
            )
        ).single().get("e").asBoolean();
    }

    public void createComment(String nodeName, String postingId, String commentId) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(p:Posting {id: $postingId})
            MERGE (p)<-[:UNDER]-(c:Comment:Entry {id: $commentId})
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "commentId", commentId
            )
        );
    }

    public void assignCommentOwner(String nodeName, String postingId, String commentId, String ownerName) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})
                  <-[:UNDER]-(c:Comment {id: $commentId}),
                  (o:MoeraNode {name: $ownerName})
            MERGE (o)<-[:OWNER]-(c)
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "commentId", commentId,
                "ownerName", ownerName
            )
        );
    }

    public void assignCommentRepliedTo(String nodeName, String postingId, String commentId, String repliedToId) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(p:Posting {id: $postingId})
                  <-[:UNDER]-(c:Comment {id: $commentId}),
                  (p)<-[:UNDER]-(rt:Comment {id: $repliedToId})
            MERGE (c)-[:REPLIED_TO]->(rt)
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "commentId", commentId,
                "repliedToId", repliedToId
            )
        );
    }

    public void fillComment(String nodeName, String postingId, String commentId, CommentInfo info) {
        String repliedTo = info.getRepliedTo() != null
            ? objectMapper.writeValueAsString(SearchRepliedToUtil.build(info.getRepliedTo()))
            : null;
        Body bodyPreview = info.getBodyPreview() != null && !info.getBodyPreview().getEncoded().equals(Body.EMPTY)
            ? info.getBodyPreview()
            : info.getBody();
        String bodyPreviewEncoded = bodyPreview != null ? bodyPreview.getEncoded() : "";
        var counts = BodyUtil.countBodyMedia(info.getBody(), info.getMedia());

        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})
                  <-[:UNDER]-(c:Comment {id: $commentId})
            SET c.revisionId = $revisionId,
                c.ownerFullName = $ownerFullName,
                c.ownerSourceUri = $ownerSourceUri,
                c.heading = $heading,
                c.repliedTo = $repliedTo,
                c.bodyPreview = $bodyPreview,
                c.body = $body,
                c.bodyFormat = $bodyFormat,
                c.imageCount = $imageCount,
                c.attachmentCount = $attachmentCount,
                c.videoPresent = $videoPresent,
                c.createdAt = $createdAt,
                c.editedAt = $editedAt,
                c.viewPrincipal = $viewPrincipal,
                c.scan = true,
                c.scannedAt = $now
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "commentId", commentId,
                "revisionId", info.getRevisionId(),
                "ownerFullName", info.getOwnerFullName(),
                "ownerSourceUri", info.getOwnerSourceUri(),
                "heading", info.getHeading(),
                "repliedTo", repliedTo,
                "bodyPreview", bodyPreviewEncoded,
                "body", info.getBody().getEncoded(),
                "bodyFormat", BodyFormat.toValue(info.getBodyFormat()),
                "imageCount", counts.imageCount(),
                "attachmentCount", counts.attachmentCount(),
                "videoPresent", counts.videoPresent(),
                "createdAt", info.getCreatedAt(),
                "editedAt", info.getEditedAt(),
                "viewPrincipal", CommentOperations.getView(info.getOperations(), Principal.PUBLIC).getValue(),
                "now", Instant.now().toEpochMilli()
            )
        );
    }

    public void fillMissingBody(String nodeName, CommentInfo info) {
        // Lock the comment before checking the revision, as a regular update may have already supplied the body.
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})
                  <-[:UNDER]-(c:Comment {id: $commentId})
            SET c._bodyLock = true
            REMOVE c._bodyLock
            WITH c
            WHERE c.revisionId = $revisionId AND c.body IS NULL
            SET c.body = $body, c.bodyFormat = $bodyFormat
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", info.getPostingId(),
                "commentId", info.getId(),
                "revisionId", info.getRevisionId(),
                "body", info.getBody().getEncoded(),
                "bodyFormat", BodyFormat.toValue(info.getBodyFormat())
            )
        );
    }

    public void setHeading(String nodeName, String postingId, String commentId, String heading) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})
                  <-[:UNDER]-(c:Comment {id: $commentId})
            SET c.heading = $heading
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "commentId", commentId,
                "heading", heading
            )
        );
    }

    public void addAvatar(String nodeName, String postingId, String commentId, String mediaFileId, String shape) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})
                  <-[:UNDER]-(c:Comment {id: $commentId}),
                  (mf:MediaFile {id: $mediaFileId})
            CREATE (c)-[:AVATAR {shape: $shape}]->(mf)
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "commentId", commentId,
                "mediaFileId", mediaFileId,
                "shape", shape
            )
        );
    }

    public void removeAvatar(String nodeName, String postingId, String commentId) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})
                  <-[:UNDER]-(:Comment {id: $commentId})-[a:AVATAR]->()
            DELETE a
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "commentId", commentId
            )
        );
    }

    public EntryRevision getRevision(String nodeName, String postingId, String commentId) {
        var r = database.tx().run(
            """
            OPTIONAL MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})
                           <-[:UNDER]-(c:Comment {id: $commentId})
            RETURN c.revisionId AS revisionId, c.viewPrincipal AS viewPrincipal, c.body IS NOT NULL AS bodyPresent
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "commentId", commentId
            )
        ).single();

        return new EntryRevision(
            r.get("revisionId").asString(null),
            r.get("viewPrincipal").asString(Principal.PUBLIC.getValue()),
            r.get("bodyPresent").asBoolean(),
            null
        );
    }

    public String getDocumentId(String nodeName, String postingId, String commentId) {
        return database.tx().run(
            """
            OPTIONAL MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})
                           <-[:UNDER]-(c:Comment {id: $commentId})
            RETURN c.documentId AS id
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "commentId", commentId
            )
        ).single().get("id").asString(null);
    }

    public void setDocumentId(String nodeName, String postingId, String commentId, String documentId) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})
                  <-[:UNDER]-(c:Comment {id: $commentId})
            SET c.documentId = $documentId
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "commentId", commentId,
                "documentId", documentId
            )
        );
    }

    public void setLanguage(String nodeName, String postingId, String commentId, String language) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})
                  <-[:UNDER]-(c:Comment {id: $commentId})
            SET c.language = $language
            REMOVE c:PendingLanguage
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "commentId", commentId,
                "language", language
            )
        );
    }

    public List<String> getAllDocumentIds(String nodeName, String postingId) {
        return database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})<-[:UNDER]-(c:Comment)
            RETURN c.documentId AS id
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId
            )
        ).list(r -> r.get("id").asString(null));
    }

    public void sheriffMark(String sheriffName, String nodeName, String postingId, String commentId) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})
                  <-[:UNDER]-(c:Comment {id: $commentId})
            WHERE c.sheriffMarks IS NULL OR NOT ($sheriffName IN c.sheriffMarks)
            SET c.sheriffMarks = CASE
                WHEN c.sheriffMarks IS NULL THEN [$sheriffName]
                ELSE c.sheriffMarks + [$sheriffName]
            END
            """,
            Values.parameters(
                "sheriffName", sheriffName,
                "nodeName", nodeName,
                "postingId", postingId,
                "commentId", commentId
            )
        );
    }

    public void sheriffUnmark(String sheriffName, String nodeName, String postingId, String commentId) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})
                  <-[:UNDER]-(c:Comment {id: $commentId})
            WHERE c.sheriffMarks IS NOT NULL AND $sheriffName IN c.sheriffMarks
            SET c.sheriffMarks = [mark IN c.sheriffMarks WHERE mark <> $sheriffName]
            """,
            Values.parameters(
                "sheriffName", sheriffName,
                "nodeName", nodeName,
                "postingId", postingId,
                "commentId", commentId
            )
        );
    }

    public void addMediaPreview(
        String nodeName, String postingId, String commentId, String mediaNodeName, String mediaId, String mediaFileId
    ) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})
                  <-[:UNDER]-(c:Comment {id: $commentId}),
                  (mf:MediaFile {id: $mediaFileId})
            CREATE (c)-[:MEDIA_PREVIEW {mediaNodeName: $mediaNodeName, mediaId: $mediaId}]->(mf)
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "commentId", commentId,
                "mediaNodeName", Objects.equals(mediaNodeName, nodeName) ? null : mediaNodeName,
                "mediaId", mediaId,
                "mediaFileId", mediaFileId
            )
        );
    }

    public void removeMediaPreview(String nodeName, String postingId, String commentId) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})
                  <-[:UNDER]-(:Comment {id: $commentId})-[mp:MEDIA_PREVIEW]->()
            DELETE mp
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "commentId", commentId
            )
        );
    }

    public MediaLocation getMediaPreview(String nodeName, String postingId, String commentId) {
        var result = database.tx().run(
            """
            OPTIONAL MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})
                           <-[:UNDER]-(:Comment {id: $commentId})-[mp:MEDIA_PREVIEW]->()
            RETURN coalesce(mp.mediaNodeName, $nodeName) AS mediaNodeName, mp.mediaId AS mediaId
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "commentId", commentId
            )
        ).single();

        var mediaNodeName = result.get("mediaNodeName").asString(null);
        var mediaId = result.get("mediaId").asString(null);

        return mediaId != null ? new MediaLocation(mediaNodeName, mediaId) : null;
    }

    public void updateMediaPreviewLocation(
        String nodeName, String postingId, String commentId, String remoteMediaNodeName, String remoteMediaId,
        String mediaId
    ) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})
                  <-[:UNDER]-(:Comment {id: $commentId})-[mp:MEDIA_PREVIEW]->()
            WHERE mp.mediaNodeName = $remoteMediaNodeName AND mp.mediaId = $remoteMediaId
            SET mp.mediaNodeName = null, mp.mediaId = $mediaId
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "commentId", commentId,
                "remoteMediaNodeName", remoteMediaNodeName,
                "remoteMediaId", remoteMediaId,
                "mediaId", mediaId
            )
        );
    }

    public void scanSucceeded(String nodeName, String postingId, String commentId) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})
                  <-[:UNDER]-(c:Comment {id: $commentId})
            SET c.scan = true, c.scannedAt = $now
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "commentId", commentId,
                "now", Instant.now().toEpochMilli()
            )
        );
    }

    public void scanFailed(String nodeName, String postingId, String commentId) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})
                  <-[:UNDER]-(c:Comment {id: $commentId})
            SET c.scan = false, c.scannedAt = $now
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "commentId", commentId,
                "now", Instant.now().toEpochMilli()
            )
        );
    }

    public void deleteComment(String nodeName, String postingId, String commentId) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})
                  <-[:UNDER]-(c:Comment {id: $commentId})
            OPTIONAL MATCH (c)<-[:MENTIONED_IN]-(m:Mention)
            DETACH DELETE m, c
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "commentId", commentId
            )
        );
    }

    public void deleteAllComments(String nodeName, String postingId) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})<-[:UNDER]-(c:Comment)
            OPTIONAL MATCH (c)<-[:MENTIONED_IN]-(m:Mention)
            DETACH DELETE m, c
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId
            )
        );
    }

    public boolean isReactionsScanned(String nodeName, String postingId, String commentId) {
        return database.tx().run(
            """
            OPTIONAL MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})
                           <-[:UNDER]-(c:Comment {id: $commentId})
            RETURN c.scanReactions IS NOT NULL AS scanned
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "commentId", commentId
            )
        ).single().get("scanned").asBoolean();
    }

    public void scanReactionsSucceeded(String nodeName, String postingId, String commentId) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})
                  <-[:UNDER]-(c:Comment {id: $commentId})
            SET c.scanReactions = true, c.reactionsScannedAt = $now
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "commentId", commentId,
                "now", Instant.now().toEpochMilli()
            )
        );
    }

    public void scanReactionsFailed(String nodeName, String postingId, String commentId) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})
                  <-[:UNDER]-(c:Comment {id: $commentId})
            SET c.scanReactions = false, c.reactionsScannedAt = $now
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "commentId", commentId,
                "now", Instant.now().toEpochMilli()
            )
        );
    }

}
