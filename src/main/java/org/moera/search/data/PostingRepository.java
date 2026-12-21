package org.moera.search.data;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import jakarta.inject.Inject;

import org.moera.lib.node.types.BodyFormat;
import org.moera.lib.node.types.PostingInfo;
import org.moera.lib.node.types.PostingOperations;
import org.moera.lib.node.types.RecommendedPostingInfo;
import org.moera.lib.node.types.body.Body;
import org.moera.lib.node.types.principal.Principal;
import org.moera.search.api.model.AvatarImageUtil;
import org.moera.search.util.BodyUtil;
import org.neo4j.driver.Record;
import org.neo4j.driver.Values;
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
            AND (isEmpty($languages) OR p.language IS NULL OR p.language IN $languages)
            AND (
                $sheriffName IS NULL
                OR
                    (n.sheriffMarks IS NULL OR NOT ($sheriffName IN n.sheriffMarks))
                    AND (o.ownerSheriffMarks IS NULL OR NOT ($sheriffName IN o.ownerSheriffMarks))
                    AND (p.sheriffMarks IS NULL OR NOT ($sheriffName IN p.sheriffMarks))
            )
        LIMIT $limit
        CALL (p, n) {
            MATCH (p)<-[:CONTAINS]-(pb:Publication)-[:PUBLISHED_IN]->(publisher:MoeraNode)
            WHERE publisher <> n
            RETURN count(*) AS totalPublications,
                   count(CASE WHEN pb.publishedAt > $yesterdayMillis / 1000 THEN 1 END) AS dayPublications
        }
        CALL (p, n) {
            MATCH (p)<-[:REFERS]-(r:Reference)-[:REFERRED_IN]->(referring:Posting)
            WHERE NOT (referring)-[:OWNER]->(n)
            RETURN count(*) AS totalReferences,
                   count(CASE WHEN r.createdAt > $yesterdayMillis THEN 1 END) AS dayReferences
        }
        OPTIONAL MATCH (o)-[a:AVATAR]->(mf:MediaFile)
        RETURN
            n.name AS nodeName,
            p.id AS postingId,
            o AS owner,
            mf AS avatar,
            a.shape AS avatarShape,
            p.heading AS heading,
            p.language AS language,
            COUNT {(p)<-[:REACTS_TO]-(:Reaction {negative: false})} AS totalReactions,
            COUNT {
                (p)<-[:REACTS_TO]-(r:Reaction WHERE r.negative = false AND r.createdAt > $yesterdayMillis / 1000)
            } AS dayReactions,
            COUNT {(p)<-[:UNDER]-(:Comment)} AS totalComments,
            COUNT {(p)<-[:UNDER]-(c:Comment WHERE c.createdAt > $yesterdayMillis / 1000)} AS dayComments,
            totalPublications + totalReferences AS totalSharings,
            dayPublications + dayReferences AS daySharings,
            p.recommendationBenefit AS benefit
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
            Values.parameters(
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
            Values.parameters(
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
            Values.parameters(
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
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "ownerName", ownerName
            )
        );
    }

    public void fillPosting(String nodeName, String postingId, PostingInfo info) {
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
        var counts = BodyUtil.countBodyMedia(info.getBody(), info.getMedia());
        var viewComments = PostingOperations.getViewComments(info.getOperations(), Principal.PUBLIC);

        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(p:Posting {id: $postingId})
            SET p.revisionId = $revisionId,
                p.ownerFullName = $ownerFullName,
                p.ownerSourceUri = $ownerSourceUri,
                p.heading = $heading,
                p.bodyPreview = $bodyPreview,
                p.body = $body,
                p.bodyFormat = $bodyFormat,
                p.imageCount = $imageCount,
                p.attachmentCount = $attachmentCount,
                p.videoPresent = $videoPresent,
                p.createdAt = $createdAt,
                p.editedAt = $editedAt,
                p.viewPrincipal = $viewPrincipal,
                p.viewCommentsPrincipal = $viewCommentsPrincipal,
                p.scan = true,
                p.scannedAt = $now,
                p.classificationVersion = coalesce(p.classificationVersion, 0) + 1,
                p.classifiedAt = null,
                p.advertising = null
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "revisionId", info.getRevisionId(),
                "ownerFullName", info.getOwnerFullName(),
                "ownerSourceUri", info.getOwnerSourceUri(),
                "heading", info.getHeading(),
                "bodyPreview", bodyPreview.getEncoded(),
                "body", info.getBody().getEncoded(),
                "bodyFormat", BodyFormat.toValue(info.getBodyFormat()),
                "imageCount", counts.imageCount(),
                "attachmentCount", counts.attachmentCount(),
                "videoPresent", counts.videoPresent(),
                "createdAt", info.getCreatedAt(),
                "editedAt", info.getEditedAt(),
                "viewPrincipal", PostingOperations.getView(info.getOperations(), Principal.PUBLIC).getValue(),
                "viewCommentsPrincipal", viewComments.getValue(),
                "now", Instant.now().toEpochMilli()
            )
        );
    }

    public void updateBodyAndViewComments(String nodeName, PostingInfo info) {
        // Lock the posting before checking the revision, as a regular update may have already supplied the body.
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(p:Posting {id: $postingId})
            SET p._bodyLock = true
            REMOVE p._bodyLock
            WITH p
            WHERE p.revisionId = $revisionId AND coalesce(p.viewPrincipal, 'public') = $viewPrincipal
            SET p.body = coalesce(p.body, $body),
                p.bodyFormat = coalesce(p.bodyFormat, $bodyFormat),
                p.viewCommentsPrincipal = $viewCommentsPrincipal
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", info.getId(),
                "revisionId", info.getRevisionId(),
                "viewPrincipal", PostingOperations.getView(info.getOperations(), Principal.PUBLIC).getValue(),
                "viewCommentsPrincipal",
                    PostingOperations.getViewComments(info.getOperations(), Principal.PUBLIC).getValue(),
                "body", info.getBody().getEncoded(),
                "bodyFormat", BodyFormat.toValue(info.getBodyFormat())
            )
        );
    }

    public void setHeading(String nodeName, String postingId, String heading) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(p:Posting {id: $postingId})
            SET p.heading = $heading
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "heading", heading
            )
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
            Values.parameters(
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
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId
            )
        );
    }

    public EntryRevision getRevision(String nodeName, String postingId) {
        var r = database.tx().run(
            """
            OPTIONAL MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(p:Posting {id: $postingId})
            RETURN p.revisionId AS revisionId, p.viewPrincipal AS viewPrincipal, p.body IS NOT NULL AS bodyPresent,
                   p.viewCommentsPrincipal AS viewCommentsPrincipal
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId
            )
        ).single();

        return new EntryRevision(
            r.get("revisionId").asString(null),
            r.get("viewPrincipal").asString(Principal.PUBLIC.getValue()),
            r.get("bodyPresent").asBoolean(),
            r.get("viewCommentsPrincipal").asString(null)
        );
    }

    public String getDocumentId(String nodeName, String postingId) {
        return database.tx().run(
            """
            OPTIONAL MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(p:Posting {id: $postingId})
            RETURN p.documentId AS id
            """,
            Values.parameters(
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
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "documentId", documentId
            )
        );
    }

    public void setLanguage(String nodeName, String postingId, String language) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(p:Posting {id: $postingId})
            SET p.language = $language
            REMOVE p:PendingLanguage
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "language", language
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
            Values.parameters(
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
            Values.parameters(
                "sheriffName", sheriffName,
                "nodeName", nodeName,
                "postingId", postingId
            )
        );
    }

    public void addMediaPreview(
        String nodeName, String postingId, String mediaNodeName, String mediaId, String mediaFileId
    ) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(p:Posting {id: $postingId}),
                  (mf:MediaFile {id: $mediaFileId})
            CREATE (p)-[:MEDIA_PREVIEW {mediaNodeName: $mediaNodeName, mediaId: $mediaId}]->(mf)
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "mediaNodeName", Objects.equals(mediaNodeName, nodeName) ? null : mediaNodeName,
                "mediaId", mediaId,
                "mediaFileId", mediaFileId
            )
        );
    }

    public void removeMediaPreview(String nodeName, String postingId) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})-[mp:MEDIA_PREVIEW]->()
            DELETE mp
            """,
            Values.parameters(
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
            Values.parameters(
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
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})-[mp:MEDIA_PREVIEW]->()
            WHERE mp.mediaNodeName = $remoteMediaNodeName AND mp.mediaId = $remoteMediaId
            SET mp.mediaNodeName = null, mp.mediaId = $mediaId
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "remoteMediaNodeName", remoteMediaNodeName,
                "remoteMediaId", remoteMediaId,
                "mediaId", mediaId
            )
        );
    }

    public void scanSucceeded(String nodeName, String postingId) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(p:Posting {id: $postingId})
            SET p.scan = true, p.scannedAt = $now
            """,
            Values.parameters(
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
            Values.parameters(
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
            Values.parameters(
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
            Values.parameters(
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
            Values.parameters(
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
            Values.parameters(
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
            Values.parameters(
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
            Values.parameters(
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
            Values.parameters("nodeName", nodeName)
        ).list();
        return list.size() < 3
            || Instant.ofEpochSecond(list.get(2).get("createdAt").asLong())
                    .isBefore(Instant.now().minus(30, ChronoUnit.DAYS));
    }

    private List<RecommendedPostingInfo> findPopularByField(
        String fieldName, String sheriffName, List<String> languages, int limit
    ) {
        return database.tx().run(
            """
            MATCH (p:Posting)-[:SOURCE]->(n:MoeraNode)
            ORDER BY p.%1$s DESC
            WITH p, n
            WHERE p.%1$s IS NOT NULL AND p.%1$s > 0
            """.formatted(fieldName) + RETURN_RECOMMENDATIONS,
            Values.parameters(
                "sheriffName", sheriffName,
                "languages", languages,
                "yesterdayMillis", Instant.now().minus(1, ChronoUnit.DAYS).toEpochMilli(),
                "limit", limit
            )
        ).list(this::buildRecommendedPosting);
    }

    public List<RecommendedPostingInfo> findPopular(String sheriffName, List<String> languages, int limit) {
        return findPopularByField("popularity", sheriffName, languages, limit);
    }

    public List<RecommendedPostingInfo> findReadPopular(String sheriffName, List<String> languages, int limit) {
        return findPopularByField("readPopularity", sheriffName, languages, limit);
    }

    public List<RecommendedPostingInfo> findCommentPopular(String sheriffName, List<String> languages, int limit) {
        return database.tx().run(
            """
            MATCH (p:Posting)-[:SOURCE]->(n:MoeraNode)
            ORDER BY coalesce(p.commentFad, 0.0) DESC, p.commentPopularity DESC
            WITH p, n
            WHERE p.commentPopularity IS NOT NULL AND p.commentPopularity > 0
            """ + RETURN_RECOMMENDATIONS,
            Values.parameters(
                "sheriffName", sheriffName,
                "languages", languages,
                "yesterdayMillis", Instant.now().minus(1, ChronoUnit.DAYS).toEpochMilli(),
                "limit", limit
            )
        ).list(this::buildRecommendedPosting);
    }

    public List<RecommendedPostingInfo> findRecommended(
        String clientName, String feedName, String sheriffName, List<String> languages, int limit
    ) {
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
            Values.parameters(
                "clientName", clientName,
                "sheriffName", sheriffName,
                "languages", languages,
                "yesterdayMillis", Instant.now().minus(1, ChronoUnit.DAYS).toEpochMilli(),
                "limit", limit,
                "feedName", feedName
            )
        ).list(this::buildRecommendedPosting);
    }

    public List<RecommendedPostingInfo> findRecommendedByNobody(
        String clientName, String feedName, String sheriffName, List<String> languages, int limit
    ) {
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
            Values.parameters(
                "clientName", clientName,
                "sheriffName", sheriffName,
                "languages", languages,
                "yesterdayMillis", Instant.now().minus(1, ChronoUnit.DAYS).toEpochMilli(),
                "limit", limit,
                "feedName", feedName
            )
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
     * String language (optional)
     * int totalReactions
     * int dayReactions
     * int totalComments
     * int dayComments
     * int totalSharings
     * int daySharings
     * Integer benefit (optional)
     */
    private RecommendedPostingInfo buildRecommendedPosting(Record r) {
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
        info.setLanguage(r.get("language").asString(null));
        info.setTotalPositiveReactions(r.get("totalReactions").asInt(0));
        info.setLastDayPositiveReactions(r.get("dayReactions").asInt(0));
        info.setTotalComments(r.get("totalComments").asInt(0));
        info.setLastDayComments(r.get("dayComments").asInt(0));
        info.setTotalSharings(r.get("totalSharings").asInt());
        info.setLastDaySharings(r.get("daySharings").asInt());
        var benefit = r.get("benefit");
        info.setBenefit(benefit.isNull() ? null : benefit.asInt());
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
            Values.parameters(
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
            Values.parameters(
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
            Values.parameters(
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
            Values.parameters("now", Instant.now().toEpochMilli())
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
            Values.parameters("now", Instant.now().toEpochMilli())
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
            Values.parameters("now", Instant.now().toEpochMilli())
        );
    }

    public void updateRecommendationOrder(String nodeName, String postingId) {
        database.tx().run(
            """
            MATCH (n:MoeraNode {name: $nodeName})<-[:SOURCE]-(p:Posting {id: $postingId})
            """ + RecommendationOrder.SET,
            Values.parameters(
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
            Values.parameters("now", Instant.now().toEpochMilli())
        );
    }

    public List<PostingForClassification> findUnclassified(int limit, PostingForClassification before) {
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
            Values.parameters(
                "limit", limit,
                "createdBefore", before != null ? before.createdAt() : null,
                "beforeNodeName", before != null ? before.nodeName() : "",
                "beforePostingId", before != null ? before.postingId() : ""
            )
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
            Values.parameters(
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
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId
            )
        );
    }

}
