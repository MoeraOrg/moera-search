package org.moera.search.data;

import jakarta.inject.Inject;

import org.moera.lib.node.types.ReactionInfo;
import org.moera.lib.node.types.ReactionOperations;
import org.moera.lib.node.types.principal.Principal;
import org.neo4j.driver.Values;
import org.springframework.stereotype.Component;

@Component
public class ReactionRepository {

    @Inject
    private Database database;

    public void createReaction(String nodeName, ReactionInfo reaction) {
        String commentId = reaction.getCommentId();
        var parameters = Values.parameters(
            "nodeName", nodeName,
            "postingId", reaction.getPostingId(),
            "commentId", commentId,
            "ownerName", reaction.getOwnerName(),
            "ownerFullName", reaction.getOwnerFullName(),
            "ownerSourceUri", reaction.getOwnerSourceUri(),
            "negative", reaction.getNegative() != null ? reaction.getNegative() : false,
            "emoji", reaction.getEmoji(),
            "createdAt", reaction.getCreatedAt(),
            "viewPrincipal", ReactionOperations.getView(reaction.getOperations(), Principal.PUBLIC).getValue()
        );

        if (commentId == null) {
            database.tx().run(
                """
                MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(p:Posting {id: $postingId}),
                      (o:MoeraNode {name: $ownerName})
                MERGE (p)<-[:REACTS_TO]-(r:Reaction)-[:OWNER]->(o)
                SET r.ownerFullName = $ownerFullName,
                    r.ownerSourceUri = $ownerSourceUri,
                    r.negative = $negative,
                    r.emoji = $emoji,
                    r.createdAt = $createdAt,
                    r.viewPrincipal = $viewPrincipal
                """,
                parameters
            );
        } else {
            database.tx().run(
                """
                MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})
                      <-[:UNDER]-(c:Comment {id: $commentId}), (o:MoeraNode {name: $ownerName})
                MERGE (c)<-[:REACTS_TO]-(r:Reaction)-[:OWNER]->(o)
                SET r.ownerFullName = $ownerFullName,
                    r.ownerSourceUri = $ownerSourceUri,
                    r.negative = $negative,
                    r.emoji = $emoji,
                    r.createdAt = $createdAt,
                    r.viewPrincipal = $viewPrincipal
                """,
                parameters
            );
        }
    }

    public void deleteReaction(String nodeName, String postingId, String ownerName) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})
                  <-[:REACTS_TO]-(r:Reaction)-[:OWNER]->(:MoeraNode {name: $ownerName})
            DETACH DELETE r
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "ownerName", ownerName
            )
        );
    }

    public void deleteReaction(String nodeName, String postingId, String commentId, String ownerName) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})
                  <-[:UNDER]-(:Comment {id: $commentId})
                  <-[:REACTS_TO]-(r:Reaction)-[:OWNER]->(:MoeraNode {name: $ownerName})
            DETACH DELETE r
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "commentId", commentId,
                "ownerName", ownerName
            )
        );
    }

    public void deleteAllReactions(String nodeName, String postingId) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})<-[:REACTS_TO]-(r:Reaction)
            DETACH DELETE r
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId
            )
        );
    }

    public void deleteAllReactionsInComments(String nodeName, String postingId) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})
                  <-[:UNDER]-(:Comment)<-[:REACTS_TO]-(r:Reaction)
            DETACH DELETE r
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId
            )
        );
    }

    public void deleteAllReactions(String nodeName, String postingId, String commentId) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})
                  <-[:UNDER]-(:Comment {id: $commentId})<-[:REACTS_TO]-(r:Reaction)
            DETACH DELETE r
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "commentId", commentId
            )
        );
    }

    public void addAvatar(String nodeName, String postingId, String ownerName, String mediaFileId, String shape) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})
                  <-[:REACTS_TO]-(r:Reaction)-[:OWNER]->(o:MoeraNode {name: $ownerName}),
                  (mf:MediaFile {id: $mediaFileId})
            CREATE (r)-[:AVATAR {shape: $shape}]->(mf)
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "ownerName", ownerName,
                "mediaFileId", mediaFileId,
                "shape", shape
            )
        );
    }

    public void addAvatar(
        String nodeName, String postingId, String commentId, String ownerName, String mediaFileId, String shape
    ) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})
                  <-[:UNDER]-(:Comment {id: $commentId})
                  <-[:REACTS_TO]-(r:Reaction)-[:OWNER]->(o:MoeraNode {name: $ownerName}),
                  (mf:MediaFile {id: $mediaFileId})
            CREATE (r)-[:AVATAR {shape: $shape}]->(mf)
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "commentId", commentId,
                "ownerName", ownerName,
                "mediaFileId", mediaFileId,
                "shape", shape
            )
        );
    }

    public void removeAvatar(String nodeName, String postingId, String ownerName) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})
                  <-[:REACTS_TO]-(r:Reaction)-[:OWNER]->(:MoeraNode {name: $ownerName}),
                  (r)-[a:AVATAR]->()
            DELETE a
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "ownerName", ownerName
            )
        );
    }

    public void removeAvatar(String nodeName, String postingId, String commentId, String ownerName) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})
                  <-[:UNDER]-(:Comment {id: $commentId})
                  <-[:REACTS_TO]-(r:Reaction)-[:OWNER]->(:MoeraNode {name: $ownerName}),
                  (r)-[a:AVATAR]->()
            DELETE a
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "commentId", commentId,
                "ownerName", ownerName
            )
        );
    }

}
