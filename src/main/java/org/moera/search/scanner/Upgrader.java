package org.moera.search.scanner;

import java.util.HashMap;
import jakarta.inject.Inject;

import org.moera.lib.node.types.body.Body;
import org.moera.lib.node.types.body.BodyMappingException;
import org.moera.search.Workload;
import org.moera.search.data.Database;
import org.moera.search.data.UpdateQueueInitializedEvent;
import org.moera.search.data.UpgradeRepository;
import org.moera.search.global.RequestCounter;
import org.moera.search.index.LanguageAnalyzer;
import org.moera.search.scanner.updates.CommentUpdateUpdate;
import org.moera.search.scanner.updates.PostingUpdateUpdate;
import org.moera.search.util.BodyUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

@Component
public class Upgrader implements Runnable {

    private static final Logger log = LoggerFactory.getLogger(Upgrader.class);

    @Inject
    private RequestCounter requestCounter;

    @Inject
    private Database database;

    @Inject
    private UpgradeRepository upgradeRepository;

    @Inject
    private LanguageAnalyzer languageAnalyzer;

    @Inject
    private UpdateQueue updateQueue;

    @EventListener(UpdateQueueInitializedEvent.class)
    public void scan() {
        Thread.ofPlatform().name("upgrader").daemon().start(this);
    }

    @Override
    public void run() {
        log.info("Upgrader started");
        try {
            try (var ignored = requestCounter.allot()) {
                try (var ignored2 = database.open()) {
                    if (!backfillLanguages()) {
                        return;
                    }
                    if (!rescanPostings()) {
                        return;
                    }
                    if (!rescanComments()) {
                        return;
                    }
                }
            }
        } finally {
            log.info("Upgrader finished");
        }
    }

    private boolean backfillLanguages() {
        int total = 0;
        while (!Thread.currentThread().isInterrupted()) {
            int count = database.write(this::backfillLanguageBatch);
            if (count == 0) {
                log.info("Processed {} entries for language backfill", total);
                return true;
            }
            total += count;
        }
        return false;
    }

    private int backfillLanguageBatch() {
        var entries = upgradeRepository.takeLanguageBatch(Workload.UPGRADER_LANGUAGE_BATCH_SIZE);
        var languages = new HashMap<String, String>();
        for (var entry : entries) {
            if (entry.body() == null) {
                continue;
            }
            var body = decodeBody(entry);
            var language = languageAnalyzer.detectLanguage(
                body.getSubject(), BodyUtil.getText(body), entry.mediaText()
            );
            languages.put(entry.elementId(), language);
        }
        if (!languages.isEmpty()) {
            upgradeRepository.setLanguages(languages);
        }
        return entries.size();
    }

    private Body decodeBody(UpgradeRepository.EntryForLanguage entry) {
        try {
            return new Body(entry.body());
        } catch (BodyMappingException e) {
            log.warn("Cannot decode body of entry {} for language detection, using media only", entry.elementId());
            return new Body();
        }
    }

    private boolean rescanPostings() {
        while (true) {
            var postings = database.read(() ->
                upgradeRepository.findPostingsToRescan(Workload.UPGRADER_MAX_STARTED_UPDATES)
            );
            if (postings.isEmpty()) {
                break;
            }
            for (var posting : postings) {
                log.info(
                    "Initiating rescan of posting {} at node {}",
                    posting.postingId(), posting.nodeName()
                );
                updateQueue.offer(new PostingUpdateUpdate(posting.nodeName(), posting.postingId(), posting.force()));
                database.writeNoResult(() ->
                    upgradeRepository.deletePostingRescan(posting.nodeName(), posting.postingId())
                );
            }
            try {
                Thread.sleep(Workload.UPGRADER_UPDATE_START_PERIOD);
            } catch (InterruptedException e) {
                return false;
            }
        }
        return true;
    }

    private boolean rescanComments() {
        while (true) {
            var comments = database.read(() ->
                upgradeRepository.findCommentsToRescan(Workload.UPGRADER_MAX_STARTED_UPDATES)
            );
            if (comments.isEmpty()) {
                break;
            }
            for (var comment : comments) {
                log.info(
                    "Initiating rescan of comment {} under posting {} at node {}",
                    comment.commentId(), comment.postingId(), comment.nodeName()
                );
                updateQueue.offer(
                    new CommentUpdateUpdate(comment.nodeName(), comment.postingId(), comment.commentId(), comment.force())
                );
                database.writeNoResult(() ->
                    upgradeRepository.deleteCommentRescan(comment.nodeName(), comment.postingId(), comment.commentId())
                );
            }
            try {
                Thread.sleep(Workload.UPGRADER_UPDATE_START_PERIOD);
            } catch (InterruptedException e) {
                return false;
            }
        }
        return true;
    }

}
