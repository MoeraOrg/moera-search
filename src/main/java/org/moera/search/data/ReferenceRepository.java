package org.moera.search.data;

import java.util.Set;
import java.util.stream.Collectors;
import jakarta.inject.Inject;

import org.moera.search.util.PostingLocation;
import org.neo4j.driver.Values;
import org.springframework.stereotype.Component;

@Component
public class ReferenceRepository {

    private static final String MATCH_POSTINGS = """
        MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(source:Posting {id: $postingId})
        MATCH (:MoeraNode {name: $referencedNodeName})<-[:SOURCE]-(target:Posting {id: $referencedPostingId})
        """;

    private static final String MATCH_REFERENCE = MATCH_POSTINGS + """
        MATCH (source)<-[:REFERRED_IN]-(r:Reference)-[:REFERS]->(target)
        """;

    @Inject
    private Database database;

    public Set<PostingLocation> findAll(String nodeName, String postingId) {
        return database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})
                  <-[:REFERRED_IN]-(:Reference)-[:REFERS]->(target:Posting)-[:SOURCE]->(n:MoeraNode)
            RETURN n.name AS nodeName, target.id AS postingId
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId
            )
        ).stream().map(record -> new PostingLocation(
            record.get("nodeName").asString(), record.get("postingId").asString()
        )).collect(Collectors.toSet());
    }

    public boolean exists(String nodeName, String postingId, String referencedNodeName, String referencedPostingId) {
        return database.tx().run(
            "RETURN EXISTS { " + MATCH_REFERENCE + "} AS exists",
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "referencedNodeName", referencedNodeName,
                "referencedPostingId", referencedPostingId
            )
        ).single().get("exists").asBoolean();
    }

    public void add(
        String nodeName, String postingId, String referencedNodeName, String referencedPostingId, long createdAt
    ) {
        database.tx().run(
            MATCH_POSTINGS + """
            MERGE (source)<-[:REFERRED_IN]-(r:Reference)-[:REFERS]->(target)
                ON CREATE SET r.createdAt = $createdAt
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "referencedNodeName", referencedNodeName,
                "referencedPostingId", referencedPostingId,
                "createdAt", createdAt
            )
        );
    }

    public void delete(
        String nodeName, String postingId, String referencedNodeName, String referencedPostingId, long receivedAt
    ) {
        database.tx().run(
            MATCH_REFERENCE + """
            WHERE r.createdAt <= $receivedAt
            DETACH DELETE r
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

}
