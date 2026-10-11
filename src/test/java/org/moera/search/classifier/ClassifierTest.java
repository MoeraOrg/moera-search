package org.moera.search.classifier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.moera.lib.node.types.MediaAttachment;
import org.moera.lib.node.types.PostingInfo;
import org.moera.lib.node.types.RemoteMediaInfo;
import org.moera.lib.node.types.body.Body;
import org.moera.lib.node.types.body.LinkPreview;
import org.moera.search.config.Config;
import org.moera.search.data.AttachmentRepository;
import org.moera.search.data.Database;
import org.moera.search.data.PostingForClassification;
import org.moera.search.data.PostingRepository;
import org.moera.search.global.RequestCounter;
import org.moera.search.index.Index;
import org.moera.search.index.IndexedDocument;
import org.springframework.test.util.ReflectionTestUtils;

class ClassifierTest {

    private static final PostingForClassification POSTING =
        new PostingForClassification("node", "posting", "document", "revision", 100, 1000);

    private final Config config = new Config();
    private final Database database = mock(Database.class);
    private final PostingRepository postings = mock(PostingRepository.class);
    private final AttachmentRepository attachments = mock(AttachmentRepository.class);
    private final Index index = mock(Index.class);
    private final JevClient jev = mock(JevClient.class);
    private Classifier classifier;

    @BeforeEach
    void setUp() {
        config.setJevApiKey("test-key");
        when(database.open()).thenReturn(mock(Database.SessionCloseable.class));
        when(database.read(any())).thenAnswer(call -> ((Supplier<?>) call.getArgument(0)).get());
        doAnswer(call -> {
            ((Runnable) call.getArgument(0)).run();
            return null;
        }).when(database).writeNoResult(any());
        when(postings.findUnclassified(anyInt(), any())).thenReturn(List.of(POSTING));
        when(attachments.getMediaText("node", "posting")).thenReturn("");
        classifier = new Classifier();
        ReflectionTestUtils.setField(classifier, "config", config);
        ReflectionTestUtils.setField(classifier, "database", database);
        ReflectionTestUtils.setField(classifier, "postingRepository", postings);
        ReflectionTestUtils.setField(classifier, "attachmentRepository", attachments);
        ReflectionTestUtils.setField(classifier, "index", index);
        ReflectionTestUtils.setField(classifier, "jevClient", jev);
        ReflectionTestUtils.setField(classifier, "requestCounter", new RequestCounter());
    }

    @Test
    void combinesSubjectHtmlEveryPreviewAndMediaText() throws Exception {
        var body = new Body();
        body.setSubject("Subject");
        body.setText("<p>Body</p>");
        var first = new LinkPreview();
        first.setTitle("First title");
        first.setDescription("First description");
        var second = new LinkPreview();
        second.setTitle("Second title");
        second.setDescription("Second description");
        body.setLinkPreviews(List.of(first, second));
        var media = new RemoteMediaInfo();
        media.setMimeType("image/jpeg");
        media.setTitle("Media title");
        media.setTextContent("Media text");
        var attachment = new MediaAttachment();
        attachment.setRemoteMedia(media);
        var posting = new PostingInfo();
        posting.setId("posting");
        posting.setRevisionId("revision");
        posting.setBody(body);
        posting.setMedia(List.of(attachment));
        var document = new IndexedDocument("node", posting);
        when(index.get("document")).thenReturn(document);
        when(attachments.getMediaText("node", "posting")).thenReturn("Media title Media text");
        String message = "Subject <p>Body</p> First title First description Second title Second description "
            + "Media title Media text";
        when(jev.classify(message)).thenReturn(0.94);

        long before = System.currentTimeMillis();
        assertThat(classifier.processBatch()).isEqualTo(1);
        long after = System.currentTimeMillis();

        verify(jev).classify(message);
        var classifiedAt = ArgumentCaptor.forClass(Long.class);
        verify(postings).classify(eq(POSTING), eq(0.94), classifiedAt.capture());
        assertThat(classifiedAt.getValue()).isBetween(before, after);
    }

    @Test
    void sixCharactersSkipJevAndSevenCharactersCallIt() throws Exception {
        when(index.get("document")).thenReturn(document("123456"), document("1234567"));
        when(jev.classify("1234567")).thenReturn(0.2);

        classifier.processBatch();
        verify(postings).classify(eq(POSTING), eq(0.0), anyLong());
        verify(jev, never()).classify("123456");
        classifier.processBatch();
        verify(jev).classify("1234567");
        verify(postings).classify(eq(POSTING), eq(0.2), anyLong());
    }

    @Test
    void absentTextHasZeroProbability() throws Exception {
        when(index.get("document")).thenReturn(document(null));

        classifier.processBatch();

        verify(postings).classify(eq(POSTING), eq(0.0), anyLong());
        verify(jev, never()).classify(any());
    }

    @Test
    void staleRevisionDoesNotClassifyOldIndexContent() throws Exception {
        var document = document("Old content");
        document.setRevisionId("old-revision");
        when(index.get("document")).thenReturn(document);

        classifier.processBatch();

        verify(postings, never()).classify(any(), anyDouble(), anyLong());
        verify(jev, never()).classify(any());
    }

