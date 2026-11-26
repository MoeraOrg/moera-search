MERGE (:Upgrade);
MATCH (u:Upgrade), (e:Entry)
WHERE e.revisionId IS NOT NULL AND e.body IS NULL
MERGE (u)-[rs:RESCAN]->(e)
    ON CREATE SET rs.force = false;
