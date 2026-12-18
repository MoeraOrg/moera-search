package org.moera.search.data;

import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import jakarta.inject.Inject;

import org.moera.lib.node.types.BlockedOperation;
import org.moera.lib.node.types.WhoAmI;
import org.moera.search.Workload;
import org.neo4j.driver.Values;
import org.springframework.stereotype.Component;

@Component
public class NodeRepository {

    private static final int POSTING_ACTIVITY_DECAY_HOURS = 90 * 24;

    @Inject
    private Database database;

    public boolean exists(String name) {
        return database.tx().run(
            """
            RETURN EXISTS {
                MATCH (:MoeraNode {name: $name})
            } AS exists
            """,
            Values.parameters("name", name)
        ).single().get("exists").asBoolean();
    }

    public void createName(String name) {
        database.tx().run(
            """
            MERGE (n:MoeraNode {name: $name})
            """,
            Values.parameters("name", name)
        );
    }

    public void updateName(String name, WhoAmI whoAmI) {
        database.tx().run(
            """
            MATCH (n:MoeraNode {name: $name})
            SET n.fullName = $fullName, n.sourceUri = $sourceUri, n.title = $title
            WITH n
            MATCH (n)<-[:SOURCE]-(p:Posting)
            """ + RecommendationOrder.SET,
            Values.parameters(
                "name", name,
                "fullName", whoAmI.getFullName(),
                "sourceUri", whoAmI.getSourceUri(),
                "title", whoAmI.getTitle()
            )
        );
    }

    public void rescanName(String name) {
        database.tx().run(
            """
            MATCH (n:MoeraNode {name: $name})
            SET n.scanProfile = null
            """,
            Values.parameters("name", name)
        );
    }

    public void addAvatar(String name, String mediaFileId, String shape) {
        database.tx().run(
            """
            MATCH (n:MoeraNode {name: $name}), (mf:MediaFile {id: $mediaFileId})
            CREATE (n)-[:AVATAR {shape: $shape}]->(mf)
            """,
            Values.parameters(
                "name", name,
                "mediaFileId", mediaFileId,
                "shape", shape
            )
        );
    }

