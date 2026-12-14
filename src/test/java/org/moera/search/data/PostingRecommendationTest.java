package org.moera.search.data;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.moera.lib.node.types.RecommendedPostingInfo;
import org.neo4j.driver.GraphDatabase;
import org.neo4j.driver.TransactionContext;
import org.neo4j.driver.Values;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@EnabledIfSystemProperty(named = "neo4j.test.uri", matches = ".+")
class PostingRecommendationTest {

    @Test
    void recommendationsCountExternalSharesInTotalAndInTheLastDay() {
        var now = Instant.now();
        var old = now.minus(2, ChronoUnit.DAYS);
        try (var driver = GraphDatabase.driver(System.getProperty("neo4j.test.uri"));
             var session = driver.session();
             var tx = session.beginTransaction()) {
            tx.run(
                """
                CREATE (source:MoeraNode {name: 'source_0'}),
                       (author:MoeraNode {name: 'author_0'}),
                       (reader:MoeraNode {name: 'reader_0'}),
                       (machine:Machine),
                       (shared:Posting {id: 'shared', heading: 'Shared', language: 'en', advertising: 0.1, popularity: 2,
                                        readPopularity: 2, commentPopularity: 2, recommendationOrder: 2}),
                       (unshared:Posting {id: 'unshared', heading: 'Unshared', advertising: 0.1, popularity: 1,
                                          readPopularity: 1, commentPopularity: 1, recommendationOrder: 1}),
                       (shared)-[:SOURCE]->(source), (shared)-[:OWNER]->(author),
                       (unshared)-[:SOURCE]->(source), (unshared)-[:OWNER]->(author),
                       (machine)<-[:DONE_BY]-(:Favor)-[:DONE_TO]->(shared),
                       (machine)<-[:DONE_BY]-(:Favor)-[:DONE_TO]->(unshared),
                       (shared)<-[:CONTAINS]-(:Publication {feedName: 'timeline', publishedAt: $recentSeconds})
                           -[:PUBLISHED_IN]->(source),
                       (shared)<-[:CONTAINS]-(:Publication {feedName: 'timeline', publishedAt: $recentSeconds})
                           -[:PUBLISHED_IN]->(author),
                       (shared)<-[:CONTAINS]-(:Publication {feedName: 'news', publishedAt: $recentSeconds})
                           -[:PUBLISHED_IN]->(author),
                       (shared)<-[:CONTAINS]-(:Publication {feedName: 'news', publishedAt: $oldSeconds})
                           -[:PUBLISHED_IN]->(reader),
                       (source)<-[:SOURCE]-(recent:Posting)-[:OWNER]->(author),
                       (shared)<-[:REFERS]-(:Reference {createdAt: $recentMillis})-[:REFERRED_IN]->(recent),
                       (source)<-[:SOURCE]-(older:Posting)-[:OWNER]->(reader),
                       (shared)<-[:REFERS]-(:Reference {createdAt: $oldMillis})-[:REFERRED_IN]->(older),
                       (reader)<-[:SOURCE]-(own:Posting)-[:OWNER]->(source),
                       (shared)<-[:REFERS]-(:Reference {createdAt: $recentMillis})-[:REFERRED_IN]->(own)
                """,
                Values.parameters(
                    "recentSeconds", now.getEpochSecond(),
                    "recentMillis", now.toEpochMilli(),
                    "oldSeconds", old.getEpochSecond(),
                    "oldMillis", old.toEpochMilli()
                )
            ).consume();

            var database = mock(Database.class);
            when(database.tx()).thenReturn(mock(TransactionContext.class, delegatesTo(tx)));
            var repository = new PostingRepository();
            ReflectionTestUtils.setField(repository, "database", database);

            var objectMapper = new ObjectMapper();
            for (List<RecommendedPostingInfo> list : List.of(
                repository.findPopular(null, List.of("en"), 10),
                repository.findReadPopular(null, List.of(), 10),
                repository.findCommentPopular(null, List.of(), 10),
                repository.findRecommended("reader_0", "news", null, List.of(), 10),
                repository.findRecommendedByNobody("reader_0", "news", null, List.of(), 10)
            )) {
                JsonNode response = objectMapper.valueToTree(list);
                assertThat(response).extracting(post -> post.path("postingId").stringValue())
                    .containsExactly("shared", "unshared");
                assertThat(response.get(0).path("language").stringValue()).isEqualTo("en");
                assertThat(response.get(1).has("language")).isFalse();
                assertThat(response).extracting(post -> post.path("totalSharings").asInt(-1)).containsExactly(5, 0);
                assertThat(response).extracting(post -> post.path("lastDaySharings").asInt(-1)).containsExactly(3, 0);
            }
        }
    }

}
