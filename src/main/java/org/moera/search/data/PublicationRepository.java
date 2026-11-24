package org.moera.search.data;

import java.util.List;

import jakarta.inject.Inject;

import org.neo4j.driver.Values;
import org.springframework.stereotype.Component;

@Component
public class PublicationRepository {

    @Inject
    private Database database;

    public boolean exists(String nodeName, String postingId, String publisherName, String storyId) {
        return database.tx().run(
            """
            RETURN EXISTS {
                MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})
                      <-[:CONTAINS]-(pb:Publication {storyId: $storyId})
                      -[:PUBLISHED_IN]->(:MoeraNode {name: $publisherName})
            } AS exists
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "publisherName", publisherName,
                "storyId", storyId
            )
        ).single().get("exists").asBoolean();
    }

    public void addPublication(
        String nodeName, String postingId, String publisherName, String feedName, String storyId, long publishedAt
    ) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(p:Posting {id: $postingId}),
                  (r:MoeraNode {name: $publisherName})
            MERGE (r)<-[:PUBLISHED_IN]-(pb:Publication {feedName: $feedName, storyId: $storyId})-[:CONTAINS]->(p)
                ON CREATE
                    SET pb.publishedAt = $publishedAt
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "publisherName", publisherName,
                "feedName", feedName,
                "storyId", storyId,
                "publishedAt", publishedAt
            )
        );
    }

    public void deletePublications(String nodeName, String postingId, String publisherName, String storyId) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})
                  <-[:CONTAINS]-(pb:Publication)-[:PUBLISHED_IN]->(:MoeraNode {name: $publisherName})
            WHERE $storyId IS NULL OR pb.storyId = $storyId
            DETACH DELETE pb
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "publisherName", publisherName,
                "storyId", storyId
            )
        );
    }

    public void deleteAllPublications(String nodeName, String postingId) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})<-[:CONTAINS]-(pb:Publication)
            DETACH DELETE pb
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId
            )
        );
    }

    public List<String> getPublishers(String nodeName, String postingId, String feedName) {
        return database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})
                  <-[:CONTAINS]-(:Publication {feedName: $feedName})-[:PUBLISHED_IN]->(n:MoeraNode)
            RETURN n.name AS name
            """,
            Values.parameters(
                "nodeName", nodeName,
                "postingId", postingId,
                "feedName", feedName
            )
        ).stream().map(r -> r.get("name").asString()).toList();
    }

}
