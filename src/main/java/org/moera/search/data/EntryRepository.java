package org.moera.search.data;

import java.util.Collections;
import java.util.List;
import jakarta.inject.Inject;

import org.moera.lib.node.types.BodyFormat;
import org.moera.lib.node.types.SearchEntryInfo;
import org.moera.lib.node.types.SearchEntryOperations;
import org.moera.lib.node.types.SearchEntryType;
import org.moera.lib.node.types.SearchRepliedTo;
import org.moera.lib.node.types.body.Body;
import org.moera.lib.node.types.principal.Principal;
import org.moera.search.api.Feed;
import org.moera.search.api.model.AvatarImageUtil;
import org.moera.search.api.model.PublicMediaFileInfoUtil;
import org.moera.search.util.MomentFinder;
import org.neo4j.driver.Record;
import org.neo4j.driver.Values;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Component
public class EntryRepository {

    private static final String EARLIEST_PUBLICATION_QUERY = """
        CALL (e, n) {
            OPTIONAL MATCH (e)<-[:CONTAINS]-(publication:Publication {feedName: 'timeline'})
                -[:PUBLISHED_IN]->(n)
            RETURN min(publication.publishedAt) AS earliestPublishedAt
        }
        """;

    private static final String SEARCH_RESULT_FIELDS = """
            o AS owner,
            mf AS avatar,
            a.shape AS avatarShape,
            e AS entry,
            coalesce(e.viewPrincipal, 'public') IN $bodyViewPrincipals
                AND (NOT e:Comment OR EXISTS {
                    MATCH (e)-[:UNDER]->(parent:Posting)
                    WHERE coalesce(parent.viewPrincipal, 'public') IN $bodyViewPrincipals
                        AND parent.viewCommentsPrincipal IN $bodyViewPrincipals
                })
                AS bodyVisible,
            mp AS mediaPreview,
            md.mediaNodeName AS mediaPreviewNodeName,
            md.mediaId AS mediaPreviewId,
            pa.mimeType AS mediaPreviewMimeType,
            earliestPublishedAt
        """;

    @Inject
    private Database database;

    @Inject
    private ObjectMapper objectMapper;

    private final MomentFinder momentFinder = new MomentFinder();

    public boolean momentExists(long moment) {
        return database.tx().run(
            """
            RETURN EXISTS {
                MATCH (e:Entry {moment: $moment})
            } AS e
            """,
            Values.parameters("moment", moment)
        ).single().get("e").asBoolean();
    }

    public void allocateMoment(String documentId, long createdAt) {
        var moment = momentFinder.find(m -> !momentExists(m), createdAt * 1000);
        database.tx().run(
            """
            MATCH (e:Entry {documentId: $documentId})
            SET e.moment = $moment
            """,
            Values.parameters(
                "documentId", documentId,
                "moment", moment
            )
        );
    }

