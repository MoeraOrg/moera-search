package org.moera.search.scanner.ingest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

import java.util.List;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.moera.lib.node.types.MediaAttachment;
import org.moera.lib.node.types.PostingInfo;
import org.moera.lib.node.types.RemoteMediaInfo;
import org.moera.search.data.AttachmentRepository;
import org.moera.search.data.Database;
import org.moera.search.data.PostingRepository;
import org.springframework.test.util.ReflectionTestUtils;

class AttachmentIngestClassificationTest {

    private boolean transactionOpen;
    private int resets;

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void replacingOrRemovingAttachmentsInvalidatesClassificationInTheSameTransaction(boolean hasMedia) {
        var database = mock(Database.class);
        var postingRepository = mock(PostingRepository.class);
        var ingest = new AttachmentIngest();
        ReflectionTestUtils.setField(ingest, "database", database);
        ReflectionTestUtils.setField(ingest, "postingRepository", postingRepository);
        ReflectionTestUtils.setField(ingest, "attachmentRepository", mock(AttachmentRepository.class));
        doAnswer(call -> {
            transactionOpen = true;
            try {
                ((Runnable) call.getArgument(0)).run();
            } finally {
                transactionOpen = false;
            }
            return null;
        }).when(database).writeNoResult(any());
        doAnswer(call -> {
            assertThat(transactionOpen).isTrue();
            assertThat((String) call.getArgument(0)).isEqualTo("node");
            assertThat((String) call.getArgument(1)).isEqualTo("posting");
            resets++;
            return null;
        }).when(postingRepository).resetClassification(any(), any());
        var posting = new PostingInfo();
        posting.setId("posting");
        if (hasMedia) {
            var attachment = new MediaAttachment();
            attachment.setRemoteMedia(new RemoteMediaInfo());
            posting.setMedia(List.of(attachment));
        }

        ingest.ingest("node", posting);

        assertThat(resets).isEqualTo(1);
    }

}