    @Test
    void sameRevisionWithDifferentViewPrincipalIsClassified() throws Exception {
        var document = document("Long message");
        document.setViewPrincipal("none");
        when(index.get("document")).thenReturn(document);
        when(jev.classify("Long message")).thenReturn(0.4);

        classifier.processBatch();

        verify(jev).classify("Long message");
        verify(postings).classify(eq(POSTING), eq(0.4), anyLong());
    }

    @Test
    void missingDocumentIsLeftUnclassified() throws Exception {
        classifier.processBatch();

        verify(postings, never()).classify(any(), anyDouble(), anyLong());
        verify(jev, never()).classify(any());
    }

    @Test
    void currentMediaIsClassifiedEvenWhenSameRevisionIndexHasOldMedia() throws Exception {
        var document = document("Body text");
        document.setMediaText("Old media text");
        when(index.get("document")).thenReturn(document);
        when(attachments.getMediaText("node", "posting")).thenReturn("Buy this product now");
        when(jev.classify("Body text Buy this product now")).thenReturn(0.99);

        classifier.processBatch();

        verify(jev).classify("Body text Buy this product now");
        verify(postings).classify(eq(POSTING), eq(0.99), anyLong());
    }

    @Test
    void thirtySkippedPostingsDoNotBlockAnOlderValidPosting() throws Exception {
        var older = new PostingForClassification("node", "older", "older-document", "revision", 90, 999);
        when(postings.findUnclassified(anyInt(), any()))
            .thenReturn(java.util.Collections.nCopies(30, POSTING), List.of(older));
        when(index.get("older-document")).thenReturn(document("short"));

        classifier.processBatch();
        classifier.processBatch();

        verify(postings).classify(eq(older), eq(0.0), anyLong());
        verify(postings).findUnclassified(30, POSTING);
    }

    @Test
    void errorsLeavePostingPendingAndHonorRetryAfter() throws Exception {
        when(index.get("document")).thenReturn(document("Long message"));
        when(jev.classify(any())).thenThrow(new JevClient.JevException("HTTP 503", "1", null));

        long startedAt = System.nanoTime();
        classifier.processBatch();
        long elapsed = System.nanoTime() - startedAt;

        verify(postings, never()).classify(any(), anyDouble(), anyLong());
        assertThat(elapsed).isGreaterThanOrEqualTo(Duration.ofSeconds(1).toNanos());
    }

    @Test
    void consecutiveFailuresBackOffAcrossBatches() throws Exception {
        when(index.get("document")).thenReturn(document("Long message"));
        when(jev.classify(any())).thenThrow(new IOException("Connection reset"));

        long startedAt = System.nanoTime();
        classifier.processBatch();
        long firstElapsed = System.nanoTime() - startedAt;
        startedAt = System.nanoTime();
        classifier.processBatch();
        long secondElapsed = System.nanoTime() - startedAt;

        assertThat(firstElapsed).isGreaterThanOrEqualTo(Duration.ofMillis(500).toNanos());
        assertThat(secondElapsed).isGreaterThanOrEqualTo(Duration.ofSeconds(1).toNanos());
    }

    @Test
    void fastProcessingNeverExceedsThirtyPostingsPerSecond() throws Exception {
        when(postings.findUnclassified(anyInt(), any())).thenReturn(java.util.Collections.nCopies(30, POSTING));
        when(index.get("document")).thenReturn(document("short"));

        long startedAt = System.nanoTime();
        classifier.processBatch();
        classifier.processBatch();

        assertThat(System.nanoTime() - startedAt).isGreaterThanOrEqualTo(Duration.ofSeconds(2).toNanos());
    }

    @Test
    void emptyQueueWaitsWithoutPollingAndStopInterruptsWorker() throws Exception {
        var queried = new CountDownLatch(1);
        when(postings.findUnclassified(anyInt(), any())).thenAnswer(call -> {
            queried.countDown();
            return List.of();
        });

        classifier.init();
        var thread = (Thread) ReflectionTestUtils.getField(classifier, "thread");
        assertThat(thread).isNotNull();
        try {
            assertThat(queried.await(5, TimeUnit.SECONDS)).isTrue();
            Thread.sleep(Duration.ofMillis(200));
            assertThat(thread.isAlive()).isTrue();
            verify(postings).findUnclassified(30, null);
        } finally {
            classifier.stop();
            thread.join(2000);
        }
        assertThat(thread.isAlive()).isFalse();
        assertThat(thread.isInterrupted()).isTrue();
    }

    @Test
    void missingKeyDoesNotStartWorker() throws Exception {
        config.setJevApiKey(" ");

        classifier.init();

        verify(postings, never()).findUnclassified(anyInt(), any());
        verify(jev, never()).classify(any());
    }

    private IndexedDocument document(String text) {
        var document = new IndexedDocument();
        document.setRevisionId("revision");
        document.setViewPrincipal("public");
        document.setText(text);
        return document;
    }

}
