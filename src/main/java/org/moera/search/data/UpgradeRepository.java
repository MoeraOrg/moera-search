package org.moera.search.data;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import jakarta.inject.Inject;

import org.moera.search.util.MediaTextUtil;
import org.neo4j.driver.Values;
import org.springframework.stereotype.Component;

@Component
public class UpgradeRepository {

    @Inject
    private Database database;

    public record PostingRescan(String nodeName, String postingId, boolean force) {
    }

    public List<PostingRescan> findPostingsToRescan(int limit) {
        return database.tx().run(
            """
            MATCH (n:MoeraNode)<-[:SOURCE]-(p:Posting)<-[rs:RESCAN]-(:Upgrade)
            LIMIT $limit
            RETURN n.name AS nodeName, p.id AS postingId, coalesce(rs.force, true) AS force
            """,
            Values.parameters("limit", limit)
        ).list(r ->
            new PostingRescan(
                r.get("nodeName").asString(),
                r.get("postingId").asString(),
                r.get("force").asBoolean()
            )
        );
    }

    public void deletePostingRescan(String nodeName, String postingId) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})<-[rs:RESCAN]-(:Upgrade)
            DELETE rs
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId
            )
        );
    }

    public record CommentRescan(String nodeName, String postingId, String commentId, boolean force) {
    }

    public List<CommentRescan> findCommentsToRescan(int limit) {
        return database.tx().run(
            """
            MATCH (n:MoeraNode)<-[:SOURCE]-(p:Posting)<-[:UNDER]-(c:Comment)<-[rs:RESCAN]-(:Upgrade)
            LIMIT $limit
            RETURN n.name AS nodeName, p.id AS postingId, c.id AS commentId, coalesce(rs.force, true) AS force
            """,
            Values.parameters("limit", limit)
        ).list(r ->
            new CommentRescan(
                r.get("nodeName").asString(),
                r.get("postingId").asString(),
                r.get("commentId").asString(),
                r.get("force").asBoolean()
            )
        );
    }

    public void deleteCommentRescan(String nodeName, String postingId, String commentId) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})
                  <-[:UNDER]-(:Comment {id: $commentId})<-[rs:RESCAN]-(:Upgrade)
            DELETE rs
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "commentId", commentId
            )
        );
    }

    public record EntryForLanguage(String elementId, String body, String mediaText) {
    }

    // Claim entries and save their languages in the same transaction, so a rollback restores the pending labels.
    public List<EntryForLanguage> takeLanguageBatch(int limit) {
        return database.tx().run(
            """
            MATCH (e:PendingLanguage)
            WITH e LIMIT $limit
            REMOVE e:PendingLanguage
            RETURN elementId(e) AS elementId, CASE WHEN e.language IS NULL THEN e.body END AS body,
                   [(e)<-[:ATTACHED]-(a:Attachment) | a{.title, .textContent}] AS media
            """,
            Values.parameters("limit", limit)
        ).list(r -> new EntryForLanguage(
            r.get("elementId").asString(),
            r.get("body").asString(null),
            r.get("media").asList(media -> MediaTextUtil.buildMediaText(
                media.get("title").asString(null),
                media.get("textContent").asString(null)
            )).stream().filter(text -> !text.isEmpty()).collect(Collectors.joining(" "))
        ));
    }

    public void setLanguages(Map<String, String> languages) {
        database.tx().run(
            """
            MATCH (e)
            WHERE elementId(e) IN keys($languages)
            SET e.language = $languages[elementId(e)]
            """,
            Values.parameters("languages", languages)
        );
    }

}
