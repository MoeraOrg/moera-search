package org.moera.search.data;

import java.util.Set;
import java.util.stream.Collectors;
import jakarta.inject.Inject;

import org.neo4j.driver.Values;
import org.springframework.stereotype.Component;

@Component
public class MentionRepository {

    @Inject
    private Database database;

    private static String matchEntry(String commentId) {
        return commentId == null
            ? """
              MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(e:Posting {id: $postingId})
              """
            : """
              MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})
                    <-[:UNDER]-(e:Comment {id: $commentId})
              """;
    }

    private static String matchMention(String commentId) {
        return matchEntry(commentId) + """
            MATCH (e)<-[:MENTIONED_IN]-(m:Mention)-[:MENTIONS]->(:MoeraNode {name: $mentionedName})
            """;
    }

    public Set<String> findAll(String nodeName, String postingId, String commentId) {
        return database.tx().run(
            matchEntry(commentId) + """
            MATCH (e)<-[:MENTIONED_IN]-(:Mention)-[:MENTIONS]->(n:MoeraNode)
            RETURN n.name AS name
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "commentId", commentId
            )
        ).stream().map(record -> record.get("name").asString()).collect(Collectors.toSet());
    }

    public boolean exists(String nodeName, String postingId, String commentId, String mentionedName) {
        return database.tx().run(
            "RETURN EXISTS { " + matchMention(commentId) + "} AS exists",
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "commentId", commentId,
                "mentionedName", mentionedName
            )
        ).single().get("exists").asBoolean();
    }

    public void add(String nodeName, String postingId, String commentId, String mentionedName, long createdAt) {
        database.tx().run(
            matchEntry(commentId) + """
            MATCH (n:MoeraNode {name: $mentionedName})
            MERGE (e)<-[:MENTIONED_IN]-(m:Mention)-[:MENTIONS]->(n)
                ON CREATE SET m.createdAt = $createdAt
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "commentId", commentId,
                "mentionedName", mentionedName,
                "createdAt", createdAt
            )
        );
    }

    public void delete(String nodeName, String postingId, String commentId, String mentionedName, long receivedAt) {
        database.tx().run(
            matchMention(commentId) + """
            WHERE m.createdAt <= $receivedAt
            DETACH DELETE m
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

}
