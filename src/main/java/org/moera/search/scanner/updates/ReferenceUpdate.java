package org.moera.search.scanner.updates;

import java.util.List;
import jakarta.inject.Inject;

import org.moera.search.data.Database;
import org.moera.search.data.PendingUpdate;
import org.moera.search.data.PostingRepository;
import org.moera.search.data.ReferenceRepository;
import org.moera.search.job.Job;
import org.moera.search.scanner.JobKeys;

public class ReferenceUpdate extends PendingUpdate<ReferenceJob.Parameters> {

    @Inject
    private Database database;

    @Inject
    private PostingRepository postingRepository;

    @Inject
    private ReferenceRepository referenceRepository;

    public ReferenceUpdate() {
    }

    public ReferenceUpdate(
        boolean delete, String nodeName, String postingId, String referencedNodeName, String referencedPostingId,
        long createdAt, String revisionId
    ) {
        super(new ReferenceJob.Parameters(
            delete, nodeName, postingId, referencedNodeName, referencedPostingId, createdAt, revisionId
        ));
    }

    @Override
    protected Class<? extends Job<ReferenceJob.Parameters, ?>> getJobClass() {
        return ReferenceJob.class;
    }

    @Override
    protected Class<ReferenceJob.Parameters> getJobParametersClass() {
        return ReferenceJob.Parameters.class;
    }

    @Override
    public boolean isPrepared() {
        var parameters = getJobParameters();
        if (parameters.delete()) {
            return database.read(() -> referenceRepository.exists(
                parameters.nodeName(), parameters.postingId(),
                parameters.referencedNodeName(), parameters.referencedPostingId()
            ));
        }
        return database.read(() ->
            postingRepository.exists(parameters.nodeName(), parameters.postingId())
            && postingRepository.exists(parameters.referencedNodeName(), parameters.referencedPostingId())
        );
    }

    @Override
    public List<String> waitJobKeys() {
        var parameters = getJobParameters();
        return List.of(
            JobKeys.allContent(parameters.nodeName()),
            JobKeys.posting(parameters.nodeName(), parameters.postingId()),
            JobKeys.postingAllChildren(parameters.nodeName(), parameters.postingId()),
            JobKeys.allContent(parameters.referencedNodeName()),
            JobKeys.posting(parameters.referencedNodeName(), parameters.referencedPostingId()),
            JobKeys.postingAllChildren(parameters.referencedNodeName(), parameters.referencedPostingId())
        );
    }

    @Override
    public String jobKey() {
        var parameters = getJobParameters();
        return JobKeys.posting(parameters.nodeName(), parameters.postingId());
    }

}
