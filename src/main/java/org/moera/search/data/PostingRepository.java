package org.moera.search.data;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import jakarta.inject.Inject;

import org.moera.lib.node.types.PostingInfo;
import org.moera.lib.node.types.PostingOperations;
import org.moera.lib.node.types.RecommendedPostingInfo;
import org.moera.lib.node.types.body.Body;
import org.moera.lib.node.types.principal.Principal;
import org.moera.search.api.model.AvatarImageUtil;
import org.moera.search.util.BodyUtil;
import org.springframework.stereotype.Component;
import org.springframework.util.ObjectUtils;

@Component
public class PostingRepository {

    private static final String RETURN_RECOMMENDATIONS =
        """
        MATCH (p)-[:OWNER]->(o:MoeraNode)
        WHERE
            (n.badRecommendation IS NULL OR NOT n.badRecommendation)
            AND p.advertising IS NOT NULL AND p.advertising < 0.95
            AND (
                $sheriffName IS NULL
                OR
                    (n.sheriffMarks IS NULL OR NOT ($sheriffName IN n.sheriffMarks))
                    AND (o.ownerSheriffMarks IS NULL OR NOT ($sheriffName IN o.ownerSheriffMarks))
                    AND (p.sheriffMarks IS NULL OR NOT ($sheriffName IN p.sheriffMarks))
            )
        LIMIT $limit
        OPTIONAL MATCH (o)-[a:AVATAR]->(mf:MediaFile)
        RETURN
            n.name AS nodeName,
            p.id AS postingId,
            o AS owner,
            mf AS avatar,
            a.shape AS avatarShape,
            p.heading AS heading,
            COUNT {(p)<-[:REACTS_TO]-(:Reaction {negative: false})} AS totalReactions,
            COUNT {
                (p)<-[:REACTS_TO]-(r:Reaction WHERE r.negative = false AND r.createdAt > $yesterday)
            } AS dayReactions,
            COUNT {(p)<-[:UNDER]-(:Comment)} AS totalComments,
            COUNT {(p)<-[:UNDER]-(c:Comment WHERE c.createdAt > $yesterday)} AS dayComments
        """;

    @Inject
    private Database database;

    public boolean exists(String nodeName, String postingId) {
        return database.tx().run(
            """
            RETURN EXISTS {
                MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})
            } AS e
            """,
            Map.of(
                "nodeName", nodeName,
                "postingId", postingId
            )
        ).single().get("e").asBoolean();
    }

    public void createPosting(String nodeName, String postingId) {
        database.tx().run(
            """
            MATCH (n:MoeraNode {name: $nodeName})
            MERGE (n)<-[:SOURCE]-(p:Posting:Entry {id: $postingId})
                ON CREATE
                    SET p.classificationVersion = 0
            """,
            Map.of(
                "nodeName", nodeName,
                "postingId", postingId
            )
        );
    }

