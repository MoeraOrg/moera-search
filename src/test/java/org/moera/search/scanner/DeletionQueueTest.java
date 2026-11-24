package org.moera.search.scanner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.lang.reflect.Proxy;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.moera.search.data.CommentRepository;
import org.moera.search.data.Database;
import org.moera.search.data.MentionRepository;
import org.moera.search.data.NodeRepository;
import org.moera.search.data.PendingUpdate;
import org.moera.search.data.PendingUpdateRepository;
import org.moera.search.data.PostingRepository;
import org.moera.search.data.PublicationRepository;
import org.moera.search.data.ReferenceRepository;
import org.moera.search.job.Job;
import org.moera.search.job.Jobs;
import org.moera.search.scanner.updates.MentionJob;
import org.moera.search.scanner.updates.MentionUpdate;
import org.moera.search.scanner.updates.PostingAddJob;
import org.moera.search.scanner.updates.PostingAddUpdate;
import org.moera.search.scanner.updates.PostingDeleteJob;
import org.moera.search.scanner.updates.PostingDeleteUpdate;
import org.moera.search.scanner.updates.PublicationAddJob;
import org.moera.search.scanner.updates.PublicationAddUpdate;
import org.moera.search.scanner.updates.PublicationDeleteJob;
import org.moera.search.scanner.updates.PublicationDeleteUpdate;
import org.moera.search.scanner.updates.ReferenceJob;
import org.moera.search.scanner.updates.ReferenceUpdate;
import org.moera.search.util.PostingLocation;
import org.neo4j.driver.Result;
import org.neo4j.driver.TransactionContext;
import org.neo4j.driver.Value;
import org.neo4j.driver.Values;
import org.neo4j.driver.internal.InternalRecord;
import org.springframework.beans.factory.annotation.AutowiredAnnotationBeanPostProcessor;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

class DeletionQueueTest {

    private final UpdateQueue queue = new UpdateQueue();
    private final List<PendingUpdate<?>> updates = new ArrayList<>();
    private final RecordingDatabase database = new RecordingDatabase();
    private final PostingState postings = new PostingState();
    private final CommentRepository comments = mock(CommentRepository.class);
    private final MentionRepository mentions = mock(MentionRepository.class);
    private final ReferenceRepository references = mock(ReferenceRepository.class);
    private final TimelineState timeline = new TimelineState();
    private final RecordingJobs jobs = new RecordingJobs();
    private final RecordingPendingUpdates pendingUpdates = new RecordingPendingUpdates();
    private final AutowiredAnnotationBeanPostProcessor injection = new AutowiredAnnotationBeanPostProcessor();

    @BeforeEach
    void setUp() {
        var publications = new PublicationRepository();
        ReflectionTestUtils.setField(publications, "database", database);
        var beans = new DefaultListableBeanFactory();
        beans.registerSingleton("database", database);
        beans.registerSingleton("postingRepository", postings);
        beans.registerSingleton("commentRepository", comments);
        beans.registerSingleton("mentionRepository", mentions);
        beans.registerSingleton("referenceRepository", references);
        beans.registerSingleton("nodeRepository", timeline);
        beans.registerSingleton("publicationRepository", publications);
        beans.registerSingleton("jobs", jobs);
        beans.registerSingleton("objectMapper", new ObjectMapper());
        injection.setBeanFactory(beans);
        ReflectionTestUtils.setField(queue, "queue", updates);
        ReflectionTestUtils.setField(queue, "database", database);
        ReflectionTestUtils.setField(queue, "jobs", jobs);
        ReflectionTestUtils.setField(queue, "pendingUpdateRepository", pendingUpdates);
    }

    @Test
    void fullPostingDeletionWaitsUntilPostingAppears() {
        var deletion = add(new PostingDeleteUpdate("source", "posting-id"));

        process();

        assertThat(jobs.started).isEmpty();
        assertThat(updates).containsExactly(deletion);

        postings.present = true;
        process();

        assertThat(jobs.started).containsExactly(PostingDeleteJob.class);
        assertThat(updates).isEmpty();
    }

    @Test
    void fullPostingDeletionWithUnscannedTimelineIsConsumed() {
        timeline.scanned = false;
        add(new PostingDeleteUpdate("source", "posting-id"));

        process();

        assertThat(jobs.started).containsExactly(PostingDeleteJob.class);
        assertThat(updates).isEmpty();
    }

    @Test
    void publicationDeletionWaitsForMissingPostingEvenWithUnscannedTimeline() {
        timeline.scanned = false;
        var deletion = add(new PublicationDeleteUpdate("source", "posting-id", "publisher", "story-id"));

        process();

        assertThat(jobs.started).isEmpty();
        assertThat(updates).containsExactly(deletion);
    }

