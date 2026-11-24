package org.moera.search.data;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import jakarta.inject.Inject;

import org.neo4j.driver.Values;
import org.springframework.stereotype.Component;

@Component
public class JobRepository {

    @Inject
    private Database database;

    public List<PendingJob> findAllBefore(long before) {
        return database.tx().run(
            """
            MATCH (j:Job)
            WHERE j.waitUntil IS NULL OR j.waitUntil < $before
            RETURN j
            """,
            Values.parameters("before", before)
        ).stream().map(r -> new PendingJob(r.get("j").asNode())).toList();
    }

    public UUID create(String jobType, String jobKey, String parameters, String state) {
        UUID id = UUID.randomUUID();
        database.tx().run(
            """
            CREATE (:Job {id: $id, jobType: $jobType, jobKey: $jobKey, parameters: $parameters, state: $state})
            """,
            Values.parameters(
                "id", id.toString(),
                "jobType", jobType,
                "jobKey", jobKey,
                "parameters", parameters,
                "state", state
            )
        );

        return id;
    }

    public void updateState(UUID id, String state, int retries, Long waitUntil) {
        database.tx().run(
            """
            MATCH (j:Job {id: $id})
            SET j.state = $state, j.retries = $retries, j.waitUntil = $waitUntil
            """,
            Values.parameters(
                "id", id.toString(),
                "state", state,
                "retries", retries,
                "waitUntil", waitUntil
            )
        );
    }

    public void delete(UUID id) {
        database.tx().run(
            """
            MATCH (j:Job {id: $id})
            DETACH DELETE j
            """,
            Values.parameters("id", id.toString())
        );
    }

    public int countRunningByType(String jobType) {
        return database.tx().run(
            """
            MATCH (j:Job {jobType: $jobType})
            WHERE j.waitUntil IS NULL OR j.waitUntil >= $now
            RETURN count(j) AS count
            """,
            Values.parameters(
                "jobType", jobType,
                "now", Instant.now().minus(1, ChronoUnit.HOURS).toEpochMilli()
            )
        ).single().get("count").asInt();
    }

    public boolean keyExists(String jobKey) {
        return database.tx().run(
            """
            RETURN EXISTS {
                MATCH (j:Job {jobKey: $jobKey})
            } AS e
            """,
            Values.parameters("jobKey", jobKey)
        ).single().get("e").asBoolean();
    }

    public boolean keysByPrefixExist(String jobKeyPrefix) {
        return database.tx().run(
            """
            RETURN EXISTS {
                MATCH (j:Job WHERE j.jobKey STARTS WITH $jobKeyPrefix)
            } AS e
            """,
            Values.parameters("jobKeyPrefix", jobKeyPrefix)
        ).single().get("e").asBoolean();
    }

}