    public List<SearchEntryInfo> findEntriesByHashtag(
        SearchEntryType entryType,
        List<String> hashtags,
        String publisherName,
        boolean inNewsfeed,
        Integer minImageCount,
        Integer maxImageCount,
        Boolean videoPresent,
        Boolean attachmentPresent,
        String sheriffName,
        boolean signedIn,
        Long before,
        Long after,
        int limit
    ) {
        var query = new StringBuilder();

        boolean singleHashtag = hashtags.size() == 1;
        String hashtagMatch = singleHashtag ? "{name: $hashtag}" : "WHERE h.name IN $hashtags";
        query.append("MATCH (h:Hashtag %s)<-[:MARKED_WITH]-".formatted(hashtagMatch));
        query.append(
            switch (entryType) {
                case ALL -> "(e:Entry)(()-[:UNDER]->(p:Posting)){0,1}()";
                case POSTING -> "(e:Posting)";
                case COMMENT -> "(e:Comment)-[:UNDER]->(p:Posting)";
            }
        );
        query.append("-[:SOURCE]->(n:MoeraNode), (e)-[:OWNER]->(o:MoeraNode)\n");
        if (after != null) {
            query.append("WHERE e.moment IS NOT NULL AND e.moment > $after");
        } else if (before != null) {
            query.append("WHERE e.moment IS NOT NULL AND e.moment <= $before");
        }
        if (publisherName != null) {
            var publication =
                """
                <-[:CONTAINS]-(:Publication {feedName: $feedName})-[:PUBLISHED_IN]->(:MoeraNode {name: $publisherName})
                """;
            query.append(
                switch (entryType) {
                    case ALL ->
                        " AND (EXISTS((e)" + publication + ") OR EXISTS{WITH p[0] AS pr MATCH (pr)" + publication + "})";
                    case POSTING -> " AND EXISTS((e)" + publication + ")";
                    case COMMENT -> " AND EXISTS((p)" + publication + ")";
                }
            );
        }
        if (minImageCount != null) {
            query.append(" AND e.imageCount >= $minImageCount");
        }
        if (maxImageCount != null) {
            query.append(" AND e.imageCount <= $maxImageCount");
        }
        if (videoPresent != null) {
            query.append(" AND e.videoPresent = $videoPresent");
        }
        if (attachmentPresent != null) {
            if (attachmentPresent) {
                query.append(" AND e.attachmentCount > 0");
            } else {
                query.append(" AND e.attachmentCount = 0");
            }
        }
        if (sheriffName != null) {
            query.append(" AND (n.sheriffMarks IS NULL OR NOT ($sheriffName IN n.sheriffMarks))");
            query.append(" AND (o.ownerSheriffMarks IS NULL OR NOT ($sheriffName IN o.ownerSheriffMarks))");
            query.append(" AND (e.sheriffMarks IS NULL OR NOT ($sheriffName IN e.sheriffMarks))");
            if (entryType == SearchEntryType.ALL) {
                query.append(
                    " AND (size(p) = 0 OR p[0].sheriffMarks IS NULL OR NOT ($sheriffName IN p[0].sheriffMarks))"
                );
            } else if (entryType == SearchEntryType.COMMENT) {
                query.append(" AND (p.sheriffMarks IS NULL OR NOT ($sheriffName IN p.sheriffMarks))");
            }
        }
        if (!signedIn) {
            query.append(" AND (e.viewPrincipal IS NULL OR e.viewPrincipal = 'public')");
        }
        query.append('\n');
        query.append("OPTIONAL MATCH (o)-[a:AVATAR]->(mf:MediaFile)\n");
        query.append("OPTIONAL MATCH (e)-[md:MEDIA_PREVIEW]->(mp:MediaFile)\n");
        query.append(
            """
            OPTIONAL MATCH (e)<-[:ATTACHED]-(pa:Attachment)
            WHERE pa.mediaId = md.mediaId AND (
                pa.mediaNodeName = md.mediaNodeName
                OR (pa.mediaNodeName IS NULL AND md.mediaNodeName IS NULL)
            )
            """
        );
        if (after != null) {
            query.append("ORDER BY e.moment ASC\n");
        } else if (before != null) {
            query.append("ORDER BY e.moment DESC\n");
        }
        query.append("LIMIT $limit\n");
        query.append(EARLIEST_PUBLICATION_QUERY);
        query.append(
            """
            RETURN
                n.name AS nodeName,
            """
        );
        query.append(
            switch (entryType) {
                case ALL ->
                    """
                        CASE
                            WHEN size(p) = 0 THEN e.id
                            ELSE p[0].id
                        END AS postingId,
                        CASE
                            WHEN size(p) = 0 THEN NULL
                            ELSE e.id
                        END AS commentId,
                    """;
                case POSTING ->
                    """
                        e.id AS postingId,
                        NULL AS commentId,
                    """;
                case COMMENT ->
                    """
                        p.id AS postingId,
                        e.id AS commentId,
                    """;
            }
        );
        query.append(SEARCH_RESULT_FIELDS);

        return database.tx().run(
            query.toString(),
            Values.parameters(
                "hashtag", singleHashtag ? hashtags.getFirst() : null,
                "hashtags", hashtags,
                "after", after,
                "before", before,
                "feedName", inNewsfeed ? Feed.NEWS : Feed.TIMELINE,
                "publisherName", publisherName,
                "minImageCount", minImageCount,
                "maxImageCount", maxImageCount,
                "videoPresent", videoPresent,
                "sheriffName", sheriffName,
                "bodyViewPrincipals", bodyViewPrincipals(signedIn),
                "limit", limit
            )
        ).list(this::buildSearchResult);
    }

