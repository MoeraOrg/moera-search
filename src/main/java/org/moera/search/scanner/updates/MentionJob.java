package org.moera.search.scanner.updates;

import jakarta.inject.Inject;

import org.moera.search.data.CommentRepository;
import org.moera.search.data.MentionRepository;
import org.moera.search.data.PostingRepository;
import org.moera.search.job.StatelessJob;
import org.moera.search.scanner.ingest.FavorIngest;
import tools.jackson.databind.ObjectMapper;

public class MentionJob extends StatelessJob<MentionJob.Parameters> {

    public record Parameters(
        boolean delete, String nodeName, String postingId, String commentId, String mentionedName, long createdAt,
        String revisionId
    ) {
    }

    @Inject
    private MentionRepository mentionRepository;

    @Inject
    private PostingRepository postingRepository;

    @Inject
    private CommentRepository commentRepository;

    @Inject
    private FavorIngest favorIngest;

    public MentionJob() {
        retryCount(3, "PT5M");
    }

    @Override
    protected void setParameters(String parameters, ObjectMapper objectMapper) {
        this.parameters = objectMapper.readValue(parameters, Parameters.class);
    }

    @Override
    protected void execute() {
        boolean added = database.write(() -> {
            if (parameters.revisionId() == null || !parameters.revisionId().equals(currentRevisionId())) {
                return false;
            }
            if (parameters.delete()) {
                favorIngest.deleteMention(
                    parameters.nodeName(), parameters.postingId(), parameters.commentId(),
                    parameters.mentionedName(), parameters.createdAt()
                );
                mentionRepository.delete(
                    parameters.nodeName(), parameters.postingId(), parameters.commentId(),
                    parameters.mentionedName(), parameters.createdAt()
                );
                return false;
            }
            mentionRepository.add(
                parameters.nodeName(), parameters.postingId(), parameters.commentId(),
                parameters.mentionedName(), parameters.createdAt()
            );
            return true;
        });
        if (added) {
            favorIngest.mention(
                parameters.nodeName(), parameters.postingId(), parameters.commentId(), parameters.mentionedName()
            );
        }
    }

    private String currentRevisionId() {
        return parameters.commentId() == null
            ? postingRepository.getRevision(parameters.nodeName(), parameters.postingId()).revisionId()
            : commentRepository.getRevision(
                parameters.nodeName(), parameters.postingId(), parameters.commentId()
            ).revisionId();
    }

}
