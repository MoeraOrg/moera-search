package org.moera.search.data;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.moera.lib.node.types.SearchEntryInfo;
import org.neo4j.driver.Record;
import org.neo4j.driver.Values;
import org.neo4j.driver.internal.InternalNode;
import org.neo4j.driver.internal.InternalRecord;
import tools.jackson.databind.ObjectMapper;
import org.springframework.test.util.ReflectionTestUtils;

class EntryRepositoryPublishedAtTest {

    @Test
    void postingCopiesEarliestPublicationFromQueryResult() throws Exception {
        assertThat(buildSearchResult(record(120L, null)).getEarliestPublishedAt()).isEqualTo(120L);
    }

    @Test
    void commentHasNoEarliestPublicationEvenWhenItsPostingHasOne() throws Exception {
        assertThat(buildSearchResult(record(120L, "comment-id")).getEarliestPublishedAt()).isNull();
    }

    @Test
    void postingWithoutTimelinePublicationHasNoEarliestPublication() throws Exception {
        assertThat(buildSearchResult(record(null, null)).getEarliestPublishedAt()).isNull();
    }

    private Record record(Long publishedAt, String commentId) {
        var owner = new InternalNode(1, List.of("MoeraNode"), Map.of("name", Values.value("author")));
        var entry = new InternalNode(2, List.of("Entry"), Map.of(
            "bodyPreview", Values.value("{}"),
            "createdAt", Values.value(100L),
            "moment", Values.value(1000L),
            "viewPrincipal", Values.value("public")
        ));
        return new InternalRecord(
            List.of(
                "nodeName", "postingId", "commentId", "owner", "avatar", "avatarShape", "entry",
                "mediaPreview", "mediaPreviewNodeName", "mediaPreviewId", "mediaPreviewMimeType",
                "earliestPublishedAt"
            ),
            List.of(
                Values.value("source"), Values.value("posting-id"),
                commentId == null ? Values.NULL : Values.value(commentId), owner.asValue(),
                Values.NULL, Values.NULL, entry.asValue(), Values.NULL, Values.NULL, Values.NULL, Values.NULL,
                publishedAt == null ? Values.NULL : Values.value(publishedAt)
            )
        );
    }

    private SearchEntryInfo buildSearchResult(Record record) throws Exception {
        var repository = new EntryRepository();
        ReflectionTestUtils.setField(repository, "objectMapper", new ObjectMapper());
        Method builder = EntryRepository.class.getDeclaredMethod("buildSearchResult", Record.class);
        builder.setAccessible(true);
        return (SearchEntryInfo) builder.invoke(repository, record);
    }

}