    public List<SearchEntryInfo> findDocuments(
        SearchEntryType entryType, List<String> documentIds, String sheriffName, boolean signedIn
    ) {
        if (documentIds.isEmpty()) {
            return Collections.emptyList();
        }

        var query = new StringBuilder();

        query.append("UNWIND $ids AS id\n");
        query.append("MATCH ");
        query.append(
            switch (entryType) {
                case ALL -> "(e:Entry {documentId: id})(()-[:UNDER]->(p:Posting)){0,1}()";
                case POSTING -> "(e:Posting {documentId: id})";
                case COMMENT -> "(e:Comment {documentId: id})-[:UNDER]->(p:Posting)";
            }
        );
        query.append("-[:SOURCE]->(n:MoeraNode), (e)-[:OWNER]->(o:MoeraNode)\n");
        if (sheriffName != null) {
            query.append("WHERE (n.sheriffMarks IS NULL OR NOT ($sheriffName IN n.sheriffMarks))");
            query.append(" AND (o.ownerSheriffMarks IS NULL OR NOT ($sheriffName IN o.ownerSheriffMarks))");
            query.append(" AND (e.sheriffMarks IS NULL OR NOT ($sheriffName IN e.sheriffMarks))");
            if (entryType == SearchEntryType.ALL) {
                query.append(
                    " AND (size(p) = 0 OR p[0].sheriffMarks IS NULL OR NOT ($sheriffName IN p[0].sheriffMarks))"
                );
            } else if (entryType == SearchEntryType.COMMENT) {
                query.append(" AND (p.sheriffMarks IS NULL OR NOT ($sheriffName IN p.sheriffMarks))");
            }
            query.append('\n');
        }
        query.append("OPTIONAL MATCH (o)-[a:AVATAR]->(mf:MediaFile)\n");
        query.append("OPTIONAL MATCH (e)-[md:MEDIA_PREVIEW]->(mp:MediaFile)\n");
        query.append(
            """
            OPTIONAL MATCH (e)<-[:ATTACHED]-(pa:Attachment)
            WHERE pa.mediaId = md.mediaId AND (
                pa.mediaNodeName = md.mediaNodeName
                OR (pa.mediaNodeName IS NULL AND md.mediaNodeName IS NULL)
            )
            """
        );
        query.append(EARLIEST_PUBLICATION_QUERY);
        query.append(
            """
            RETURN
                n.name AS nodeName,
            """
        );
        query.append(
            switch (entryType) {
                case ALL ->
                    """
                        CASE
                            WHEN size(p) = 0 THEN e.id
                            ELSE p[0].id
                        END AS postingId,
                        CASE
                            WHEN size(p) = 0 THEN NULL
                            ELSE e.id
                        END AS commentId,
                    """;
                case POSTING ->
                    """
                        e.id AS postingId,
                        NULL AS commentId,
                    """;
                case COMMENT ->
                    """
                        p.id AS postingId,
                        e.id AS commentId,
                    """;
            }
        );
        query.append(SEARCH_RESULT_FIELDS);

        return database.tx().run(
            query.toString(),
            Values.parameters(
                "ids", documentIds,
                "sheriffName", sheriffName,
                "bodyViewPrincipals", bodyViewPrincipals(signedIn)
            )
        ).list(this::buildSearchResult);
    }

