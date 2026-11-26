package org.moera.search.scanner.ingest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;
import org.moera.lib.node.types.CommentInfo;
import org.moera.lib.node.types.PostingInfo;
import org.moera.lib.node.types.body.Body;
import org.moera.search.data.Database;
import org.moera.search.data.MentionRepository;
import org.moera.search.data.PendingUpdate;
import org.moera.search.data.ReferenceRepository;
import org.moera.search.scanner.UpdateQueue;
import org.moera.search.scanner.updates.MentionUpdate;
import org.moera.search.scanner.updates.ReferenceUpdate;
import org.moera.search.util.PostingLocation;
import org.springframework.test.util.ReflectionTestUtils;

class EntryLinksIngestTest {

    private final EntryLinksIngest ingest = new EntryLinksIngest();
    private final MentionRepository mentions = mock(MentionRepository.class);
    private final ReferenceRepository references = mock(ReferenceRepository.class);
    private final NodeIngest nodes = mock(NodeIngest.class);
    private final List<PendingUpdate<?>> updates = new ArrayList<>();

    EntryLinksIngestTest() {
        var database = mock(Database.class);
        when(database.read(any())).thenAnswer(call -> call.<Supplier<?>>getArgument(0).get());
        var queue = mock(UpdateQueue.class);
        doAnswer(call -> {
            updates.add(call.getArgument(0));
            return null;
        }).when(queue).offer(any());
        ReflectionTestUtils.setField(ingest, "database", database);
        ReflectionTestUtils.setField(ingest, "mentionRepository", mentions);
        ReflectionTestUtils.setField(ingest, "referenceRepository", references);
        ReflectionTestUtils.setField(ingest, "nodeIngest", nodes);
        ReflectionTestUtils.setField(ingest, "updateQueue", queue);
    }

    @Test
    void postingQueuesOnlyAddedAndRemovedLinks() {
        when(mentions.findAll("source_0", "post", null)).thenReturn(Set.of("kept_0", "removed_0"));
        when(references.findAll("source_0", "post")).thenReturn(Set.of(
            new PostingLocation("kept_0", "one"), new PostingLocation("removed_0", "two")
        ));
        var posting = new PostingInfo();
        posting.setId("post");
        posting.setOwnerName("source_0");
        posting.setRevisionId("latest");
        var body = new Body();
        body.setText("""
            <a data-nodename="kept">kept</a>
            <a data-nodename="alice">first</a><a data-nodename="alice_0">duplicate</a>
            <a data-nodename="alice_invalid">invalid</a><a data-nodename=":">anonymous</a>
            <a href="https://moera.page/@kept/~/post/one">kept link</a>
            <a href="https://moera.page/@other/~/post/three">new link</a>
            <a href="https://web.moera.org/@other_0/other.example/post/three">duplicate link</a>
            <a href="https://moera.page/@source/~/post/post">self link</a>
            <a href="https://moera.page/@other/~/post/four?before=1&amp;comment=id">comment link</a>
            <a href="https://example.org/@other/~/post/five">external link</a>
            """);
        posting.setBody(body);

        ingest.ingest("source_0", posting);

        assertThat(updates).hasSize(5);
        assertThat(updates.stream().filter(MentionUpdate.class::isInstance)
            .map(MentionUpdate.class::cast).map(MentionUpdate::getJobParameters))
            .allSatisfy(parameters -> {
                assertThat(parameters.nodeName()).isEqualTo("source_0");
                assertThat(parameters.postingId()).isEqualTo("post");
                assertThat(parameters.commentId()).isNull();
                assertThat(parameters.revisionId()).isEqualTo("latest");
            })
            .extracting(parameters -> (parameters.delete() ? "-" : "+") + parameters.mentionedName())
            .containsExactlyInAnyOrder("+alice_0", "-removed_0");
        assertThat(updates.stream().filter(ReferenceUpdate.class::isInstance)
            .map(ReferenceUpdate.class::cast).map(ReferenceUpdate::getJobParameters))
            .allSatisfy(parameters -> assertThat(parameters.revisionId()).isEqualTo("latest"))
            .extracting(parameters ->
                (parameters.delete() ? "-" : "+") + parameters.referencedNodeName() + "/" + parameters.referencedPostingId()
            ).containsExactlyInAnyOrder("+other_0/three", "+source_0/post", "-removed_0/two");
        verify(nodes).newNode("alice_0");
        verify(nodes).newNode("other_0");
    }

    @Test
    void commentQueuesMentionRemovalAndIgnoresPostingLinks() {
        when(mentions.findAll("source_0", "post", "comment")).thenReturn(Set.of("removed_0"));
        var comment = new CommentInfo();
        comment.setPostingId("post");
        comment.setId("comment");
        comment.setRevisionId("latest");
        var body = new Body();
        body.setText("<a href=\"https://moera.page/@other/~/post/three\">post</a>");
        comment.setBody(body);

        ingest.ingest("source_0", comment);

        assertThat(updates).singleElement().isInstanceOfSatisfying(MentionUpdate.class, update -> {
            var parameters = update.getJobParameters();
            assertThat(parameters.delete()).isTrue();
            assertThat(parameters.commentId()).isEqualTo("comment");
            assertThat(parameters.mentionedName()).isEqualTo("removed_0");
        });
    }

}
