package org.moera.search.rest;

import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.function.Supplier;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.moera.lib.node.types.Scope;
import org.moera.search.auth.RequestContext;
import org.moera.search.data.Database;
import org.moera.search.data.NodeRepository;
import org.neo4j.driver.GraphDatabase;
import org.neo4j.driver.TransactionContext;
import org.springframework.context.MessageSource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class RecommendationNodeControllerTest {

    private static final String URL = "/moera/api/recommendations/nodes/excluded/{nodeName}";

    private final RequestContext context = new RequestContext();
    private final Database database = mock(Database.class);

    @Test
    void requiresFeedUpdateAccess() throws Exception {
        var mvc = createMvc();
        mvc.perform(get(URL, "source_0")).andExpect(status().isForbidden());
        context.setClientName("reader_0");
        context.setClientScope(Scope.IDENTIFY.getMask());
        mvc.perform(get(URL, "source_0")).andExpect(status().isForbidden());
        context.setClientScope(Scope.VIEW_FEEDS.getMask());
        mvc.perform(get(URL, "source_0")).andExpect(status().isForbidden());
    }

    @Test
    @EnabledIfSystemProperty(named = "neo4j.test.uri", matches = ".+")
    void reportsExclusionForCurrentClientOnly() throws Exception {
        try (var driver = GraphDatabase.driver(System.getProperty("neo4j.test.uri"));
             var session = driver.session();
             var tx = session.beginTransaction()) {
            tx.run("""
                CREATE (:MoeraNode {name: 'source_0'}), (:MoeraNode {name: 'reader_0'}), (:MoeraNode {name: 'other_0'})
                """).consume();
            when(database.tx()).thenReturn(mock(TransactionContext.class, delegatesTo(tx)));
            when(database.read(any())).thenAnswer(call -> call.<Supplier<?>>getArgument(0).get());
            doAnswer(call -> {
                call.<Runnable>getArgument(0).run();
                return null;
            }).when(database).writeNoResult(any());

            var mvc = createMvc();
            context.setClientName("reader_0");
            context.setClientScope(Scope.UPDATE_FEEDS.getMask());
            mvc.perform(get(URL, "missing_0"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("not-found"));
            mvc.perform(get(URL, "source_0")).andExpect(jsonPath("$.excluded").value(false));

            mvc.perform(post(URL, "source_0")).andExpect(status().isOk());
            mvc.perform(get(URL, "source_0")).andExpect(jsonPath("$.excluded").value(true));
            context.setClientName("other_0");
            mvc.perform(get(URL, "source_0")).andExpect(jsonPath("$.excluded").value(false));

            context.setClientName("reader_0");
            mvc.perform(delete(URL, "source_0")).andExpect(status().isOk());
            mvc.perform(get(URL, "source_0")).andExpect(jsonPath("$.excluded").value(false));
        }
    }

    private MockMvc createMvc() {
        var nodes = new NodeRepository();
        ReflectionTestUtils.setField(nodes, "database", database);
        var controller = new RecommendationNodeController();
        ReflectionTestUtils.setField(controller, "requestContext", context);
        ReflectionTestUtils.setField(controller, "database", database);
        ReflectionTestUtils.setField(controller, "nodeRepository", nodes);
        var advice = new ExceptionsControllerAdvice();
        ReflectionTestUtils.setField(advice, "messageSource", mock(MessageSource.class));
        return MockMvcBuilders.standaloneSetup(controller).setControllerAdvice(advice).build();
    }

}