    public void removeAvatar(String name) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $name})-[a:AVATAR]->()
            DELETE a
            """,
            Values.parameters("name", name)
        );
    }

    public List<String> findNamesToScan(int limit) {
        return database.tx().run(
            """
            MATCH (n:MoeraNode)
            WHERE n.scanProfile IS NULL AND NOT (n)<-[:SCANS]-(:Job)
            LIMIT $limit
            RETURN n.name AS name
            """,
            Values.parameters("limit", limit)
        ).list(r -> r.get("name").asString());
    }

    public void assignScanJob(String name, UUID jobId) {
        database.tx().run(
            """
            MATCH (n:MoeraNode {name: $name}), (j:Job {id: $jobId})
            MERGE (n)<-[:SCANS]-(j)
            """,
            Values.parameters(
                "name", name,
                "jobId", jobId.toString()
            )
        );
    }

    public void scanSucceeded(String name) {
        database.tx().run(
            """
            MATCH (n:MoeraNode {name: $name})
            SET n.scanProfile = true, n.profileScannedAt = $now
            """,
            Values.parameters(
                "name", name,
                "now", Instant.now().toEpochMilli()
            )
        );
    }

    public void scanFailed(String name) {
        database.tx().run(
            """
            MATCH (n:MoeraNode {name: $name})
            SET n.scanProfile = false, n.profileScannedAt = $now
            """,
            Values.parameters(
                "name", name,
                "now", Instant.now().toEpochMilli()
            )
        );
    }

    public void subscribed(String name, String subscriberId) {
        database.tx().run(
            """
            MATCH (n:MoeraNode {name: $name})
            SET n.subscriberId = $subscriberId
            """,
            Values.parameters(
                "name", name,
                "subscriberId", subscriberId
            )
        );
    }

    public void scanPeopleSucceeded(String name) {
        database.tx().run(
            """
            MATCH (n:MoeraNode {name: $name})
            SET n.scanPeople = true, n.peopleScannedAt = $now
            """,
            Values.parameters(
                "name", name,
                "now", Instant.now().toEpochMilli()
            )
        );
    }

    public void scanPeopleFailed(String name) {
        database.tx().run(
            """
            MATCH (n:MoeraNode {name: $name})
            SET n.scanPeople = false, n.peopleScannedAt = $now
            """,
            Values.parameters(
                "name", name,
                "now", Instant.now().toEpochMilli()
            )
        );
    }

    public void addFriendship(String name, String peerName) {
        database.tx().run(
            """
            MATCH (n:MoeraNode {name: $name}), (p:MoeraNode {name: $peerName})
            MERGE (n)-[:FRIEND]->(p)
            """,
            Values.parameters(
                "name", name,
                "peerName", peerName
            )
        );
    }

    public void deleteFriendship(String name, String peerName) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $name})-[f:FRIEND]->(:MoeraNode {name: $peerName})
            DELETE f
            """,
            Values.parameters(
                "name", name,
                "peerName", peerName
            )
        );
    }

    public void addSubscription(String name, String peerName, String feedName) {
        database.tx().run(
            """
            MATCH (n:MoeraNode {name: $name}), (p:MoeraNode {name: $peerName})
            MERGE (n)-[:SUBSCRIBED {feedName: $feedName}]->(p)
            """,
            Values.parameters(
                "name", name,
                "peerName", peerName,
                "feedName", feedName
            )
        );
    }

    public void deleteSubscription(String name, String peerName, String feedName) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $name})-[s:SUBSCRIBED {feedName: $feedName}]->(:MoeraNode {name: $peerName})
            DELETE s
            """,
            Values.parameters(
                "name", name,
                "peerName", peerName,
                "feedName", feedName
            )
        );
    }

    public void addBlocks(String name, String peerName, BlockedOperation blockedOperation) {
        database.tx().run(
            """
            MATCH (n:MoeraNode {name: $name}), (p:MoeraNode {name: $peerName})
            MERGE (n)-[:BLOCKS {blockedOperation: $blockedOperation}]->(p)
            """,
            Values.parameters(
                "name", name,
                "peerName", peerName,
                "blockedOperation", blockedOperation.getValue()
            )
        );
    }

    public void deleteBlocks(String name, String peerName, BlockedOperation blockedOperation) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $name})
                  -[b:BLOCKS {blockedOperation: $blockedOperation}]->
                  (:MoeraNode {name: $peerName})
            DELETE b
            """,
            Values.parameters(
                "name", name,
                "peerName", peerName,
                "blockedOperation", blockedOperation.getValue()
            )
        );
    }

    public List<String> findNamesForCloseToUpdate(int limit) {
        return database.tx().run(
            """
            MATCH (n:MoeraNode)
            WHERE n.closeToUpdatedAt IS NULL OR n.closeToUpdatedAt < $deadline
            ORDER BY n.closeToUpdatedAt ASC
            LIMIT $limit
            RETURN n.name AS name
            """,
            Values.parameters(
                "deadline", Instant.now().minus(Workload.CLOSE_TO_UPDATE_PERIOD).toEpochMilli(),
                "limit", limit
            )
        ).stream().map(r -> r.get("name").asString()).toList();
    }

    public void closeToUpdated(String name) {
        database.tx().run(
            """
            MERGE (n:MoeraNode {name: $name})
            SET n.closeToUpdatedAt = $now
            """,
            Values.parameters(
                "name", name,
                "now", Instant.now().toEpochMilli()
            )
        );
    }

    public record CloseNode(String name, boolean isFriend, boolean isSubscribed, List<Favor> favors) {
    }

    public void linkCloseNodes(String name) {
        database.tx().run(
            """
            MATCH (n:MoeraNode {name: $name})-[:FRIEND|SUBSCRIBED]->{1,2}(m:MoeraNode)
            WHERE n <> m
            WITH DISTINCT n, m
            MERGE (n)-[c:CLOSE_TO]->(m)
                ON CREATE
                    SET c.distance = 2.0, c.updatedAt = 0
            """,
            Values.parameters("name", name)
        );
    }

    public List<CloseNode> findCloseNodes(String name, int limit, int favorLimit) {
        return database.tx().run(
            """
            MATCH (n:MoeraNode {name: $name})-[c:CLOSE_TO]->(m:MoeraNode)
            WHERE c.updatedAt <= $before
            LIMIT $limit
            RETURN
                m.name AS name,
                EXISTS((n)-[:FRIEND]->(m)) AS isFriend,
                EXISTS((n)-[:SUBSCRIBED]->(m)) AS isSubscribed,
                COLLECT {
                    MATCH (n)<-[:DONE_BY]-(f:Favor)-[:DONE_TO]->(m)
                    LIMIT $favorLimit
                    RETURN f
                } AS favors
            """,
            Values.parameters(
                "name", name,
                "before", Instant.now().minus(Workload.CLOSE_TO_UPDATE_PERIOD).toEpochMilli(),
                "limit", limit,
                "favorLimit", favorLimit
            )
        )
            .stream()
            .map(r -> new CloseNode(
                r.get("name").asString(),
                r.get("isFriend").asBoolean(),
                r.get("isSubscribed").asBoolean(),
                r.get("favors").asList(v -> new Favor(v.asNode()), Collections.emptyList())
            ))
            .toList();
    }

    public void setDistance(String name, String peerName, float distance) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $name})-[c:CLOSE_TO]->(:MoeraNode {name: $peerName})
            SET c.distance = $distance, c.updatedAt = $now
            """,
            Values.parameters(
                "name", name,
                "peerName", peerName,
                "distance", distance,
                "now", Instant.now().toEpochMilli()
            )
        );
    }

    public void deleteCloseTo(String name, String peerName) {
        database.tx().run(
            """
            MATCH (:MoeraNode {name: $name})-[c:CLOSE_TO]->(:MoeraNode {name: $peerName})
            DELETE c
            """,
            Values.parameters(
                "name", name,
                "peerName", peerName
            )
        );
    }

    public List<String> findNamesForCloseToCleanup(int limit) {
        return database.tx().run(
            """
            MATCH (n:MoeraNode)
            WHERE n.closeToCleanedUpAt IS NULL OR n.closeToCleanedUpAt < $deadline
            ORDER BY n.closeToCleanedUpAt ASC
            LIMIT $limit
            RETURN n.name AS name
            """,
            Values.parameters(
                "deadline", Instant.now().minus(Workload.CLOSE_TO_CLEANUP_PERIOD).toEpochMilli(),
                "limit", limit
            )
        ).stream().map(r -> r.get("name").asString()).toList();
    }

    public void closeToCleanedUp(String name) {
        database.tx().run(
            """
            MERGE (n:MoeraNode {name: $name})
            SET n.closeToCleanedUpAt = $now
            """,
            Values.parameters(
                "name", name,
                "now", Instant.now().toEpochMilli()
            )
        );
    }

    public void cleanupCloseTo(String name) {
        database.tx().run(
            """
            MATCH (n:MoeraNode {name: $name})-[c:CLOSE_TO]->(m:MoeraNode)
            WHERE NOT EXISTS {
                MATCH (n)-[:FRIEND|SUBSCRIBED]->{1,2}(m)
            }
            DELETE c
            """,
            Values.parameters("name", name)
        );
    }

    public boolean isScannedTimeline(String name) {
        return database.tx().run(
            """
            OPTIONAL MATCH (n:MoeraNode {name: $name})
            RETURN n.scanTimeline IS NOT NULL AS scan
            """,
            Values.parameters("name", name)
        ).single().get("scan").asBoolean();
    }

    public void scanTimelineSucceeded(String name) {
        database.tx().run(
            """
            MATCH (n:MoeraNode {name: $name})
            SET n.scanTimeline = true, n.timelineScannedAt = $now
            """,
            Values.parameters(
                "name", name,
                "now", Instant.now().toEpochMilli()
            )
        );
    }

    public void scanTimelineFailed(String name) {
        database.tx().run(
            """
            MATCH (n:MoeraNode {name: $name})
            SET n.scanTimeline = false, n.timelineScannedAt = $now
            """,
            Values.parameters(
                "name", name,
                "now", Instant.now().toEpochMilli()
            )
        );
    }

    public boolean isScannedSheriff(String name) {
        return database.tx().run(
            """
            OPTIONAL MATCH (n:MoeraNode {name: $name})
            RETURN n.scanSheriff IS NOT NULL AS scan
            """,
            Values.parameters("name", name)
        ).single().get("scan").asBoolean();
    }

    public boolean isScanSheriffSucceeded(String name) {
        return database.tx().run(
            """
            OPTIONAL MATCH (n:MoeraNode {name: $name})
            RETURN n.scanSheriff IS NOT NULL AND n.scanSheriff = true AS scan
            """,
            Values.parameters("name", name)
        ).single().get("scan").asBoolean();
    }

    public void scanSheriffSucceeded(String name) {
        database.tx().run(
            """
            MATCH (n:MoeraNode {name: $name})
            SET n.scanSheriff = true, n.sheriffScannedAt = $now
            """,
            Values.parameters(
                "name", name,
                "now", Instant.now().toEpochMilli()
            )
        );
    }

    public void scanSheriffFailed(String name) {
        database.tx().run(
            """
            MATCH (n:MoeraNode {name: $name})
            SET n.scanSheriff = false, n.sheriffScannedAt = $now
            """,
            Values.parameters(
                "name", name,
                "now", Instant.now().toEpochMilli()
            )
        );
    }

    public void sheriffMark(String sheriffName, String name) {
        database.tx().run(
            """
            MATCH (n:MoeraNode {name: $name})
            WHERE n.sheriffMarks IS NULL OR NOT ($sheriffName IN n.sheriffMarks)
            SET n.sheriffMarks = CASE
                WHEN n.sheriffMarks IS NULL THEN [$sheriffName]
                ELSE n.sheriffMarks + [$sheriffName]
            END
            """,
            Values.parameters(
                "sheriffName", sheriffName,
                "name", name
            )
        );
    }

    public void sheriffUnmark(String sheriffName, String name) {
        database.tx().run(
            """
            MATCH (n:MoeraNode {name: $name})
            WHERE n.sheriffMarks IS NOT NULL AND $sheriffName IN n.sheriffMarks
            SET n.sheriffMarks = [mark IN n.sheriffMarks WHERE mark <> $sheriffName]
            """,
            Values.parameters(
                "sheriffName", sheriffName,
                "name", name
            )
        );
    }

    public void sheriffMarkOwner(String sheriffName, String name) {
        database.tx().run(
            """
            MATCH (n:MoeraNode {name: $name})
            WHERE n.ownerSheriffMarks IS NULL OR NOT ($sheriffName IN n.ownerSheriffMarks)
            SET n.ownerSheriffMarks = CASE
                WHEN n.ownerSheriffMarks IS NULL THEN [$sheriffName]
                ELSE n.ownerSheriffMarks + [$sheriffName]
            END
            """,
            Values.parameters(
                "sheriffName", sheriffName,
                "name", name
            )
        );
    }

    public void sheriffUnmarkOwner(String sheriffName, String name) {
        database.tx().run(
            """
            MATCH (n:MoeraNode {name: $name})
            WHERE n.ownerSheriffMarks IS NOT NULL AND $sheriffName IN n.ownerSheriffMarks
            SET n.ownerSheriffMarks = [mark IN n.ownerSheriffMarks WHERE mark <> $sheriffName]
            """,
            Values.parameters(
                "sheriffName", sheriffName,
                "name", name
            )
        );
    }

    public Optional<Boolean> getRecommendationExclusion(String name, String peerName) {
        return database.tx().run(
            """
            MATCH (p:MoeraNode {name: $peerName})
            RETURN EXISTS {
                MATCH (:MoeraNode {name: $name})-[:DONT_RECOMMEND]->(p)
            } AS excluded
            """,
            Values.parameters(
                "name", name,
                "peerName", peerName
            )
        ).stream().map(record -> record.get("excluded").asBoolean()).findFirst();
    }

    public void addDontRecommend(String name, String peerName) {
        database.tx().run(
            """
            MATCH (n:MoeraNode {name: $name}), (p:MoeraNode {name: $peerName})
            MERGE (n)-[:DONT_RECOMMEND]->(p)
            """,
            Values.parameters(
                "name", name,
                "peerName", peerName
            )
        );
    }

    public void deleteDontRecommend(String name, String peerName) {
        database.tx().run(
            """
            MATCH (n:MoeraNode {name: $name})-[d:DONT_RECOMMEND]->(p:MoeraNode {name: $peerName})
            DELETE d
            """,
            Values.parameters(
                "name", name,
                "peerName", peerName
            )
        );
    }

    public void updateActivity(int limit) {
        database.tx().run(
            """
            MATCH (n:MoeraNode)
            WHERE n.activityUpdatedAt IS NULL OR n.activityUpdatedAt < $deadline
            ORDER BY n.activityUpdatedAt ASC
            LIMIT $limit
            WITH n
            MATCH (n)<-[:SOURCE]-(p:Posting)
            WHERE p.createdAt > $bottom
            WITH n, (1.0 - (toFloat($now - p.createdAt * 1000) / 3600000 / $decayHours)^2) AS rest
            WITH n, sum(rest) AS activity
            SET n.activity = activity, n.activityUpdatedAt = $now
            """,
            Values.parameters(
                "deadline", Instant.now().minus(Workload.ACTIVITY_UPDATE_PERIOD).toEpochMilli(),
                "limit", limit,
                "bottom", Instant.now().minus(Duration.ofHours(POSTING_ACTIVITY_DECAY_HOURS)).getEpochSecond(),
                "decayHours", POSTING_ACTIVITY_DECAY_HOURS,
                "now", Instant.now().toEpochMilli()
            )
        );
    }

}