    public void deletePosting(String nodeName, String postingId) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(p:Posting {id: $postingId})
            OPTIONAL MATCH (p)<-[:MENTIONED_IN|REFERRED_IN|REFERS]-(link:Mention|Reference)
            DETACH DELETE link, p
            """,
            Map.of(
                "nodeName", nodeName,
                "postingId", postingId
            )
        );
    }

    public void assignPostingOwner(String nodeName, String postingId, String ownerName) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(p:Posting {id: $postingId}),
                  (o:MoeraNode {name: $ownerName})
            MERGE (o)<-[:OWNER]-(p)
            """,
            Map.of(
                "nodeName", nodeName,
                "postingId", postingId,
                "ownerName", ownerName
            )
        );
    }

    public void fillPosting(String nodeName, String postingId, PostingInfo info) {
        var args = new HashMap<String, Object>();
        args.put("nodeName", nodeName);
        args.put("postingId", postingId);
        args.put("revisionId", info.getRevisionId());
        args.put("ownerFullName", info.getOwnerFullName());
        args.put("ownerSourceUri", info.getOwnerSourceUri());
        args.put("heading", info.getHeading());
        var bodyPreview = new Body();
        if (info.getBodyPreview() != null && !info.getBodyPreview().getEncoded().equals(Body.EMPTY)) {
            bodyPreview.setText(info.getBodyPreview().getText());
            bodyPreview.setSubject(info.getBodyPreview().getSubject());
            if (ObjectUtils.isEmpty(bodyPreview.getSubject())) {
                bodyPreview.setSubject(info.getBody().getSubject());
            }
        } else {
            bodyPreview.setText(info.getBody().getText());
            bodyPreview.setSubject(info.getBody().getSubject());
        }
        args.put("bodyPreview", bodyPreview.getEncoded());
        var counts = BodyUtil.countBodyMedia(info.getBody(), info.getMedia());
        args.put("imageCount", counts.imageCount());
        args.put("attachmentCount", counts.attachmentCount());
        args.put("videoPresent", counts.videoPresent());
        args.put("createdAt", info.getCreatedAt());
        args.put("editedAt", info.getEditedAt());
        args.put("viewPrincipal", PostingOperations.getView(info.getOperations(), Principal.PUBLIC).getValue());
        args.put("now", Instant.now().toEpochMilli());

        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(p:Posting {id: $postingId})
            SET p.revisionId = $revisionId,
                p.ownerFullName = $ownerFullName,
                p.ownerSourceUri = $ownerSourceUri,
                p.heading = $heading,
                p.bodyPreview = $bodyPreview,
                p.imageCount = $imageCount,
                p.attachmentCount = $attachmentCount,
                p.videoPresent = $videoPresent,
                p.createdAt = $createdAt,
                p.editedAt = $editedAt,
                p.viewPrincipal = $viewPrincipal,
                p.scan = true,
                p.scannedAt = $now,
                p.classificationVersion = coalesce(p.classificationVersion, 0) + 1,
                p.classifiedAt = null,
                p.advertising = null
            """,
            args
        );
    }

    public void setHeading(String nodeName, String postingId, String heading) {
        var args = new HashMap<String, Object>();
        args.put("nodeName", nodeName);
        args.put("postingId", postingId);
        args.put("heading", heading);

        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(p:Posting {id: $postingId})
            SET p.heading = $heading
            """,
            args
        );
        resetClassification(nodeName, postingId);
    }

    public void addAvatar(String nodeName, String postingId, String mediaFileId, String shape) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(p:Posting {id: $postingId}),
                  (mf:MediaFile {id: $mediaFileId})
            CREATE (p)-[:AVATAR {shape: $shape}]->(mf)
            """,
            Map.of(
                "nodeName", nodeName,
                "postingId", postingId,
                "mediaFileId", mediaFileId,
                "shape", shape
            )
        );
    }

    public void removeAvatar(String nodeName, String postingId) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})-[a:AVATAR]->()
            DELETE a
            """,
            Map.of(
                "nodeName", nodeName,
                "postingId", postingId
            )
        );
    }

    public EntryRevision getRevision(String nodeName, String postingId) {
        var r = database.tx().run(
            """
            OPTIONAL MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(p:Posting {id: $postingId})
            RETURN p.revisionId AS revisionId, p.viewPrincipal AS viewPrincipal
            """,
            Map.of(
                "nodeName", nodeName,
                "postingId", postingId
            )
        ).single();

        return new EntryRevision(
            r.get("revisionId").asString(null),
            r.get("viewPrincipal").asString(Principal.PUBLIC.getValue())
        );
    }

    public String getDocumentId(String nodeName, String postingId) {
        return database.tx().run(
            """
            OPTIONAL MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(p:Posting {id: $postingId})
            RETURN p.documentId AS id
            """,
            Map.of(
                "nodeName", nodeName,
                "postingId", postingId
            )
        ).single().get("id").asString(null);
    }

    public void setDocumentId(String nodeName, String postingId, String documentId) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(p:Posting {id: $postingId})
            SET p.documentId = $documentId
            """,
            Map.of(
                "nodeName", nodeName,
                "postingId", postingId,
                "documentId", documentId
            )
        );
    }

    public void sheriffMark(String sheriffName, String nodeName, String postingId) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(p:Posting {id: $postingId})
            WHERE p.sheriffMarks IS NULL OR NOT ($sheriffName IN p.sheriffMarks)
            SET p.sheriffMarks = CASE
                WHEN p.sheriffMarks IS NULL THEN [$sheriffName]
                ELSE p.sheriffMarks + [$sheriffName]
            END
            """,
            Map.of(
                "sheriffName", sheriffName,
                "nodeName", nodeName,
                "postingId", postingId
            )
        );
    }

    public void sheriffUnmark(String sheriffName, String nodeName, String postingId) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(p:Posting {id: $postingId})
            WHERE p.sheriffMarks IS NOT NULL AND $sheriffName IN p.sheriffMarks
            SET p.sheriffMarks = [mark IN p.sheriffMarks WHERE mark <> $sheriffName]
            """,
            Map.of(
                "sheriffName", sheriffName,
                "nodeName", nodeName,
                "postingId", postingId
            )
        );
    }

    public void addMediaPreview(
        String nodeName, String postingId, String mediaNodeName, String mediaId, String mediaFileId
    ) {
        var args = new HashMap<String, Object>();
        args.put("nodeName", nodeName);
        args.put("postingId", postingId);
        args.put("mediaNodeName", Objects.equals(mediaNodeName, nodeName) ? null : mediaNodeName);
        args.put("mediaId", mediaId);
        args.put("mediaFileId", mediaFileId);

        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(p:Posting {id: $postingId}),
                  (mf:MediaFile {id: $mediaFileId})
            CREATE (p)-[:MEDIA_PREVIEW {mediaNodeName: $mediaNodeName, mediaId: $mediaId}]->(mf)
            """,
            args
        );
    }

    public void removeMediaPreview(String nodeName, String postingId) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})-[mp:MEDIA_PREVIEW]->()
            DELETE mp
            """,
            Map.of(
                "nodeName", nodeName,
                "postingId", postingId
            )
        );
    }

    public MediaLocation getMediaPreview(String nodeName, String postingId) {
        var result = database.tx().run(
            """
            OPTIONAL MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})-[mp:MEDIA_PREVIEW]->()
            RETURN coalesce(mp.mediaNodeName, $nodeName) AS mediaNodeName, mp.mediaId AS mediaId
            """,
            Map.of(
                "nodeName", nodeName,
                "postingId", postingId
            )
        ).single();

        var mediaNodeName = result.get("mediaNodeName").asString(null);
        var mediaId = result.get("mediaId").asString(null);

        return mediaId != null ? new MediaLocation(mediaNodeName, mediaId) : null;
    }

    public void updateMediaPreviewLocation(
        String nodeName, String postingId, String remoteMediaNodeName, String remoteMediaId, String mediaId
    ) {
        var args = new HashMap<String, Object>();
        args.put("nodeName", nodeName);
        args.put("postingId", postingId);
        args.put("remoteMediaNodeName", remoteMediaNodeName);
        args.put("remoteMediaId", remoteMediaId);
        args.put("mediaId", mediaId);

        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})-[mp:MEDIA_PREVIEW]->()
            WHERE mp.mediaNodeName = $remoteMediaNodeName AND mp.mediaId = $remoteMediaId
            SET mp.mediaNodeName = null, mp.mediaId = $mediaId
            """,
            args
        );
    }

    public void scanSucceeded(String nodeName, String postingId) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(p:Posting {id: $postingId})
            SET p.scan = true, p.scannedAt = $now
            """,
            Map.of(
                "nodeName", nodeName,
                "postingId", postingId,
                "now", Instant.now().toEpochMilli()
            )
        );
    }

    public void scanFailed(String nodeName, String postingId) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(p:Posting {id: $postingId})
            SET p.scan = false, p.scannedAt = $now
            """,
            Map.of(
                "nodeName", nodeName,
                "postingId", postingId,
                "now", Instant.now().toEpochMilli()
            )
        );
    }

    public boolean isCommentsScanned(String nodeName, String postingId) {
        return database.tx().run(
            """
            OPTIONAL MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(p:Posting {id: $postingId})
            RETURN p.scanComments IS NOT NULL AS scanned
            """,
            Map.of(
                "nodeName", nodeName,
                "postingId", postingId
            )
        ).single().get("scanned").asBoolean();
    }

    public void scanCommentsSucceeded(String nodeName, String postingId) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(p:Posting {id: $postingId})
            SET p.scanComments = true, p.commentsScannedAt = $now
            """,
            Map.of(
                "nodeName", nodeName,
                "postingId", postingId,
                "now", Instant.now().toEpochMilli()
            )
        );
    }

    public void scanCommentsFailed(String nodeName, String postingId) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(p:Posting {id: $postingId})
            SET p.scanComments = false, p.commentsScannedAt = $now
            """,
            Map.of(
                "nodeName", nodeName,
                "postingId", postingId,
                "now", Instant.now().toEpochMilli()
            )
        );
    }

    public boolean isReactionsScanned(String nodeName, String postingId) {
        return database.tx().run(
            """
            OPTIONAL MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(p:Posting {id: $postingId})
            RETURN p.scanReactions IS NOT NULL AS scanned
            """,
            Map.of(
                "nodeName", nodeName,
                "postingId", postingId
            )
        ).single().get("scanned").asBoolean();
    }

    public void scanReactionsSucceeded(String nodeName, String postingId) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(p:Posting {id: $postingId})
            SET p.scanReactions = true, p.reactionsScannedAt = $now
            """,
            Map.of(
                "nodeName", nodeName,
                "postingId", postingId,
                "now", Instant.now().toEpochMilli()
            )
        );
    }

    public void scanReactionsFailed(String nodeName, String postingId) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(p:Posting {id: $postingId})
            SET p.scanReactions = false, p.reactionsScannedAt = $now
            """,
            Map.of(
                "nodeName", nodeName,
                "postingId", postingId,
                "now", Instant.now().toEpochMilli()
            )
        );
    }

    public boolean isNoviceOrReturned(String nodeName) {
        var list = database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(p:Posting)
            ORDER BY p.createdAt DESC
            LIMIT 3
            RETURN p.createdAt AS createdAt
            """,
            Map.of("nodeName", nodeName)
        ).list();
        return list.size() < 3
            || Instant.ofEpochSecond(list.get(2).get("createdAt").asLong())
                    .isBefore(Instant.now().minus(30, ChronoUnit.DAYS));
    }

    private List<RecommendedPostingInfo> findPopularByField(String fieldName, String sheriffName, int limit) {
        var args = new HashMap<String, Object>();
        args.put("sheriffName", sheriffName);
        args.put("yesterday", Instant.now().minus(1, ChronoUnit.DAYS).getEpochSecond());
        args.put("limit", limit);

        return database.tx().run(
            """
            MATCH (p:Posting)-[:SOURCE]->(n:MoeraNode)
            ORDER BY p.%1$s DESC
            WITH p, n
            WHERE p.%1$s IS NOT NULL AND p.%1$s > 0
            """.formatted(fieldName) + RETURN_RECOMMENDATIONS,
            args
        ).list(this::buildRecommendedPosting);
    }

    public List<RecommendedPostingInfo> findPopular(String sheriffName, int limit) {
        return findPopularByField("popularity", sheriffName, limit);
    }

    public List<RecommendedPostingInfo> findReadPopular(String sheriffName, int limit) {
        return findPopularByField("readPopularity", sheriffName, limit);
    }

    public List<RecommendedPostingInfo> findCommentPopular(String sheriffName, int limit) {
        var args = new HashMap<String, Object>();
        args.put("sheriffName", sheriffName);
        args.put("yesterday", Instant.now().minus(1, ChronoUnit.DAYS).getEpochSecond());
        args.put("limit", limit);

        return database.tx().run(
            """
            MATCH (p:Posting)-[:SOURCE]->(n:MoeraNode)
            ORDER BY coalesce(p.commentFad, 0.0) DESC, p.commentPopularity DESC
            WITH p, n
            WHERE p.commentPopularity IS NOT NULL AND p.commentPopularity > 0
            """ + RETURN_RECOMMENDATIONS,
            args
        ).list(this::buildRecommendedPosting);
    }

    public List<RecommendedPostingInfo> findRecommended(
        String clientName, String feedName, String sheriffName, int limit
    ) {
        var args = new HashMap<String, Object>();
        args.put("clientName", clientName);
        args.put("sheriffName", sheriffName);
        args.put("yesterday", Instant.now().minus(1, ChronoUnit.DAYS).getEpochSecond());
        args.put("limit", limit);
        args.put("feedName", feedName);

        return database.tx().run(
            """
            MATCH (c:MoeraNode {name: $clientName})
            CALL (c) {
                MATCH (c)-[:SUBSCRIBED|FRIEND]->(fr:MoeraNode)<-[:DONE_BY]-(:Favor)-[:DONE_TO]->(p:Posting)
                RETURN p
                UNION
                MATCH (:Machine)<-[:DONE_BY]-(:Favor)-[:DONE_TO]->(p:Posting)
                RETURN p
            }
            ORDER BY p.recommendationOrder DESC
            MATCH (p)-[:SOURCE]->(n:MoeraNode)
            OPTIONAL MATCH (c)-[cn:SUBSCRIBED|BLOCKS|DONT_RECOMMEND]->(n)
            OPTIONAL MATCH (c)-[cp:WAS_RECOMMENDED|DONT_RECOMMEND {feedName: $feedName}]->(p)
            OPTIONAL MATCH (c)<-[:PUBLISHED_IN]-(pb:Publication {feedName: "timeline"})-[:CONTAINS]->(p)
            OPTIONAL MATCH (c)<-[:OWNER]-(pr:Reaction)-[:REACTS_TO]->(p)
            OPTIONAL MATCH (c)<-[:OWNER]-(pc:Comment)-[:UNDER]->(p)
            WITH p, n, cn, cp, pb, pr, pc
            WHERE cn IS NULL AND cp IS NULL AND pb IS NULL AND pr IS NULL AND pc IS NULL
            """ + RETURN_RECOMMENDATIONS,
            args
        ).list(this::buildRecommendedPosting);
    }

    public List<RecommendedPostingInfo> findRecommendedByNobody(
        String clientName, String feedName, String sheriffName, int limit
    ) {
        var args = new HashMap<String, Object>();
        args.put("clientName", clientName);
        args.put("sheriffName", sheriffName);
        args.put("yesterday", Instant.now().minus(1, ChronoUnit.DAYS).getEpochSecond());
        args.put("limit", limit);
        args.put("feedName", feedName);

        return database.tx().run(
            """
            MATCH (c:MoeraNode {name: $clientName}), (p:Posting)-[:SOURCE]->(n:MoeraNode)
            ORDER BY p.popularity IS NOT NULL DESC, p.popularity DESC, p.recommendationOrder DESC
            OPTIONAL MATCH (c)-[cn:SUBSCRIBED|BLOCKS|DONT_RECOMMEND]->(n)
            OPTIONAL MATCH (c)-[cp:WAS_RECOMMENDED|DONT_RECOMMEND {feedName: $feedName}]->(p)
            OPTIONAL MATCH (c)<-[:PUBLISHED_IN]-(pb:Publication {feedName: "timeline"})-[:CONTAINS]->(p)
            OPTIONAL MATCH (c)<-[:OWNER]-(pr:Reaction)-[:REACTS_TO]->(p)
            OPTIONAL MATCH (c)<-[:OWNER]-(pc:Comment)-[:UNDER]->(p)
            WITH p, n, cn, cp, pb, pr, pc
            WHERE cn IS NULL AND cp IS NULL AND pb IS NULL AND pr IS NULL AND pc IS NULL
            """ + RETURN_RECOMMENDATIONS,
            args
        ).list(this::buildRecommendedPosting);
    }

    /*
     * Record fields:
     *
     * String nodeName
     * String postingId
     * Node owner
     * Node avatar (optional)
     * String avatarShape (optional)
     * String heading (optional)
     * int totalReactions
     * int dayReactions
     * int totalComments
     * int dayComments
     */
    private RecommendedPostingInfo buildRecommendedPosting(org.neo4j.driver.Record r) {
        var info = new RecommendedPostingInfo();
        info.setNodeName(r.get("nodeName").asString());
        info.setPostingId(r.get("postingId").asString(null));
        var owner = r.get("owner").asNode();
        info.setOwnerName(owner.get("name").asString(null));
        info.setOwnerFullName(owner.get("fullName").asString(null));
        info.setOwnerSourceUri(owner.get("sourceUri").asString(null));
        var avatarShape = r.get("avatarShape").asString(null);
        var avatar = r.get("avatar").isNull() ? null : new MediaFile(r.get("avatar").asNode());
        if (avatar != null) {
            info.setOwnerAvatar(AvatarImageUtil.build(avatar, avatarShape));
        }
        info.setHeading(r.get("heading").asString(null));
        info.setTotalPositiveReactions(r.get("totalReactions").asInt(0));
        info.setLastDayPositiveReactions(r.get("dayReactions").asInt(0));
        info.setTotalComments(r.get("totalComments").asInt(0));
        info.setLastDayComments(r.get("dayComments").asInt(0));
        return info;
    }

    public void clearRecommendationAcceptance(String clientName, String nodeName, String postingId, String feedName) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $clientName})
                  -[a:WAS_RECOMMENDED|DONT_RECOMMEND {feedName: $feedName}]->
                  (:Posting {id: $postingId})-[:SOURCE]->(:MoeraNode {name: $nodeName})
            DELETE a
            """,
            Map.of(
                "clientName", clientName,
                "nodeName", nodeName,
                "postingId", postingId,
                "feedName", feedName
            )
        );
    }

    public void acceptRecommendation(String clientName, String nodeName, String postingId, String feedName) {
        database.tx().run(
            """
            MATCH (c:MoeraNode {name: $clientName}),
                  (p:Posting {id: $postingId})-[:SOURCE]->(:MoeraNode {name: $nodeName})
            MERGE (c)-[:WAS_RECOMMENDED {feedName: $feedName}]->(p)
            """,
            Map.of(
                "clientName", clientName,
                "nodeName", nodeName,
                "postingId", postingId,
                "feedName", feedName
            )
        );
    }

    public void rejectRecommendation(String clientName, String nodeName, String postingId, String feedName) {
        database.tx().run(
            """
            MATCH (c:MoeraNode {name: $clientName}),
                  (p:Posting {id: $postingId})-[:SOURCE]->(:MoeraNode {name: $nodeName})
            MERGE (c)-[:DONT_RECOMMEND {feedName: $feedName}]->(p)
            """,
            Map.of(
                "clientName", clientName,
                "nodeName", nodeName,
                "postingId", postingId,
                "feedName", feedName
            )
        );
    }

    public void zeroReadPopularity() {
        database.tx().run(
            """
            MATCH (p:Posting WHERE p.readPopularity IS NOT NULL AND p.readPopularity > 0)
            OPTIONAL MATCH (p)<-[:DONE_TO]-(f:Favor)-[:CAUSED_BY]->(:Publication|Reaction)
            WHERE f IS NULL
            SET p.readPopularity = 0.0
            """
        );
    }

    public void refreshReadPopularity() {
        database.tx().run(
            """
            MATCH (p:Posting)<-[:DONE_TO]-(f:Favor)-[:CAUSED_BY]->(:Publication|Reaction)
            WITH p, f.value * (1.0 - (toFloat($now - f.createdAt) / 3600000 / f.decayHours)^2) AS rest
            WITH p, sum(rest) AS popularity
            SET p.readPopularity = popularity
            """,
            Map.of("now", Instant.now().toEpochMilli())
        );
    }

    public void zeroCommentPopularity() {
        database.tx().run(
            """
            MATCH (p:Posting WHERE p.commentPopularity IS NOT NULL AND p.commentPopularity > 0)
            OPTIONAL MATCH (p)<-[:DONE_TO]-(f:Favor)-[:CAUSED_BY]->(:Comment)
            WHERE f IS NULL
            SET p.commentPopularity = 0.0, p.commentFad = 0.0
            """
        );
    }

    public void refreshCommentPopularity() {
        database.tx().run(
            """
            MATCH (p:Posting)<-[:DONE_TO]-(f:Favor)-[:CAUSED_BY]->(:Comment)
            WITH p, f, toFloat($now - f.createdAt) / 3600000 / f.decayHours AS ratio
            WITH p, f.value * (1.0 - ratio^2) AS rest, f.value * (1.0 - ratio^2 * 9) AS halfRest
            WITH p, rest, CASE WHEN halfRest > 0 THEN halfRest ELSE 0.0 END AS halfRest
            WITH p, sum(rest) AS popularity, sum(halfRest) AS fad
            SET p.commentPopularity = popularity, p.commentFad = fad
            """,
            Map.of("now", Instant.now().toEpochMilli())
        );
    }

    public void refreshPopularity() {
        database.tx().run(
            """
            MATCH (
                p:Posting
                WHERE p.readPopularity IS NOT NULL AND p.readPopularity > 0
                    OR p.commentPopularity IS NOT NULL AND p.commentPopularity > 0
            )
            SET p.popularity = coalesce(p.readPopularity, 0.0) + coalesce(p.commentPopularity, 0.0)
            """,
            Map.of("now", Instant.now().toEpochMilli())
        );
    }

    public void updateRecommendationOrder(String nodeName, String postingId) {
        database.tx().run(
            """
            MATCH (n:MoeraNode {name: $nodeName})<-[:SOURCE]-(p:Posting {id: $postingId})
            """ + RecommendationOrder.SET,
            Map.of(
                "nodeName", nodeName,
                "postingId", postingId
            )
        );
    }

    public void updateUnfavoredRecommendationOrder() {
        database.tx().run(
            """
            MATCH (p:Posting)<-[:DONE_TO]-(f:Favor)
            WHERE f.deadline < $now
            MATCH (p)-[:SOURCE]->(n:MoeraNode)
            """ + RecommendationOrder.SET,
            Map.of("now", Instant.now().toEpochMilli())
        );
    }

    public List<PostingForClassification> findUnclassified(int limit, PostingForClassification before) {
        var args = new HashMap<String, Object>();
        args.put("limit", limit);
        args.put("createdBefore", before != null ? before.createdAt() : null);
        args.put("beforeNodeName", before != null ? before.nodeName() : "");
        args.put("beforePostingId", before != null ? before.postingId() : "");

        return database.tx().run(
            """
            MATCH (p:Posting)-[:SOURCE]->(n:MoeraNode)
            WHERE p.classifiedAt IS NULL AND p.documentId IS NOT NULL AND p.revisionId IS NOT NULL
                AND p.createdAt IS NOT NULL
                AND (
                    $createdBefore IS NULL OR p.createdAt < $createdBefore
                    OR p.createdAt = $createdBefore AND (
                        n.name < $beforeNodeName OR n.name = $beforeNodeName AND p.id < $beforePostingId
                    )
                )
            ORDER BY p.createdAt DESC, n.name DESC, p.id DESC
            LIMIT $limit
            RETURN n.name AS nodeName, p.id AS postingId, p.documentId AS documentId,
                p.revisionId AS revisionId, p.classificationVersion AS classificationVersion,
                p.createdAt AS createdAt
            """,
            args
        ).list(r -> new PostingForClassification(
            r.get("nodeName").asString(),
            r.get("postingId").asString(),
            r.get("documentId").asString(),
            r.get("revisionId").asString(),
            r.get("classificationVersion").asLong(0),
            r.get("createdAt").asLong(0)
        ));
    }

    public void classify(PostingForClassification posting, double advertising, long classifiedAt) {
        // Lock the posting before checking the snapshot, so an update cannot race with the classification write.
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(p:Posting {id: $postingId})
            SET p._classificationLock = true
            REMOVE p._classificationLock
            WITH p
            WHERE p.classifiedAt IS NULL AND coalesce(p.classificationVersion, 0) = $classificationVersion
                AND p.documentId = $documentId AND p.revisionId = $revisionId
            SET p.advertising = $advertising, p.classifiedAt = $classifiedAt
            """,
            Map.of(
                "nodeName", posting.nodeName(),
                "postingId", posting.postingId(),
                "documentId", posting.documentId(),
                "revisionId", posting.revisionId(),
                "classificationVersion", posting.classificationVersion(),
                "advertising", advertising,
                "classifiedAt", classifiedAt
            )
        );
    }

    public void resetClassification(String nodeName, String postingId) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(p:Posting {id: $postingId})
            SET p.classifiedAt = null, p.advertising = null,
                p.classificationVersion = coalesce(p.classificationVersion, 0) + 1
            """,
            Map.of("nodeName", nodeName, "postingId", postingId)
        );
    }

}