    @Test
    void publicationDeletionWaitsUntilStoryAppears() {
        postings.present = true;
        var deletion = add(new PublicationDeleteUpdate("source", "posting-id", "publisher", "story-id"));

        process();

        assertThat(jobs.started).isEmpty();
        assertThat(updates).containsExactly(deletion);

        database.publicationPresent = true;
        process();

        assertThat(jobs.started).containsExactly(PublicationDeleteJob.class);
        assertThat(updates).isEmpty();
        assertThat(database.publicationQuery).contains(
            "(:MoeraNode {name: $nodeName})<-[:SOURCE]-(:Posting {id: $postingId})",
            "(pb:Publication {storyId: $storyId})",
            "-[:PUBLISHED_IN]->(:MoeraNode {name: $publisherName})"
        );
        assertThat(database.publicationParameters).isEqualTo(Values.parameters(
            "nodeName", "source",
            "postingId", "posting-id",
            "publisherName", "publisher",
            "storyId", "story-id"
        ));
    }

    @Test
    void bulkPublicationDeletionWithUnscannedTimelineIsConsumed() {
        timeline.scanned = false;
        add(new PublicationDeleteUpdate("source", "posting-id", "publisher", null));

        process();

        assertThat(jobs.started).containsExactly(PublicationDeleteJob.class);
        assertThat(updates).isEmpty();
    }

    @Test
    void bulkPublicationDeletionWaitsUntilPostingAppears() {
        var deletion = add(new PublicationDeleteUpdate("source", "posting-id", "publisher", null));

        process();

        assertThat(jobs.started).isEmpty();
        assertThat(updates).containsExactly(deletion);

        postings.present = true;
        process();

        assertThat(jobs.started).containsExactly(PublicationDeleteJob.class);
        assertThat(updates).isEmpty();
    }

    @Test
    void waitingDeletionAllowsLaterPublicationAddition() {
        postings.present = true;
        var deletion = add(new PublicationDeleteUpdate("source", "posting-id", "publisher", "story-id"));
        add(new PublicationAddUpdate("source", "posting-id", "publisher", "timeline", "story-id", 100L));

        process();

        assertThat(jobs.started).containsExactly(PublicationAddJob.class);
        assertThat(updates).containsExactly(deletion);

        database.publicationPresent = true;
        process();

        assertThat(jobs.started).containsExactly(PublicationAddJob.class, PublicationDeleteJob.class);
        assertThat(updates).isEmpty();
    }

