package org.moera.search.scanner.updates;

import java.util.ArrayList;
import java.util.List;
import jakarta.inject.Inject;

import org.moera.search.data.CommentRepository;
import org.moera.search.data.Database;
import org.moera.search.data.MentionRepository;
import org.moera.search.data.PendingUpdate;
import org.moera.search.data.PostingRepository;
import org.moera.search.job.Job;
import org.moera.search.scanner.JobKeys;

public class MentionUpdate extends PendingUpdate<MentionJob.Parameters> {

    @Inject
    private Database database;

    @Inject
    private PostingRepository postingRepository;

    @Inject
    private CommentRepository commentRepository;

    @Inject
    private MentionRepository mentionRepository;

    public MentionUpdate() {
    }

    public MentionUpdate(
        boolean delete, String nodeName, String postingId, String commentId, String mentionedName, long createdAt,
        String revisionId
    ) {
        super(new MentionJob.Parameters(delete, nodeName, postingId, commentId, mentionedName, createdAt, revisionId));
    }

    @Override
    protected Class<? extends Job<MentionJob.Parameters, ?>> getJobClass() {
        return MentionJob.class;
    }

    @Override
    protected Class<MentionJob.Parameters> getJobParametersClass() {
        return MentionJob.Parameters.class;
    }

    @Override
    public boolean isPrepared() {
        var parameters = getJobParameters();
        if (parameters.delete()) {
            return database.read(() -> mentionRepository.exists(
                parameters.nodeName(), parameters.postingId(), parameters.commentId(), parameters.mentionedName()
            ));
        }
        return database.read(() -> parameters.commentId() == null
            ? postingRepository.exists(parameters.nodeName(), parameters.postingId())
            : commentRepository.exists(parameters.nodeName(), parameters.postingId(), parameters.commentId())
        );
    }

    @Override
    public List<String> waitJobKeys() {
        var parameters = getJobParameters();
        String nodeName = parameters.nodeName();
        String postingId = parameters.postingId();
        String commentId = parameters.commentId();
        var keys = new ArrayList<>(List.of(
            JobKeys.allContent(nodeName),
            JobKeys.posting(nodeName, postingId),
            JobKeys.postingAllChildren(nodeName, postingId)
        ));
        if (commentId != null) {
            keys.add(JobKeys.postingAllComments(nodeName, postingId));
            keys.add(JobKeys.comment(nodeName, postingId, commentId));
            keys.add(JobKeys.commentAllChildren(nodeName, postingId, commentId));
        }
        return keys;
    }

    @Override
    public String jobKey() {
        var parameters = getJobParameters();
        return parameters.commentId() == null
            ? JobKeys.posting(parameters.nodeName(), parameters.postingId())
            : JobKeys.comment(parameters.nodeName(), parameters.postingId(), parameters.commentId());
    }

}
