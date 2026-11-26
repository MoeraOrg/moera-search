package org.moera.search.rest.notification.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.moera.lib.node.types.SearchContentUpdateType;
import org.moera.lib.node.types.SearchPostingUpdate;
import org.moera.lib.node.types.notifications.SearchContentUpdatedNotification;
import org.moera.search.api.Feed;
import org.moera.search.data.PendingUpdate;
import org.moera.search.scanner.UpdateQueue;
import org.moera.search.scanner.ingest.NodeIngest;
import org.moera.search.scanner.updates.PostingAddUpdate;
import org.moera.search.scanner.updates.PostingDeleteUpdate;
import org.moera.search.scanner.updates.PublicationAddJob;
import org.moera.search.scanner.updates.PublicationAddUpdate;
import org.moera.search.scanner.updates.PublicationDeleteUpdate;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class SearchProcessorTest {

    private final SearchProcessor processor = new SearchProcessor();
    private final RecordingUpdateQueue updateQueue = new RecordingUpdateQueue();
    private final RecordingNodeIngest nodeIngest = new RecordingNodeIngest();

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(processor, "updateQueue", updateQueue);
        ReflectionTestUtils.setField(processor, "nodeIngest", nodeIngest);
    }

    @Test
    void originalTimelinePostingQueuesEachPublicationAfterPosting() {
        processor.searchContentUpdated(notification("source_0", Feed.TIMELINE, "first-story", 100L));
        processor.searchContentUpdated(notification("source_0", Feed.TIMELINE, "second-story", 200L));

        assertThat(updateQueue.updates).extracting(Object::getClass).containsExactly(
            PostingAddUpdate.class, PublicationAddUpdate.class, PostingAddUpdate.class, PublicationAddUpdate.class
        );
        assertThat(publications()).extracting(
            PublicationAddJob.Parameters::getNodeName,
            PublicationAddJob.Parameters::getPostingId,
            PublicationAddJob.Parameters::getPublisherName,
            PublicationAddJob.Parameters::getFeedName,
            PublicationAddJob.Parameters::getStoryId,
            PublicationAddJob.Parameters::getPublishedAt
        ).containsExactly(
            tuple("source_0", "posting-id", "source_0", "timeline", "first-story", 100L),
            tuple("source_0", "posting-id", "source_0", "timeline", "second-story", 200L)
        );
        assertThat(nodeIngest.names).isEmpty();
    }

    @Test
    void originalNewsPostingQueuesPublicationWithoutAddingPosting() {
        processor.searchContentUpdated(notification("source_0", Feed.NEWS, "news-story", 300L));

        assertThat(updateQueue.updates).hasSize(1).allSatisfy(update ->
            assertThat(update).isInstanceOf(PublicationAddUpdate.class)
        );
        assertThat(publications()).extracting(
            PublicationAddJob.Parameters::getPublisherName,
            PublicationAddJob.Parameters::getFeedName,
            PublicationAddJob.Parameters::getStoryId,
            PublicationAddJob.Parameters::getPublishedAt
        ).containsExactly(tuple("source_0", "news", "news-story", 300L));
        assertThat(nodeIngest.names).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"timeline", "news"})
    void foreignPostingQueuesPublicationAtSender(String feedName) {
        processor.searchContentUpdated(notification("publisher_0", feedName, "foreign-story", 400L));

        assertThat(updateQueue.updates).hasSize(1).allSatisfy(update ->
            assertThat(update).isInstanceOf(PublicationAddUpdate.class)
        );
        assertThat(publications()).extracting(
            PublicationAddJob.Parameters::getNodeName,
            PublicationAddJob.Parameters::getPostingId,
            PublicationAddJob.Parameters::getPublisherName,
            PublicationAddJob.Parameters::getFeedName,
            PublicationAddJob.Parameters::getStoryId,
            PublicationAddJob.Parameters::getPublishedAt
        ).containsExactly(tuple("source_0", "posting-id", "publisher_0", feedName, "foreign-story", 400L));
        assertThat(nodeIngest.names).containsExactly("source_0");
    }

    @ParameterizedTest
    @ValueSource(strings = {"source_0", "publisher_0"})
    void otherFeedsAreIgnored(String senderName) {
        processor.searchContentUpdated(notification(senderName, "custom", "custom-story", 500L));

        assertThat(updateQueue.updates).isEmpty();
        assertThat(nodeIngest.names).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"source_0", "publisher_0"})
    void deletionWithStoryQueuesOnlyThatPublication(String senderName) {
        var notification = notification(senderName, Feed.TIMELINE, "story-to-delete", 0L);
        notification.setUpdateType(SearchContentUpdateType.POSTING_DELETE);

        processor.searchContentUpdated(notification);

        assertThat(updateQueue.updates).hasSize(1);
        assertThat(updateQueue.updates.getFirst()).isInstanceOf(PublicationDeleteUpdate.class);
        var parameters = ((PublicationDeleteUpdate) updateQueue.updates.getFirst()).getJobParameters();
        assertThat(parameters.getNodeName()).isEqualTo("source_0");
        assertThat(parameters.getPostingId()).isEqualTo("posting-id");
        assertThat(parameters.getPublisherName()).isEqualTo(senderName);
        var serialized = new ObjectMapper().valueToTree(parameters);
        assertThat(serialized.get("storyId")).isNotNull();
        assertThat(serialized.get("storyId").asString()).isEqualTo("story-to-delete");
    }

    @ParameterizedTest
    @NullAndEmptySource
    void originalDeletionWithoutStoryQueuesEntirePosting(String storyId) {
        var notification = notification("source_0", Feed.TIMELINE, storyId, 0L);
        notification.setUpdateType(SearchContentUpdateType.POSTING_DELETE);

        processor.searchContentUpdated(notification);

        assertThat(updateQueue.updates).hasSize(1);
        assertThat(updateQueue.updates.getFirst()).isInstanceOf(PostingDeleteUpdate.class);
        var parameters = ((PostingDeleteUpdate) updateQueue.updates.getFirst()).getJobParameters();
        assertThat(parameters.getNodeName()).isEqualTo("source_0");
        assertThat(parameters.getPostingId()).isEqualTo("posting-id");
        assertThat(nodeIngest.names).isEmpty();
    }

    @ParameterizedTest
    @NullAndEmptySource
    void foreignDeletionWithoutStoryQueuesAllPublicationsAtSender(String storyId) {
        var notification = notification("publisher_0", Feed.TIMELINE, storyId, 0L);
        notification.setUpdateType(SearchContentUpdateType.POSTING_DELETE);

        processor.searchContentUpdated(notification);

        assertThat(updateQueue.updates).hasSize(1);
        assertThat(updateQueue.updates.getFirst()).isInstanceOf(PublicationDeleteUpdate.class);
        var parameters = ((PublicationDeleteUpdate) updateQueue.updates.getFirst()).getJobParameters();
        assertThat(parameters.getNodeName()).isEqualTo("source_0");
        assertThat(parameters.getPostingId()).isEqualTo("posting-id");
        assertThat(parameters.getPublisherName()).isEqualTo("publisher_0");
        assertThat(parameters.getStoryId()).isNull();
        assertThat(nodeIngest.names).containsExactly("source_0");
    }

    private SearchContentUpdatedNotification notification(
        String senderName, String feedName, String storyId, long publishedAt
    ) {
        var details = new SearchPostingUpdate();
        details.setNodeName("source_0");
        details.setPostingId("posting-id");
        details.setFeedName(feedName);
        details.setStoryId(storyId);
        details.setPublishedAt(publishedAt);

        var notification = new SearchContentUpdatedNotification();
        notification.setSenderNodeName(senderName);
        notification.setUpdateType(SearchContentUpdateType.POSTING_ADD);
        notification.setPostingUpdate(details);
        return notification;
    }

    private List<PublicationAddJob.Parameters> publications() {
        return updateQueue.updates.stream()
            .filter(PublicationAddUpdate.class::isInstance)
            .map(PublicationAddUpdate.class::cast)
            .map(PublicationAddUpdate::getJobParameters)
            .toList();
    }

    private static class RecordingUpdateQueue extends UpdateQueue {

        private final List<PendingUpdate<?>> updates = new ArrayList<>();

        @Override
        public void offer(PendingUpdate<?> update) {
            updates.add(update);
        }

    }

    private static class RecordingNodeIngest extends NodeIngest {

        private final List<String> names = new ArrayList<>();

        @Override
        public void newNode(String nodeName) {
            names.add(nodeName);
        }

    }

}
