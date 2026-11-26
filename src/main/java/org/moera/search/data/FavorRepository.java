package org.moera.search.data;

import java.time.Instant;
import jakarta.inject.Inject;

import org.neo4j.driver.Values;
import org.springframework.stereotype.Component;

@Component
public class FavorRepository {

    private static final String MERGE_LINK_FAVOR = """
        WITH link, actor, recipient, link.createdAt + $decayHours * 3600000 AS deadline
        WHERE deadline >= timestamp()
        MERGE (link)<-[:CAUSED_BY]-(f:Favor)-[:DONE_TO]->(recipient)
            ON CREATE
                SET f.value = $value,
                    f.decayHours = $decayHours,
                    f.createdAt = link.createdAt,
                    f.deadline = deadline
        MERGE (f)-[:DONE_BY]->(actor)
        """;

    @Inject
    private Database database;

    private static String mentionEntry(String commentId) {
        return commentId == null
            ? """
              MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(entry:Posting {id: $postingId})
              """
            : """
              MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})
                    <-[:UNDER]-(entry:Comment {id: $commentId})
              """;
    }

    public void createMentionFavor(String nodeName, String postingId, String commentId, String mentionedName) {
        database.tx().run(
            mentionEntry(commentId) + """
            MATCH (entry)<-[:MENTIONED_IN]-(link:Mention)-[:MENTIONS]->(recipient:MoeraNode {name: $mentionedName}),
                  (entry)-[:OWNER]->(actor:MoeraNode)
            """ + MERGE_LINK_FAVOR,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "commentId", commentId,
                "mentionedName", mentionedName,
                "value", FavorType.MENTION.getValue(),
                "decayHours", FavorType.MENTION.getDecayHours()
            )
        );
    }

    public void deleteMentionFavor(
        String nodeName, String postingId, String commentId, String mentionedName, long receivedAt
    ) {
        database.tx().run(
            mentionEntry(commentId) + """
            MATCH (entry)<-[:MENTIONED_IN]-(link:Mention)-[:MENTIONS]->(:MoeraNode {name: $mentionedName}),
                  (link)<-[:CAUSED_BY]-(f:Favor)
            WHERE link.createdAt <= $receivedAt
            DETACH DELETE f
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "commentId", commentId,
                "mentionedName", mentionedName,
                "receivedAt", receivedAt
            )
        );
    }

    public void createReferenceFavors(
        String nodeName, String postingId, String referencedNodeName, String referencedPostingId
    ) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(source:Posting {id: $postingId})
                  <-[:REFERRED_IN]-(link:Reference)-[:REFERS]->(target:Posting {id: $referencedPostingId})
                  -[:SOURCE]->(:MoeraNode {name: $referencedNodeName}),
                  (source)-[:OWNER]->(actor:MoeraNode), (target)-[:OWNER]->(owner:MoeraNode)
            WHERE actor.name <> $referencedNodeName
            UNWIND [target, owner] AS recipient
            """ + MERGE_LINK_FAVOR,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "referencedNodeName", referencedNodeName,
                "referencedPostingId", referencedPostingId,
                "value", FavorType.REFERENCE.getValue(),
                "decayHours", FavorType.REFERENCE.getDecayHours()
            )
        );
    }

    public void deleteReferenceFavors(
        String nodeName, String postingId, String referencedNodeName, String referencedPostingId, long receivedAt
    ) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})
                  <-[:REFERRED_IN]-(link:Reference)-[:REFERS]->(:Posting {id: $referencedPostingId})
                  -[:SOURCE]->(:MoeraNode {name: $referencedNodeName}),
                  (link)<-[:CAUSED_BY]-(f:Favor)
            WHERE link.createdAt <= $receivedAt
            DETACH DELETE f
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "referencedNodeName", referencedNodeName,
                "referencedPostingId", referencedPostingId,
                "receivedAt", receivedAt
            )
        );
    }

    public void deletePostingLinkFavors(String nodeName, String postingId) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(p:Posting {id: $postingId})
            // Lock the posting before collecting incoming and outgoing links.
            SET p._deleting = true
            WITH p
            MATCH (p)<-[:MENTIONED_IN|REFERRED_IN|REFERS]-(:Mention|Reference)<-[:CAUSED_BY]-(f:Favor)
            DETACH DELETE f
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId
            )
        );
    }

    public void createPublicationFavors(
        String nodeName, String postingId, String publisherName, String storyId, long createdAt, long deadline
    ) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(p:Posting {id: $postingId})-[:OWNER]->(po:MoeraNode),
                  (p)<-[:CONTAINS]-(pb:Publication {feedName: 'timeline', storyId: $storyId})
                  -[:PUBLISHED_IN]->(pbo:MoeraNode {name: $publisherName})
            WHERE pbo <> po
            CREATE (f:Favor)
            CREATE (f)-[:DONE_TO]->(po)
            CREATE (f)-[:DONE_BY]->(pbo)
            CREATE (f)-[:CAUSED_BY]->(pb)
            SET f.value = $value,
                f.decayHours = $decayHours,
                f.createdAt = $createdAt,
                f.deadline = $deadline
            WITH p, pbo, pb
            CREATE (f:Favor)
            CREATE (f)-[:DONE_TO]->(p)
            CREATE (f)-[:DONE_BY]->(pbo)
            CREATE (f)-[:CAUSED_BY]->(pb)
            SET f.value = $value,
                f.decayHours = $decayHours,
                f.createdAt = $createdAt,
                f.deadline = $deadline
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "publisherName", publisherName,
                "storyId", storyId,
                "value", FavorType.PUBLICATION.getValue(),
                "decayHours", FavorType.PUBLICATION.getDecayHours(),
                "createdAt", createdAt,
                "deadline", deadline
            )
        );
    }

    public void deletePublicationFavors(String nodeName, String postingId, String publisherName, String storyId) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})
                  <-[:CONTAINS]-(pb:Publication)-[:PUBLISHED_IN]->(:MoeraNode {name: $publisherName}),
                  (pb)<-[:CAUSED_BY]-(f:Favor)
            WHERE $storyId IS NULL OR pb.storyId = $storyId
            DETACH DELETE f
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "publisherName", publisherName,
                "storyId", storyId
            )
        );
    }

    public void deleteAllPublicationFavors(String nodeName, String postingId) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})
                  <-[:CONTAINS]-(:Publication)<-[:CAUSED_BY]-(f:Favor)
            DETACH DELETE f
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId
            )
        );
    }

    public void createCommentFavors(
        String nodeName, String postingId, String commentId, long createdAt, long deadline
    ) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(p:Posting {id: $postingId})
                  <-[:UNDER]-(c:Comment {id: $commentId})-[:OWNER]->(co:MoeraNode),
                  (p)-[:OWNER]->(po:MoeraNode)
            WHERE po <> co
            CREATE (f:Favor)
            CREATE (f)-[:DONE_TO]->(po)
            CREATE (f)-[:DONE_BY]->(co)
            CREATE (f)-[:CAUSED_BY]->(c)
            SET f.value = $value,
                f.decayHours = $decayHours,
                f.createdAt = $createdAt,
                f.deadline = $deadline
            WITH p, co, c
            CREATE (f:Favor)
            CREATE (f)-[:DONE_TO]->(p)
            CREATE (f)-[:DONE_BY]->(co)
            CREATE (f)-[:CAUSED_BY]->(c)
            SET f.value = $value,
                f.decayHours = $decayHours,
                f.createdAt = $createdAt,
                f.deadline = $deadline
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "commentId", commentId,
                "value", FavorType.COMMENT.getValue(),
                "decayHours", FavorType.COMMENT.getDecayHours(),
                "createdAt", createdAt,
                "deadline", deadline
            )
        );
    }

    public void createRepliedToFavor(
        String nodeName, String postingId, String commentId, long createdAt, long deadline
    ) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})
                  <-[:UNDER]-(c:Comment {id: $commentId})-[:OWNER]->(co:MoeraNode),
                  (c)-[:REPLIED_TO]->(:Comment)-[:OWNER]->(rto:MoeraNode)
            WHERE rto <> co
            CREATE (f:Favor)
            CREATE (f)-[:DONE_TO]->(rto)
            CREATE (f)-[:DONE_BY]->(co)
            CREATE (f)-[:CAUSED_BY]->(c)
            SET f.value = $value,
                f.decayHours = $decayHours,
                f.createdAt = $createdAt,
                f.deadline = $deadline
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "commentId", commentId,
                "value", FavorType.REPLY_TO_COMMENT.getValue(),
                "decayHours", FavorType.REPLY_TO_COMMENT.getDecayHours(),
                "createdAt", createdAt,
                "deadline", deadline
            )
        );
    }

    public void deleteCommentFavors(String nodeName, String postingId, String commentId) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})
                  <-[:UNDER]-(:Comment {id: $commentId})<-[:MENTIONED_IN*0..1]-()<-[:CAUSED_BY]-(f:Favor)
            DETACH DELETE f
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "commentId", commentId
            )
        );
    }

    public void deleteAllCommentFavors(String nodeName, String postingId) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})
                  <-[:UNDER]-(:Comment)<-[:MENTIONED_IN*0..1]-()<-[:CAUSED_BY]-(f:Favor)
            DETACH DELETE f
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId
            )
        );
    }

    public void createPostingReactionFavors(
        String nodeName, String postingId, String reactionOwnerName, long createdAt, long deadline
    ) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(p:Posting {id: $postingId})
                  <-[:REACTS_TO]-(r:Reaction)-[:OWNER]->(ro:MoeraNode {name: $reactionOwnerName}),
                  (p)-[:OWNER]->(po:MoeraNode)
            WHERE po <> ro
            CREATE (f:Favor)
            CREATE (f)-[:DONE_TO]->(po)
            CREATE (f)-[:DONE_BY]->(ro)
            CREATE (f)-[:CAUSED_BY]->(r)
            SET f.value = $value,
                f.decayHours = $decayHours,
                f.createdAt = $createdAt,
                f.deadline = $deadline
            WITH p, ro, r
            CREATE (f:Favor)
            CREATE (f)-[:DONE_TO]->(p)
            CREATE (f)-[:DONE_BY]->(ro)
            CREATE (f)-[:CAUSED_BY]->(r)
            SET f.value = $value,
                f.decayHours = $decayHours,
                f.createdAt = $createdAt,
                f.deadline = $deadline
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "reactionOwnerName", reactionOwnerName,
                "value", FavorType.LIKE_POST.getValue(),
                "decayHours", FavorType.LIKE_POST.getDecayHours(),
                "createdAt", createdAt,
                "deadline", deadline
            )
        );
    }

    public void deletePostingReaction(String nodeName, String postingId, String reactionOwnerName) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})
                  <-[:REACTS_TO]-(r:Reaction)-[:OWNER]->(:MoeraNode {name: $reactionOwnerName}),
                  (f:Favor)-[:CAUSED_BY]->(r)
            DETACH DELETE f
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "reactionOwnerName", reactionOwnerName
            )
        );
    }

    public void deleteAllPostingReactions(String nodeName, String postingId) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})
                  <-[:REACTS_TO]-(:Reaction)<-[:CAUSED_BY]-(f:Favor)
            DETACH DELETE f
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId
            )
        );
    }

    public void createCommentReactionFavors(
        String nodeName, String postingId, String commentId, String reactionOwnerName, long createdAt, long deadline
    ) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})
                  <-[:UNDER]-(c:Comment {id: $commentId})
                  <-[:REACTS_TO]-(r:Reaction)-[:OWNER]->(ro:MoeraNode {name: $reactionOwnerName}),
                  (c)-[:OWNER]->(co:MoeraNode)
            WHERE co <> ro
            CREATE (f:Favor)
            CREATE (f)-[:DONE_TO]->(co)
            CREATE (f)-[:DONE_BY]->(ro)
            CREATE (f)-[:CAUSED_BY]->(r)
            SET f.value = $value,
                f.decayHours = $decayHours,
                f.createdAt = $createdAt,
                f.deadline = $deadline
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "commentId", commentId,
                "reactionOwnerName", reactionOwnerName,
                "value", FavorType.LIKE_COMMENT.getValue(),
                "decayHours", FavorType.LIKE_COMMENT.getDecayHours(),
                "createdAt", createdAt,
                "deadline", deadline
            )
        );
    }

    public void deleteCommentReaction(String nodeName, String postingId, String commentId, String reactionOwnerName) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})
                  <-[:UNDER]-(:Comment {id: $commentId})
                  <-[:REACTS_TO]-(r:Reaction)-[:OWNER]->(:MoeraNode {name: $reactionOwnerName}),
                  (f:Favor)-[:CAUSED_BY]->(r)
            DETACH DELETE f
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "commentId", commentId,
                "reactionOwnerName", reactionOwnerName
            )
        );
    }

    public void deleteAllCommentReactions(String nodeName, String postingId, String commentId) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})
                  <-[:UNDER]-(:Comment {id: $commentId})<-[:REACTS_TO]-(:Reaction)<-[:CAUSED_BY]-(f:Favor)
            DETACH DELETE f
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "commentId", commentId
            )
        );
    }

    public void deleteAllReactionsInComments(String nodeName, String postingId) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})
                  <-[:UNDER]-(:Comment)<-[:REACTS_TO]-(:Reaction)<-[:CAUSED_BY]-(f:Favor)
            DETACH DELETE f
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId
            )
        );
    }

    public void createNoviceFavors(String nodeName, String postingId, long createdAt, long deadline) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(p:Posting {id: $postingId}),
                  (m:Machine)
            CREATE (f:Favor)
            CREATE (f)-[:DONE_TO]->(p)
            CREATE (f)-[:DONE_BY]->(m)
            CREATE (f)-[:CAUSED_BY]->(:Onboarding)
            SET f.value = $value,
                f.decayHours = $decayHours,
                f.createdAt = $createdAt,
                f.deadline = $deadline
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "value", FavorType.NOVICE.getValue(),
                "decayHours", FavorType.NOVICE.getDecayHours(),
                "createdAt", createdAt,
                "deadline", deadline
            )
        );
    }

    public void deleteNoviceFavors(String nodeName, String postingId) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})<-[:DONE_TO]-(f:Favor)
                  -[:CAUSED_BY]->(:Onboarding)
            DETACH DELETE f
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId
            )
        );
    }

    public void purgeExpired() {
        database.tx().run(
            """
            MATCH (f:Favor)
            WHERE f.deadline < $now
            DETACH DELETE f
            """,
            Values.parameters("now", Instant.now().toEpochMilli())
        );
    }

}
