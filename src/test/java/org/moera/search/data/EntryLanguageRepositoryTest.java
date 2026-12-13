package org.moera.search.data;

import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.neo4j.driver.TransactionContext;
import org.neo4j.driver.Values;
import org.springframework.test.util.ReflectionTestUtils;

class EntryLanguageRepositoryTest {

    private final PostingRepository postingRepository = new PostingRepository();
    private final CommentRepository commentRepository = new CommentRepository();
    private final TransactionContext tx = mock(TransactionContext.class);

    @BeforeEach
    void setUp() {
        var database = mock(Database.class);
        when(database.tx()).thenReturn(tx);
        ReflectionTestUtils.setField(postingRepository, "database", database);
        ReflectionTestUtils.setField(commentRepository, "database", database);
    }

    @Test
    void postingLanguageIsBoundAsAQueryParameter() {
        postingRepository.setLanguage("source_0", "posting-id", "pl");

        verify(tx).run(contains("SET p.language = $language"), eq(Values.parameters(
            "nodeName", "source_0",
            "postingId", "posting-id",
            "language", "pl"
        )));
    }

    @Test
    void commentLanguageIsBoundAsAQueryParameter() {
        commentRepository.setLanguage("source_0", "posting-id", "comment-id", "he");

        verify(tx).run(contains("SET c.language = $language"), eq(Values.parameters(
            "nodeName", "source_0",
            "postingId", "posting-id",
            "commentId", "comment-id",
            "language", "he"
        )));
    }

}
