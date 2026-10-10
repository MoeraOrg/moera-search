package org.moera.search.scanner.updates;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.moera.search.data.Database;
import org.moera.search.data.FavorRepository;
import org.moera.search.data.PostingRepository;
import org.moera.search.data.PublicationRepository;
import org.moera.search.index.Index;
import org.moera.search.scanner.ingest.FavorIngest;
import org.moera.search.scanner.ingest.PostingIngest;
import org.neo4j.driver.Result;
import org.neo4j.driver.TransactionContext;
import org.neo4j.driver.Values;
import org.neo4j.driver.internal.InternalRecord;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class PublicationDeleteJobTest {

    private final PublicationDeleteJob job = new PublicationDeleteJob();
    private final RecordingDatabase database = new RecordingDatabase();
    private final RecordingIndex index = new RecordingIndex();
    private final PostingState postings = new PostingState();

    @BeforeEach
    void setUp() {
        var publicationRepository = new PublicationRepository();
        ReflectionTestUtils.setField(publicationRepository, "database", database);
        var favorRepository = new FavorRepository();
        ReflectionTestUtils.setField(favorRepository, "database", database);
        var favorIngest = new FavorIngest();
        ReflectionTestUtils.setField(favorIngest, "database", database);
        ReflectionTestUtils.setField(favorIngest, "favorRepository", favorRepository);
        var postingIngest = new PostingIngest();
        ReflectionTestUtils.setField(postingIngest, "database", database);
        ReflectionTestUtils.setField(postingIngest, "publicationRepository", publicationRepository);
        ReflectionTestUtils.setField(postingIngest, "favorIngest", favorIngest);
        ReflectionTestUtils.setField(postingIngest, "postingRepository", postings);
        ReflectionTestUtils.setField(postingIngest, "index", index);
        ReflectionTestUtils.setField(job, "postingIngest", postingIngest);
    }

    @Test
    void specifiedStoryScopesPublicationAndFavorDeletion() throws Exception {
        job.setParameters(
            """
            {"nodeName":"source", "postingId":"posting-id", "publisherName":"publisher", "storyId":"one-story"}
            """,
            new ObjectMapper()
        );

        job.execute();

        assertDeletionScope("one-story");
        assertIndexRefresh();
    }

    @Test
    void persistedJobWithoutStoryDeletesAllPublicationsAtPublisher() throws Exception {
        job.setParameters(
            """
            {"nodeName":"source", "postingId":"posting-id", "publisherName":"publisher"}
            """,
            new ObjectMapper()
        );

        job.execute();

        assertDeletionScope(null);
        assertIndexRefresh();
    }

    @Test
    void missingPostingSkipsPublicationDeletion() throws Exception {
        postings.present = false;
        job.setParameters(
            """
            {"nodeName":"source", "postingId":"posting-id", "publisherName":"publisher"}
            """,
            new ObjectMapper()
        );

        job.execute();

        assertThat(database.queries).isEmpty();
        assertThat(index.postingId).isNull();
    }

    private void assertDeletionScope(String storyId) {
        var expected = new HashMap<String, Object>();
        expected.put("nodeName", "source");
        expected.put("postingId", "posting-id");
        expected.put("publisherName", "publisher");
        expected.put("storyId", storyId);
        assertThat(database.queries).hasSize(4);
        assertThat(database.queries.get(0).cypher()).contains("DETACH DELETE f");
        assertThat(database.queries.get(1).cypher()).contains("DETACH DELETE pb");
        assertThat(database.queries.subList(0, 2)).allSatisfy(query -> {
            assertThat(query.cypher()).contains(
                "(:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})",
                "-[:PUBLISHED_IN]->(:MoeraNode {name: $publisherName})",
                "WHERE $storyId IS NULL OR pb.storyId = $storyId"
            );
            assertThat(query.parameters()).isEqualTo(expected);
        });
    }

    private void assertIndexRefresh() {
        assertThat(index.postingId).isEqualTo("posting-id");
        assertThat(index.publishers).containsExactly("remaining-publisher");
        assertThat(index.news).isEmpty();
    }

    private record CypherQuery(String cypher, Map<?, ?> parameters) {
    }

    private static class RecordingDatabase extends Database {

        private final List<CypherQuery> queries = new ArrayList<>();

        @Override
        public <T> T read(Supplier<T> callback) {
            return callback.get();
        }

        @Override
        public void writeNoResult(Runnable callback) {
            callback.run();
        }

        @Override
        public void readNoResult(Runnable callback) {
            callback.run();
        }

        @Override
        public TransactionContext tx() {
            return (TransactionContext) Proxy.newProxyInstance(
                TransactionContext.class.getClassLoader(),
                new Class<?>[]{TransactionContext.class},
                (proxy, method, args) -> {
                    if (!method.getName().equals("run")) {
                        throw new UnsupportedOperationException(method.getName());
                    }
                    var parameters = new HashMap<>((Map<?, ?>) args[1]);
                    queries.add(new CypherQuery((String) args[0], parameters));
                    return result(parameters);
                }
            );
        }

        private Result result(Map<?, ?> parameters) {
            return (Result) Proxy.newProxyInstance(
                Result.class.getClassLoader(),
                new Class<?>[]{Result.class},
                (proxy, method, args) -> {
                    if (!method.getName().equals("stream")) {
                        throw new UnsupportedOperationException(method.getName());
                    }
                    return "timeline".equals(parameters.get("feedName"))
                        ? Stream.of(new InternalRecord(List.of("name"), List.of(Values.value("remaining-publisher"))))
                        : Stream.empty();
                }
            );
        }

    }

    private static class PostingState extends PostingRepository {

        private boolean present = true;

        @Override
        public boolean exists(String nodeName, String postingId) {
            return present;
        }

    }

    private static class RecordingIndex extends Index {

        private String postingId;
        private List<String> publishers;
        private List<String> news;

        @Override
        public void updatePublishersByPostingId(String postingId, List<String> publishers, List<String> news) {
            this.postingId = postingId;
            this.publishers = publishers;
            this.news = news;
        }

    }

}
