package org.moera.search.rest;

import static org.hamcrest.Matchers.contains;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.function.Supplier;

import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.moera.lib.node.types.Scope;
import org.moera.search.auth.RequestContext;
import org.moera.search.data.CachePopularPostingsRepository;
import org.moera.search.data.Database;
import org.moera.search.data.PostingRepository;
import org.moera.search.scanner.ingest.SheriffIngest;
import org.neo4j.driver.GraphDatabase;
import org.neo4j.driver.TransactionContext;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.ObjectMapper;

@EnabledIfSystemProperty(named = "neo4j.test.uri", matches = ".+")
class RecommendationPostingControllerTest {

    @ParameterizedTest
    @CsvSource({"postings, false", "postings/reading, false", "postings/commenting, false", "postings, true"})
    void filtersBeforeLimitAndKeepsUnknownLanguages(String path, boolean identified) throws Exception {
        try (var driver = GraphDatabase.driver(System.getProperty("neo4j.test.uri"));
             var session = driver.session();
             var tx = session.beginTransaction()) {
            tx.run(
                """
                CREATE (source:MoeraNode {name: 'source_0'}), (:MoeraNode {name: 'reader_0'}), (machine:Machine)
                WITH source, machine
                UNWIND [{id: 'pl', score: 5}, {id: 'uk', score: 4}, {id: 'en', score: 3},
                        {id: 'ru', score: 2}, {id: 'missing', score: 1}] AS item
                CREATE (source)<-[:SOURCE]-(p:Posting {id: item.id, advertising: 0.1, popularity: item.score,
                    readPopularity: item.score, commentPopularity: item.score, recommendationOrder: item.score})
                    -[:OWNER]->(source)
                SET p.language = CASE WHEN item.id <> 'missing' THEN item.id END
                WITH p, machine WHERE p.id IN ['pl', 'ru']
                CREATE (machine)<-[:DONE_BY]-(:Favor)-[:DONE_TO]->(p)
                """
            ).consume();
            var database = mock(Database.class);
            when(database.tx()).thenReturn(mock(TransactionContext.class, delegatesTo(tx)));
            when(database.read(any())).thenAnswer(call -> call.<Supplier<?>>getArgument(0).get());
            when(database.write(any())).thenAnswer(call -> call.<Supplier<?>>getArgument(0).get());
            var mvc = createMvc(database, identified);
            var url = "/moera/api/recommendations/" + path;

            mvc.perform(get(url).param("limit", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].postingId").value(contains("pl")));
            mvc.perform(get(url).param("languages", "ru,en").param("limit", "3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].postingId").value(identified
                    ? contains("ru", "en", "missing")
                    : contains("en", "ru", "missing")));
            mvc.perform(get(url).param("languages", "he"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].postingId").value(contains("missing")));
            mvc.perform(get(url).param("languages", " EN, ,en ").param("limit", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].postingId").value(contains("en")));
            mvc.perform(get(url).param("languages", "").param("limit", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].postingId").value(contains("pl")));
        }
    }

    private MockMvc createMvc(Database database, boolean identified) {
        var context = new RequestContext();
        if (identified) {
            context.setClientScope(Scope.IDENTIFY.getMask());
            context.setClientName("reader_0");
        }
        var postings = new PostingRepository();
        ReflectionTestUtils.setField(postings, "database", database);
        var cache = new CachePopularPostingsRepository();
        ReflectionTestUtils.setField(cache, "database", database);
        ReflectionTestUtils.setField(cache, "objectMapper", new ObjectMapper());
        var controller = new RecommendationPostingController();
        ReflectionTestUtils.setField(controller, "requestContext", context);
        ReflectionTestUtils.setField(controller, "database", database);
        ReflectionTestUtils.setField(controller, "postingRepository", postings);
        ReflectionTestUtils.setField(controller, "cachePopularPostingsRepository", cache);
        ReflectionTestUtils.setField(controller, "sheriffIngest", new SheriffIngest());
        return MockMvcBuilders.standaloneSetup(controller).build();
    }

}