    private static List<String> bodyViewPrincipals(boolean signedIn) {
        return signedIn
            ? List.of(Principal.PUBLIC.getValue(), Principal.SIGNED.getValue())
            : List.of(Principal.PUBLIC.getValue());
    }

    /*
     * Record fields:
     *
     * String nodeName
     * String postingId
     * String commentId (optional)
     * Node owner
     * Node avatar (optional)
     * String avatarShape (optional)
     * Node entry
     */
    private SearchEntryInfo buildSearchResult(Record r) {
        var info = new SearchEntryInfo();
        info.setNodeName(r.get("nodeName").asString());
        info.setPostingId(r.get("postingId").asString(null));
        info.setCommentId(r.get("commentId").asString(null));
        var owner = r.get("owner").asNode();
        info.setOwnerName(owner.get("name").asString(null));
        var entry = r.get("entry").asNode();
        var ownerFullName = entry.get("ownerFullName").asString(null);
        if (ownerFullName == null) {
            ownerFullName = owner.get("fullName").asString(null);
        }
        info.setOwnerFullName(ownerFullName);
        var ownerSourceUri = entry.get("ownerSourceUri").asString(null);
        if (ownerSourceUri == null) {
            ownerSourceUri = owner.get("sourceUri").asString(null);
        }
        info.setOwnerSourceUri(ownerSourceUri);
        var avatarShape = r.get("avatarShape").asString(null);
        var avatar = r.get("avatar").isNull() ? null : new MediaFile(r.get("avatar").asNode());
        if (avatar != null) {
            info.setOwnerAvatar(AvatarImageUtil.build(avatar, avatarShape));
        }
        info.setBodyPreview(new Body(entry.get("bodyPreview").asString()));
        var body = entry.get("body").asString(null);
        if (body != null && r.get("bodyVisible").asBoolean(false)) {
            info.setBody(new Body(body));
            var bodyFormat = entry.get("bodyFormat").asString(null);
            if (bodyFormat != null) {
                info.setBodyFormat(BodyFormat.forValue(bodyFormat));
            }
        }
        info.setHeading(entry.get("heading").asString(null));
        info.setImageCount(entry.get("imageCount").asInt(0));
        info.setAttachmentCount(entry.get("attachmentCount").asInt(0));
        var mediaPreview = r.get("mediaPreview").isNull() ? null : new MediaFile(r.get("mediaPreview").asNode());
        if (mediaPreview != null) {
            info.setMediaPreview(PublicMediaFileInfoUtil.build(mediaPreview));
        }
        info.setMediaPreviewNodeName(r.get("mediaPreviewNodeName").asString(null));
        info.setMediaPreviewId(r.get("mediaPreviewId").asString(null));
        info.setMediaPreviewMimeType(r.get("mediaPreviewMimeType").asString(null));
        info.setVideoPresent(entry.get("videoPresent").asBoolean(false));
        var repliedTo = entry.get("repliedTo").asString(null);
        if (repliedTo != null) {
            info.setRepliedTo(objectMapper.readValue(repliedTo, SearchRepliedTo.class));
        }
        info.setCreatedAt(entry.get("createdAt").asLong(0));
        if (info.getCommentId() == null && !r.get("earliestPublishedAt").isNull()) {
            info.setEarliestPublishedAt(r.get("earliestPublishedAt").asLong());
        }
        var viewPrincipal = entry.get("viewPrincipal").asString(Principal.PUBLIC.getValue());
        if (!Principal.PUBLIC.getValue().equals(viewPrincipal)) {
            var operations = new SearchEntryOperations();
            operations.setView(new Principal(viewPrincipal));
            info.setOperations(operations);
        }
        info.setMoment(entry.get("moment").asLong(0));
        return info;
    }

}
