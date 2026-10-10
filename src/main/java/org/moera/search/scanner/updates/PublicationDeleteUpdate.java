package org.moera.search.scanner.updates;

import java.util.List;
import jakarta.inject.Inject;

import org.moera.search.data.Database;
import org.moera.search.data.NodeRepository;
import org.moera.search.data.PendingUpdate;
import org.moera.search.data.PostingRepository;
import org.moera.search.data.PublicationRepository;
import org.moera.search.job.Job;
import org.moera.search.scanner.JobKeys;

public class PublicationDeleteUpdate extends PendingUpdate<PublicationDeleteJob.Parameters> {

    @Inject
    private Database database;

    @Inject
    private PostingRepository postingRepository;

    @Inject
    private NodeRepository nodeRepository;

    @Inject
    private PublicationRepository publicationRepository;

    public PublicationDeleteUpdate() {
    }

    public PublicationDeleteUpdate(String nodeName, String postingId, String publisherName, String storyId) {
        super(new PublicationDeleteJob.Parameters(nodeName, postingId, publisherName, storyId));
    }

    @Override
    protected Class<? extends Job<PublicationDeleteJob.Parameters, ?>> getJobClass() {
        return PublicationDeleteJob.class;
    }

    @Override
    protected Class<PublicationDeleteJob.Parameters> getJobParametersClass() {
        return PublicationDeleteJob.Parameters.class;
    }

    @Override
    public boolean isPrepared() {
        var parameters = getJobParameters();
        if (parameters.getStoryId() != null) {
            return database.read(() -> publicationRepository.exists(
                parameters.getNodeName(), parameters.getPostingId(),
                parameters.getPublisherName(), parameters.getStoryId()
            ));
        }
        return database.read(() ->
            postingRepository.exists(parameters.getNodeName(), parameters.getPostingId())
            || !nodeRepository.isScannedTimeline(parameters.getNodeName())
        );
    }

    @Override
    public List<String> waitJobKeys() {
        return List.of(
            JobKeys.allContent(getJobParameters().getNodeName()),
            JobKeys.posting(getJobParameters().getNodeName(), getJobParameters().getPostingId())
        );
    }

    @Override
    public String jobKey() {
        return JobKeys.posting(getJobParameters().getNodeName(), getJobParameters().getPostingId());
    }

}
