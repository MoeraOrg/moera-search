package org.moera.search.data;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.moera.lib.node.types.PostingInfo;
import org.moera.lib.node.types.body.Body;
import org.neo4j.driver.Record;
import org.neo4j.driver.Result;
import org.neo4j.driver.TransactionContext;
import org.neo4j.driver.Value;
import org.neo4j.driver.Values;
import org.neo4j.driver.internal.InternalRecord;
import org.springframework.test.util.ReflectionTestUtils;

class PostingClassificationTest {

    private final PostingRepository repository = new PostingRepository();
    private final Database database = mock(Database.class);
    private final TransactionContext tx = mock(TransactionContext.class);
    private final List<Query> queries = new ArrayList<>();
    private final List<Record> records = new ArrayList<>();

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        ReflectionTestUtils.setField(repository, "database", database);
        when(database.tx()).thenReturn(tx);
        when(tx.run(anyString(), any(Value.class))).thenAnswer(call -> {
            queries.add(new Query(call.getArgument(0), call.getArgument(1, Value.class).asMap()));
            var result = mock(Result.class);
            when(result.list(any())).thenAnswer(map -> records.stream()
                .map((Function<Record, ?>) map.getArgument(0)).toList());
            return result;
        });
    }

    @Test
    void allRecommendationQueriesRequireNonNullProbabilityStrictlyBelowNinetyFivePercent() {
        repository.findPopular(null, List.of(), 20);
        repository.findReadPopular(null, List.of(), 20);
        repository.findCommentPopular(null, List.of(), 20);
        repository.findRecommended("client", "news", null, List.of(), 20);
        repository.findRecommendedByNobody("client", "news", null, List.of(), 20);

        assertThat(queries).hasSize(5).allSatisfy(query -> {
            assertThat(query.cypher()).contains("p.advertising IS NOT NULL", "p.advertising < 0.95");
            assertThat(query.cypher().indexOf("p.advertising < 0.95"))
                .isLessThan(query.cypher().indexOf("LIMIT $limit"));
        });
    }

    @Test
    void pendingSelectionUsesNewestFirstAndExcludesIncompleteImports() {
        repository.findUnclassified(30, null);

        assertThat(queries.getFirst().cypher()).contains("p.classifiedAt IS NULL", "ORDER BY p.createdAt DESC",
            "p.documentId IS NOT NULL", "p.revisionId IS NOT NULL");
        assertThat(queries.getFirst().parameters()).containsEntry("limit", 30L);
    }

    @Test
    void pendingSelectionCopiesClassificationVersionAndDefaultsMissingVersionToZero() {
        var keys = List.of("nodeName", "postingId", "documentId", "revisionId", "classificationVersion", "createdAt");
        records.add(new InternalRecord(keys, List.of(Values.value("node"), Values.value("first"),
            Values.value("document-1"), Values.value("revision"), Values.value(7L), Values.value(321L))));
        records.add(new InternalRecord(keys, List.of(Values.value("node"), Values.value("second"),
            Values.value("document-2"), Values.value("revision"), Values.NULL, Values.value(320L))));

        assertThat(repository.findUnclassified(30, null)).containsExactly(
            new PostingForClassification("node", "first", "document-1", "revision", 7, 321),
            new PostingForClassification("node", "second", "document-2", "revision", 0, 320)
        );
    }

    @Test
    void classificationWriteRequiresUnchangedSnapshot() {
        repository.classify(new PostingForClassification("node", "posting", "document", "revision", 123, 321),
            0.95, 456);

        var query = queries.getFirst();
        assertThat(query.cypher()).contains("p.classifiedAt IS NULL",
            "coalesce(p.classificationVersion, 0) = $classificationVersion",
            "p.documentId = $documentId", "p.revisionId = $revisionId");
        assertThat(query.cypher()).contains("SET p._classificationLock = true", "REMOVE p._classificationLock");
        assertThat(query.cypher().indexOf("REMOVE p._classificationLock")).isLessThan(query.cypher().indexOf("WHERE"));
        assertThat(query.parameters()).containsEntry("classificationVersion", 123L).containsEntry("advertising", 0.95)
            .containsEntry("classifiedAt", 456L);
        assertThat(query.cypher()).doesNotContain("scannedAt");
    }

    @Test
    void postingUpdatesAndHeadingUpdatesClearPreviousClassification() {
        var posting = new PostingInfo();
        posting.setBody(new Body());
        repository.fillPosting("node", "posting", posting);
        repository.setHeading("node", "posting", "new heading");

        assertThat(queries.getFirst().cypher()).contains("p.classifiedAt = null", "p.advertising = null",
            "p.classificationVersion = coalesce(p.classificationVersion, 0) + 1");
        assertThat(queries.getLast().cypher()).contains("p.classifiedAt = null", "p.advertising = null",
            "p.classificationVersion = coalesce(p.classificationVersion, 0) + 1");
    }

    @Test
    void resetAdvancesClassificationVersionWithoutChangingScanTimestamp() {
        repository.resetClassification("node", "posting");

        var query = queries.getFirst();
        assertThat(query.cypher()).contains("p.classificationVersion = coalesce(p.classificationVersion, 0) + 1",
            "p.classifiedAt = null", "p.advertising = null");
        assertThat(query.cypher()).doesNotContain("scannedAt");
        assertThat(query.parameters()).doesNotContainKey("now");
    }

    @Test
    void scanStatusUpdatesKeepUsualTimestampAndLeaveClassificationAlone() {
        repository.scanSucceeded("node", "posting");
        repository.scanFailed("node", "posting");

        assertThat(queries).hasSize(2).allSatisfy(query -> {
            assertThat(query.cypher()).contains("p.scannedAt = $now")
                .doesNotContain("classificationVersion", "classifiedAt", "advertising");
            assertThat(query.parameters()).containsKey("now");
        });
    }

    @Test
    void newPostingStartsWithZeroClassificationVersion() {
        repository.createPosting("node", "posting");

        assertThat(queries.getFirst().cypher()).contains("ON CREATE", "SET p.classificationVersion = 0");
    }

    private record Query(String cypher, Map<String, Object> parameters) {
    }

}