    @Test
    void waitingBulkDeletionAllowsLaterPostingAddition() {
        var deletion = add(new PublicationDeleteUpdate("source", "posting-id", "publisher", null));
        add(new PostingAddUpdate("source", "posting-id"));

        process();

        assertThat(jobs.started).containsExactly(PostingAddJob.class);
        assertThat(updates).containsExactly(deletion);

        postings.present = true;
        process();

        assertThat(jobs.started).containsExactly(PostingAddJob.class, PublicationDeleteJob.class);
        assertThat(updates).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void missingPostingDeletionExpiresAfterSixHours(boolean fullPosting) {
        PendingUpdate<?> deletion = fullPosting
            ? new PostingDeleteUpdate("source", "posting-id")
            : new PublicationDeleteUpdate("source", "posting-id", "publisher", null);
        deletion.setCreatedAt(Instant.now().minus(Duration.ofHours(7)));
        add(deletion);

        process();

        assertThat(jobs.started).isEmpty();
        assertThat(updates).isEmpty();
        assertThat(pendingUpdates.deleted).containsExactly(deletion.getId());
    }

    @Test
    void missingPublicationDeletionExpiresAfterSixHours() {
        postings.present = true;
        var deletion = add(new PublicationDeleteUpdate("source", "posting-id", "publisher", "story-id"));
        deletion.setCreatedAt(Instant.now().minus(Duration.ofHours(7)));

        process();

        assertThat(jobs.started).isEmpty();
        assertThat(updates).isEmpty();
        assertThat(pendingUpdates.deleted).containsExactly(deletion.getId());
    }

    @Test
    void preparedDeletionKeepsFollowingJobsBehindRunningWork() {
        postings.present = true;
        database.publicationPresent = true;
        var deletion = add(new PublicationDeleteUpdate("source", "posting-id", "publisher", "story-id"));
        var addition = add(new PublicationAddUpdate("source", "posting-id", "publisher", "timeline", "other", 100L));
        jobs.runningKey = JobKeys.posting("source", "posting-id");

        process();

        assertThat(jobs.started).isEmpty();
        assertThat(updates).containsExactly(deletion, addition);

        jobs.runningKey = null;
        process();

        assertThat(jobs.started).containsExactly(PublicationDeleteJob.class);
        assertThat(updates).containsExactly(addition);
    }

    @Test
    void mentionAdditionAndDeletionWaitForTheCommentAndRunInOrder() {
        postings.present = true;
        var addition = add(new MentionUpdate(false, "source", "post", "comment", "mentioned", 100, "revision"));
        var deletion = add(new MentionUpdate(true, "source", "post", "comment", "mentioned", 200, "revision"));

        process();
        assertThat(jobs.started).isEmpty();
        assertThat(updates).containsExactly(addition, deletion);

        when(comments.exists("source", "post", "comment")).thenReturn(true);
        process();
        assertThat(updates).containsExactly(deletion);
        process();
        assertThat(updates).containsExactly(deletion);
        assertThat(jobs.started).containsExactly(MentionJob.class);

        when(mentions.exists("source", "post", "comment", "mentioned")).thenReturn(true);
        process();
        assertThat(jobs.started).containsExactly(MentionJob.class, MentionJob.class);
        assertThat(updates).isEmpty();
    }

    @Test
    void referenceAdditionAndDeletionWaitForTheReferencedPostingAndRunInOrder() {
        postings.locations.add(new PostingLocation("source", "post"));
        var addition = add(new ReferenceUpdate(false, "source", "post", "target", "post", 100, "revision"));
        var deletion = add(new ReferenceUpdate(true, "source", "post", "target", "post", 200, "revision"));

        process();
        assertThat(jobs.started).isEmpty();
        assertThat(updates).containsExactly(addition, deletion);

        postings.locations.add(new PostingLocation("target", "post"));
        process();
        assertThat(updates).containsExactly(deletion);
        process();
        assertThat(updates).containsExactly(deletion);
        assertThat(jobs.started).containsExactly(ReferenceJob.class);

        when(references.exists("source", "post", "target", "post")).thenReturn(true);
        process();
        assertThat(jobs.started).containsExactly(ReferenceJob.class, ReferenceJob.class);
        assertThat(updates).isEmpty();
    }

    @Test
    void commentAppearingDuringQueuePassCannotLetRemovalOvertakeAddition() {
        when(comments.exists("source", "post", "comment")).thenReturn(false, true);
        var addition = add(new MentionUpdate(false, "source", "post", "comment", "mentioned", 100, "revision"));
        var deletion = add(new MentionUpdate(true, "source", "post", "comment", "mentioned", 200, "revision"));

        process();
        assertThat(updates).containsExactly(addition, deletion);
        process();
        assertThat(updates).containsExactly(deletion);
        when(mentions.exists("source", "post", "comment", "mentioned")).thenReturn(true);
        process();
        assertThat(jobs.started).containsExactly(MentionJob.class, MentionJob.class);
    }

    private <T extends PendingUpdate<?>> T add(T update) {
        injection.processInjection(update);
        updates.add(update);
        return update;
    }

    private void process() {
        ReflectionTestUtils.invokeMethod(queue, "processQueue");
    }

    private static class PostingState extends PostingRepository {

        private boolean present;
        private final Set<PostingLocation> locations = new HashSet<>();

        @Override
        public boolean exists(String nodeName, String postingId) {
            return present || locations.contains(new PostingLocation(nodeName, postingId));
        }

    }

    private static class TimelineState extends NodeRepository {

        private boolean scanned = true;

        @Override
        public boolean isScannedTimeline(String nodeName) {
            return scanned;
        }

    }

    private static class RecordingJobs extends Jobs {

        private final List<Class<?>> started = new ArrayList<>();
        private String runningKey;

        @Override
        public <P, T extends Job<P, ?>> UUID run(Class<T> klass, P parameters, String jobKey) {
            started.add(klass);
            return UUID.randomUUID();
        }

        @Override
        public boolean keyExists(String jobKey) {
            return jobKey.equals(runningKey);
        }

    }

    private static class RecordingPendingUpdates extends PendingUpdateRepository {

        private final List<UUID> deleted = new ArrayList<>();

        @Override
        public void deleteById(UUID id) {
            deleted.add(id);
        }

    }

    private static class RecordingDatabase extends Database {

        private boolean publicationPresent;
        private String publicationQuery;
        private Value publicationParameters;

        @Override
        public <T> T read(Supplier<T> callback) {
            return callback.get();
        }

        @Override
        public void writeNoResult(Runnable callback) {
            callback.run();
        }

        @Override
        public TransactionContext tx() {
            return (TransactionContext) Proxy.newProxyInstance(
                TransactionContext.class.getClassLoader(), new Class<?>[]{TransactionContext.class},
                (proxy, method, args) -> {
                    if (!method.getName().equals("run")) {
                        throw new UnsupportedOperationException(method.getName());
                    }
                    publicationQuery = (String) args[0];
                    publicationParameters = (Value) args[1];
                    return Proxy.newProxyInstance(
                        Result.class.getClassLoader(), new Class<?>[]{Result.class},
                        (resultProxy, resultMethod, resultArgs) -> {
                            if (!resultMethod.getName().equals("single")) {
                                throw new UnsupportedOperationException(resultMethod.getName());
                            }
                            return new InternalRecord(List.of("exists"), List.of(Values.value(publicationPresent)));
                        }
                    );
                }
            );
        }

    }

}
