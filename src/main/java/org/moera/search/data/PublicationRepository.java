package org.moera.search.data;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import jakarta.inject.Inject;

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
            Map.of(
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
            Map.of(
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
        var args = new HashMap<String, Object>();
        args.put("nodeName", nodeName);
        args.put("postingId", postingId);
        args.put("publisherName", publisherName);
        args.put("storyId", storyId);
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})
                  <-[:CONTAINS]-(pb:Publication)-[:PUBLISHED_IN]->(:MoeraNode {name: $publisherName})
            WHERE $storyId IS NULL OR pb.storyId = $storyId
            DETACH DELETE pb
            """,
            args
        );
    }

    public void deleteAllPublications(String nodeName, String postingId) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})<-[:CONTAINS]-(pb:Publication)
            DETACH DELETE pb
            """,
            Map.of(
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
            Map.of(
                "nodeName", nodeName,
                "postingId", postingId,
                "feedName", feedName
            )
        ).stream().map(r -> r.get("name").asString()).toList();
    }

}
