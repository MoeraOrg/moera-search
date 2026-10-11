package org.moera.search.classifier;

import java.time.Duration;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import jakarta.annotation.PreDestroy;
import jakarta.inject.Inject;

import org.moera.search.config.Config;
import org.moera.search.data.AttachmentRepository;
import org.moera.search.data.Database;
import org.moera.search.data.PostingForClassification;
import org.moera.search.data.PostingRepository;
import org.moera.search.global.RequestCounter;
import org.moera.search.index.Index;
import org.moera.search.index.IndexInitializedEvent;
import org.moera.search.index.IndexedDocument;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

@Component
public class Classifier implements Runnable {

    private static final Logger log = LoggerFactory.getLogger(Classifier.class);

    private static final int BATCH_SIZE = 30;
    private static final long POSTING_INTERVAL_NANOS = 33_333_334;
    private static final Duration IDLE_DELAY = Duration.ofMinutes(10);

    @Inject
    private Config config;

    @Inject
    private Database database;

    @Inject
    private PostingRepository postingRepository;

    @Inject
    private AttachmentRepository attachmentRepository;

    @Inject
    private Index index;

    @Inject
    private JevClient jevClient;

    @Inject
    private RequestCounter requestCounter;

    private final RetryBackoff errorBackoff = new RetryBackoff();
    private Thread thread;
    private PostingForClassification cursor;

    @EventListener(IndexInitializedEvent.class)
    public synchronized void init() {
        if (!StringUtils.hasText(config.getJevApiKey())) {
            log.error("Jev API key is missing (search.jev-api-key), Classifier is disabled");
            return;
        }
        if (thread == null) {
            thread = Thread.ofPlatform().name("classifier").daemon().start(this);
        }
    }

    @PreDestroy
    public synchronized void stop() {
        if (thread != null) {
            thread.interrupt();
        }
    }

    @Override
    public void run() {
        log.info("Classifier started");
        try {
            while (!Thread.currentThread().isInterrupted()) {
                try {
                    if (processBatch() == 0) {
                        Thread.sleep(IDLE_DELAY);
                    }
                } catch (InterruptedException e) {
                    throw e;
                } catch (Exception e) {
                    log.error("Error processing classification queue", e);
                    Thread.sleep(errorBackoff.nextDelay(null));
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            log.info("Classifier stopped");
        }
    }

    int processBatch() throws InterruptedException {
        try (var ignored = requestCounter.allot(); var ignored2 = database.open()) {
            var postings = database.read(() -> postingRepository.findUnclassified(BATCH_SIZE, cursor));
            if (postings.isEmpty() && cursor != null) {
                cursor = null;
                postings = database.read(() -> postingRepository.findUnclassified(BATCH_SIZE, null));
            }
            for (var posting : postings) {
                if (Thread.currentThread().isInterrupted()) {
                    throw new InterruptedException();
                }

                long startedAt = System.nanoTime();

                try {
                    classify(posting);
                } catch (InterruptedException e) {
                    throw e;
                } catch (Exception e) {
                    log.error("Error classifying posting {} at node {}", posting.postingId(), posting.nodeName(), e);
                    var retryAfter = e instanceof JevClient.JevException jevException
                        ? jevException.getRetryAfter()
                        : null;
                    Thread.sleep(errorBackoff.nextDelay(retryAfter));
                }

                long remaining = POSTING_INTERVAL_NANOS - (System.nanoTime() - startedAt);
                if (remaining > 0) {
                    Thread.sleep(Duration.ofNanos(remaining));
                }
            }
            cursor = postings.isEmpty() ? null : postings.getLast();
            return postings.size();
        }
    }

    private void classify(PostingForClassification posting) throws Exception {
        var document = index.get(posting.documentId());
        if (document == null || !Objects.equals(posting.revisionId(), document.getRevisionId())) {
            return;
        }
        var mediaText = database.read(() -> attachmentRepository.getMediaText(posting.nodeName(), posting.postingId()));
        String message = message(document, mediaText);
        double advertising = message.codePointCount(0, message.length()) < 7 ? 0 : jevClient.classify(message);
        database.writeNoResult(() -> postingRepository.classify(posting, advertising, System.currentTimeMillis()));
        errorBackoff.reset();
    }

    private String message(IndexedDocument document, String mediaText) {
        return Stream.of(document.getSubject(), document.getText(), mediaText)
            .filter(StringUtils::hasText)
            .collect(Collectors.joining(" "))
            .strip();
    }

}
