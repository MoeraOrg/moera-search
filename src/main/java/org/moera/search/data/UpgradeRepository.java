package org.moera.search.data;

import java.util.List;
import jakarta.inject.Inject;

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

}
