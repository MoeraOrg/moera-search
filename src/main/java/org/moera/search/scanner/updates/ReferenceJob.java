package org.moera.search.scanner.updates;

import jakarta.inject.Inject;

import org.moera.search.data.PostingRepository;
import org.moera.search.data.ReferenceRepository;
import org.moera.search.job.StatelessJob;
import org.moera.search.scanner.ingest.FavorIngest;
import tools.jackson.databind.ObjectMapper;

public class ReferenceJob extends StatelessJob<ReferenceJob.Parameters> {

    public record Parameters(
        boolean delete, String nodeName, String postingId, String referencedNodeName, String referencedPostingId,
        long createdAt, String revisionId
    ) {
    }

    @Inject
    private ReferenceRepository referenceRepository;

    @Inject
    private PostingRepository postingRepository;

    @Inject
    private FavorIngest favorIngest;

    public ReferenceJob() {
        retryCount(3, "PT5M");
    }

    @Override
    protected void setParameters(String parameters, ObjectMapper objectMapper) {
        this.parameters = objectMapper.readValue(parameters, Parameters.class);
    }

    @Override
    protected void execute() {
        boolean added = database.write(() -> {
            if (
                parameters.revisionId() == null
                || !parameters.revisionId().equals(
                    postingRepository.getRevision(parameters.nodeName(), parameters.postingId()).revisionId()
                )
            ) {
                return false;
            }
            if (parameters.delete()) {
                favorIngest.deleteReference(
                    parameters.nodeName(), parameters.postingId(),
                    parameters.referencedNodeName(), parameters.referencedPostingId(), parameters.createdAt()
                );
                referenceRepository.delete(
                    parameters.nodeName(), parameters.postingId(),
                    parameters.referencedNodeName(), parameters.referencedPostingId(), parameters.createdAt()
                );
                return false;
            }
            referenceRepository.add(
                parameters.nodeName(), parameters.postingId(),
                parameters.referencedNodeName(), parameters.referencedPostingId(), parameters.createdAt()
            );
            return true;
        });
        if (added) {
            favorIngest.reference(
                parameters.nodeName(), parameters.postingId(),
                parameters.referencedNodeName(), parameters.referencedPostingId()
            );
        }
    }

}
