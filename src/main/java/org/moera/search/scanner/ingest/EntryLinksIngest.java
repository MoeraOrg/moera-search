package org.moera.search.scanner.ingest;

import java.util.Objects;
import java.util.Set;
import jakarta.inject.Inject;

import org.moera.lib.naming.NodeName;
import org.moera.lib.node.types.CommentInfo;
import org.moera.lib.node.types.PostingInfo;
import org.moera.search.data.Database;
import org.moera.search.data.MentionRepository;
import org.moera.search.data.ReferenceRepository;
import org.moera.search.scanner.UpdateQueue;
import org.moera.search.scanner.updates.MentionUpdate;
import org.moera.search.scanner.updates.ReferenceUpdate;
import org.moera.search.util.EntryLinksExtractor;
import org.moera.search.util.PostingLocation;
import org.springframework.stereotype.Component;

@Component
public class EntryLinksIngest {

    @Inject
    private Database database;

    @Inject
    private MentionRepository mentionRepository;

    @Inject
    private ReferenceRepository referenceRepository;

    @Inject
    private NodeIngest nodeIngest;

    @Inject
    private UpdateQueue updateQueue;

    public void ingest(String nodeName, PostingInfo posting) {
        var links = EntryLinksExtractor.extract(posting.getBody(), true);
        long now = System.currentTimeMillis();
        ingestMentions(nodeName, posting.getId(), null, posting.getRevisionId(), links.mentions(), now);
        ingestReferences(nodeName, posting, links.references(), now);
    }

    public void ingest(String nodeName, CommentInfo comment) {
        var links = EntryLinksExtractor.extract(comment.getBody(), false);
        ingestMentions(
            nodeName, comment.getPostingId(), comment.getId(), comment.getRevisionId(),
            links.mentions(), System.currentTimeMillis()
        );
    }

    private void ingestMentions(
        String nodeName, String postingId, String commentId, String revisionId, Set<String> mentions, long now
    ) {
        var stored = database.read(() -> mentionRepository.findAll(nodeName, postingId, commentId));
        for (String target : mentions) {
            if (!stored.contains(target)) {
                nodeIngest.newNode(target);
                updateQueue.offer(new MentionUpdate(false, nodeName, postingId, commentId, target, now, revisionId));
            }
        }
        for (String target : stored) {
            if (!mentions.contains(target)) {
                updateQueue.offer(new MentionUpdate(true, nodeName, postingId, commentId, target, now, revisionId));
            }
        }
    }

    private void ingestReferences(
        String nodeName, PostingInfo posting, Set<PostingLocation> references, long now
    ) {
        String postingId = posting.getId();
        String revisionId = posting.getRevisionId();
        String owner = NodeName.expand(posting.getOwnerName());
        var source = new PostingLocation(nodeName, postingId);
        var stored = database.read(() -> referenceRepository.findAll(nodeName, postingId));
        for (var target : references) {
            if (!stored.contains(target) && (!source.equals(target) || Objects.equals(owner, target.nodeName()))) {
                nodeIngest.newNode(target.nodeName());
                updateQueue.offer(new ReferenceUpdate(
                    false, nodeName, postingId, target.nodeName(), target.postingId(), now, revisionId
                ));
            }
        }
        for (var target : stored) {
            if (!references.contains(target)) {
                updateQueue.offer(new ReferenceUpdate(
                    true, nodeName, postingId, target.nodeName(), target.postingId(), now, revisionId
                ));
            }
        }
    }

}
