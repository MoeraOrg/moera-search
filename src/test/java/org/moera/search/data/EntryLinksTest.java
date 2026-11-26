package org.moera.search.data;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.moera.lib.node.types.PostingInfo;
import org.moera.search.index.Index;
import org.moera.search.scanner.ingest.CommentIngest;
import org.moera.search.scanner.ingest.FavorIngest;
import org.moera.search.scanner.ingest.NodeIngest;
import org.moera.search.scanner.ingest.PostingIngest;
import org.moera.search.scanner.ingest.ReactionIngest;
import org.moera.search.scanner.updates.MentionJob;
import org.moera.search.scanner.updates.MentionUpdate;
import org.moera.search.scanner.updates.ReferenceJob;
import org.moera.search.scanner.updates.ReferenceUpdate;
import org.moera.search.util.PostingLocation;
import org.neo4j.driver.GraphDatabase;
import org.neo4j.driver.Transaction;
import org.neo4j.driver.TransactionContext;
import org.springframework.test.util.ReflectionTestUtils;

// Run against an empty Neo4j test database. Closing the transaction rolls back each fixture.
@EnabledIfSystemProperty(named = "neo4j.test.uri", matches = ".+")
class EntryLinksTest {

    private final MentionRepository mentions = new MentionRepository();
    private final ReferenceRepository references = new ReferenceRepository();
    private final PostingRepository postings = new PostingRepository();
    private final CommentRepository comments = new CommentRepository();
    private final FavorIngest favorIngest = new FavorIngest();
    private final CommentIngest commentIngest = new CommentIngest();
    private final PostingIngest postingIngest = new PostingIngest();

    @Test
    void mentionFavorsLinkTheEntryAuthorToTheMentionedNode() {
        withGraph((tx, database) -> {
            long now = Instant.now().toEpochMilli();
            mentions.add("first_0", "post", null, "second_0", now);
            mentions.add("first_0", "post", "comment", "second_0", now);
            assertThat(favorEndpoints(tx)).isEmpty();

            favorIngest.mention("first_0", "post", null, "second_0");
            favorIngest.mention("first_0", "post", null, "second_0");
            favorIngest.mention("first_0", "post", "comment", "second_0");

            assertThat(favorEndpoints(tx)).containsExactlyInAnyOrder(
                "Mention:first_0->second_0", "Mention:commenter_0->second_0"
            );
            assertThat(tx.run("MATCH (f:Favor) RETURN f.createdAt AS t, f.deadline - f.createdAt AS lifetime")
                .list(row -> List.of(row.get("t").asLong(), row.get("lifetime").asLong())))
                .containsExactly(List.of(now, 604800000L), List.of(now, 604800000L));

            var job = new MentionJob();
            ReflectionTestUtils.setField(job, "database", database);
            ReflectionTestUtils.setField(job, "mentionRepository", mentions);
            ReflectionTestUtils.setField(job, "postingRepository", postings);
            ReflectionTestUtils.setField(job, "favorIngest", favorIngest);
            var update = new MentionUpdate(true, "first_0", "post", null, "second_0", now, "latest");
            ReflectionTestUtils.setField(job, "parameters", update.getJobParameters());
            ReflectionTestUtils.invokeMethod(job, "execute");
            assertThat(favorEndpoints(tx)).containsExactly("Mention:commenter_0->second_0");
            assertThat(mentions.exists("first_0", "post", null, "second_0")).isFalse();

            mentions.add("second_0", "post", "comment", "first_0", now);
            favorIngest.mention("second_0", "post", "comment", "first_0");
            commentIngest.delete("first_0", "post", "comment");
            assertThat(comments.exists("first_0", "post", "comment")).isFalse();
            assertThat(favorEndpoints(tx)).containsExactly("Mention:author_0->first_0");

            commentIngest.deleteAll("second_0", "post");
            assertThat(comments.exists("second_0", "post", "comment")).isFalse();
            assertThat(favorEndpoints(tx)).isEmpty();
        });
    }

    @Test
    void onlyReferencesToAnotherNodeFavorTheTargetAndItsOwner() {
        withGraph((tx, database) -> {
            long now = Instant.now().toEpochMilli();
            references.add("first_0", "post", "second_0", "post", now);
            references.add("first_0", "post", "first_0", "other", now);
            mentions.add("first_0", "post", null, "author_0", now);
            assertThat(favorEndpoints(tx)).isEmpty();

            favorIngest.reference("first_0", "post", "second_0", "post");
            favorIngest.reference("first_0", "post", "second_0", "post");
            favorIngest.reference("first_0", "post", "first_0", "other");
            references.add("first_0", "post", "first_0", "post", now);
            favorIngest.reference("first_0", "post", "first_0", "post");
            assertThat(references.exists("first_0", "post", "first_0", "other")).isTrue();
            assertThat(references.exists("first_0", "post", "first_0", "post")).isTrue();
            favorIngest.mention("first_0", "post", null, "author_0");

            assertThat(favorEndpoints(tx)).containsExactlyInAnyOrder(
                "Reference:first_0->post", "Reference:first_0->author_0", "Mention:first_0->author_0"
            );

            var job = referenceJob(database);
            executeReferenceUpdate(job, true, "latest", now - 1);
            assertThat(favorEndpoints(tx)).hasSize(3);
            executeReferenceUpdate(job, true, "latest", now);
            assertThat(favorEndpoints(tx)).containsExactly("Mention:first_0->author_0");

            postingIngest.delete("first_0", "other");
            assertThat(favorEndpoints(tx)).containsExactly("Mention:first_0->author_0");

            references.add("first_0", "post", "second_0", "post", now);
            favorIngest.reference("first_0", "post", "second_0", "post");
            mentions.add("first_0", "post", "comment", "author_0", now);
            favorIngest.mention("first_0", "post", "comment", "author_0");
            assertThat(favorEndpoints(tx)).hasSize(4);
            postingIngest.delete("first_0", "post");
            assertThat(postings.exists("first_0", "post")).isFalse();
            assertThat(favorEndpoints(tx)).isEmpty();
        });
    }

    @Test
    void referenceToTheAuthorAssignedDuringIngestCreatesNoFavor() {
        withGraph(tx -> {
            tx.run("""
                CREATE (author:MoeraNode {name: 'author_2'}),
                       (author)<-[:SOURCE]-(:Posting {id: 'target'})-[:OWNER]->(author)
                """).consume();
            var ingest = spy(postingIngest);
            var nodes = mock(NodeIngest.class);
            ReflectionTestUtils.setField(ingest, "nodeIngest", nodes);
            ReflectionTestUtils.setField(ingest, "favorIngest", mock(FavorIngest.class));
            doReturn(null).when(ingest).update(any(), any(), any());
            var posting = new PostingInfo();
            posting.setId("source");
            posting.setOwnerName("author_2");
            posting.setTotalComments(0);
            posting.setFeedReferences(List.of());
            ingest.ingest("first_0", posting, () -> null);
            verify(nodes).newNode("author_2");
            assertThat(tx.run("""
                MATCH (:Posting {id: 'source'})-[:OWNER]->(actor:MoeraNode)
                RETURN actor.name
                """).single().get(0).asString()).isEqualTo("author_2");

            long now = Instant.now().toEpochMilli();
            references.add("first_0", "source", "author_2", "target", now);
            favorIngest.reference("first_0", "source", "author_2", "target");

            assertThat(references.exists("first_0", "source", "author_2", "target")).isTrue();
            assertThat(favorEndpoints(tx)).isEmpty();
        });
    }

    @Test
    void mentionIdentifiesOneEntryAndOneName() {
        withGraph(tx -> {
            mentions.add("first_0", "post", null, "first_0", 11);
            mentions.add("first_0", "post", null, "first_0", 12);
            mentions.add("first_0", "post", null, "second_0", 13);
            mentions.add("first_0", "post", "comment", "first_0", 14);
            mentions.add("second_0", "post", "comment", "first_0", 15);

            assertThat(mentions.exists("first_0", "post", null, "second_0")).isTrue();
            assertThat(mentions.exists("first_0", "post", "comment", "second_0")).isFalse();
            assertThat(mentions.exists("first_0", "post", "comment", "first_0")).isTrue();
            assertThat(mentions.findAll("first_0", "post", null)).containsExactlyInAnyOrder("first_0", "second_0");
            assertThat(mentions.findAll("first_0", "post", "comment")).containsExactly("first_0");
            assertThat(tx.run("MATCH (:Mention)-[r:MENTIONS]->() RETURN DISTINCT keys(r) AS properties")
                .single().get("properties").asList()).isEmpty();
            assertThat(timestamps(tx, """
                (:MoeraNode {name: 'first_0'})<-[:SOURCE]-(:Posting {id: 'post'})
                <-[:MENTIONED_IN]-(link:Mention)-[:MENTIONS]->(:MoeraNode {name: 'first_0'})
                """)).containsExactly(11L);
            assertThat(timestamps(tx, """
                (:MoeraNode {name: 'first_0'})<-[:SOURCE]-(:Posting {id: 'post'})<-[:UNDER]-(:Comment {id: 'comment'})
                <-[:MENTIONED_IN]-(link:Mention)-[:MENTIONS]->(:MoeraNode {name: 'first_0'})
                """)).containsExactly(14L);

            mentions.delete("first_0", "post", "comment", "first_0", 14);
            mentions.delete("first_0", "post", "comment", "first_0", 14);
            assertThat(mentions.exists("first_0", "post", "comment", "first_0")).isFalse();
            mentions.delete("first_0", "post", null, "first_0", 15);
            mentions.add("first_0", "post", null, "first_0", 16);
            mentions.delete("first_0", "post", null, "first_0", 15);
            assertThat(timestamps(tx, "(link:Mention)")).containsExactly(13L, 15L, 16L);
        });
    }

    @Test
    void removalIdentifiesAMentionByItsEntryAndTarget() {
        withGraph(tx -> {
            tx.run("""
                MATCH (:MoeraNode {name: 'first_0'})<-[:SOURCE]-(p:Posting {id: 'post'}),
                      (n:MoeraNode {name: 'second_0'})
                CREATE (p)<-[:MENTIONED_IN]-(:Mention {createdAt: 17})-[:MENTIONS]->(n)
                """).consume();
            mentions.delete("first_0", "post", null, "second_0", 17);
            assertThat(timestamps(tx, "(link:Mention)")).isEmpty();
        });
    }

    @Test
    void referenceIdentifiesAnOrderedPairOfPostings() {
        withGraph(tx -> {
            references.add("first_0", "post", "second_0", "post", 21);
            references.add("first_0", "post", "second_0", "post", 22);
            references.add("second_0", "post", "first_0", "post", 23);
            references.add("first_0", "other", "second_0", "post", 24);

            assertThat(references.exists("first_0", "other", "second_0", "post")).isTrue();
            assertThat(references.exists("second_0", "post", "first_0", "other")).isFalse();
            assertThat(references.findAll("first_0", "post")).containsExactly(new PostingLocation("second_0", "post"));
            assertThat(references.findAll("second_0", "post")).containsExactly(new PostingLocation("first_0", "post"));
            assertThat(timestamps(tx, """
                (:MoeraNode {name: 'first_0'})<-[:SOURCE]-(:Posting {id: 'post'})<-[:REFERRED_IN]-(link:Reference)
                -[:REFERS]->(:Posting {id: 'post'})-[:SOURCE]->(:MoeraNode {name: 'second_0'})
                """)).containsExactly(21L);

            references.delete("first_0", "post", "second_0", "post", 21);
            references.delete("first_0", "post", "second_0", "post", 21);
            assertThat(references.exists("first_0", "post", "second_0", "post")).isFalse();
            references.add("first_0", "post", "second_0", "post", 25);
            references.delete("first_0", "post", "second_0", "post", 21);
            assertThat(timestamps(tx, "(link:Reference)")).containsExactly(23L, 24L, 25L);
        });
    }

    @Test
    void entryDeletionRemovesItsMentionsAndBothIncomingAndOutgoingReferences() {
        withGraph(tx -> {
            mentions.add("first_0", "post", null, "second_0", 31);
            mentions.add("first_0", "post", "comment", "second_0", 32);
            mentions.add("second_0", "post", "comment", "second_0", 33);
            references.add("first_0", "post", "second_0", "post", 34);
            references.add("second_0", "post", "first_0", "post", 35);
            references.add("first_0", "other", "second_0", "post", 36);

            comments.deleteComment("first_0", "post", "comment");
            assertThat(timestamps(tx, "(link:Mention)")).containsExactly(31L, 33L);
            comments.deleteAllComments("second_0", "post");
            assertThat(timestamps(tx, "(link:Mention)")).containsExactly(31L);

            postings.deletePosting("first_0", "post");
            assertThat(timestamps(tx, "(link:Mention)")).isEmpty();
            assertThat(timestamps(tx, "(link:Reference)")).containsExactly(36L);
            assertThat(postings.exists("second_0", "post")).isTrue();
            assertThat(postings.exists("first_0", "other")).isTrue();
        });
    }

    @Test
    void lateReferenceUpdateOnlyAppliesToTheRevisionItWasExtractedFrom() {
        withGraph((tx, database) -> {
            var job = referenceJob(database);

            long now = Instant.now().toEpochMilli();
            executeReferenceUpdate(job, false, null, now);
            assertThat(references.findAll("first_0", "post")).isEmpty();
            executeReferenceUpdate(job, false, "previous", now);
            assertThat(references.findAll("first_0", "post")).isEmpty();
            assertThat(favorEndpoints(tx)).isEmpty();

            executeReferenceUpdate(job, false, "latest", now);
            executeReferenceUpdate(job, true, "previous", now);
            assertThat(references.findAll("first_0", "post")).containsExactly(new PostingLocation("second_0", "post"));
            assertThat(favorEndpoints(tx)).containsExactlyInAnyOrder(
                "Reference:first_0->post", "Reference:first_0->author_0"
            );

            executeReferenceUpdate(job, true, "latest", now);
            assertThat(references.findAll("first_0", "post")).isEmpty();
            assertThat(favorEndpoints(tx)).isEmpty();
        });
    }

    private ReferenceJob referenceJob(Database database) {
        var job = new ReferenceJob();
        ReflectionTestUtils.setField(job, "database", database);
        ReflectionTestUtils.setField(job, "postingRepository", postings);
        ReflectionTestUtils.setField(job, "referenceRepository", references);
        ReflectionTestUtils.setField(job, "favorIngest", favorIngest);
        return job;
    }

    private void executeReferenceUpdate(ReferenceJob job, boolean delete, String revisionId, long createdAt) {
        var update = new ReferenceUpdate(delete, "first_0", "post", "second_0", "post", createdAt, revisionId);
        ReflectionTestUtils.setField(job, "parameters", update.getJobParameters());
        ReflectionTestUtils.invokeMethod(job, "execute");
    }

    private List<Long> timestamps(Transaction tx, String pattern) {
        return tx.run("MATCH " + pattern + " RETURN link.createdAt AS t ORDER BY t").list(r -> r.get("t").asLong());
    }

    private List<String> favorEndpoints(Transaction tx) {
        assertThat(tx.run("MATCH (f:Favor) RETURN count(f) AS count").single().get("count").asInt())
            .isEqualTo(tx.run("""
                MATCH (:MoeraNode)<-[:DONE_BY]-(f:Favor)-[:DONE_TO]->(), (f)-[:CAUSED_BY]->()
                RETURN count(f) AS count
                """).single().get("count").asInt());
        return tx.run("""
            MATCH (actor:MoeraNode)<-[:DONE_BY]-(f:Favor)-[:DONE_TO]->(target),
                  (f)-[:CAUSED_BY]->(link)-[:MENTIONED_IN|REFERRED_IN]->()-[:OWNER]->(actor)
            RETURN labels(link)[0] + ':' + actor.name + '->' + coalesce(target.name, target.id) AS endpoints
            """).list(row -> row.get("endpoints").asString());
    }

    private void withGraph(Consumer<Transaction> test) {
        withGraph((tx, database) -> test.accept(tx));
    }

    private void withGraph(BiConsumer<Transaction, Database> test) {
        try (var driver = GraphDatabase.driver(System.getProperty("neo4j.test.uri"));
             var session = driver.session();
             var tx = session.beginTransaction()) {
            var database = mock(Database.class);
            when(database.tx()).thenReturn(mock(TransactionContext.class, delegatesTo(tx)));
            when(database.read(any())).thenAnswer(call -> call.<Supplier<?>>getArgument(0).get());
            when(database.write(any())).thenAnswer(call -> call.<Supplier<?>>getArgument(0).get());
            doAnswer(call -> {
                call.<Runnable>getArgument(0).run();
                return null;
            }).when(database).writeNoResult(any());
            var favorRepository = new FavorRepository();
            for (var repository : List.of(mentions, references, postings, comments, favorRepository)) {
                ReflectionTestUtils.setField(repository, "database", database);
            }
            ReflectionTestUtils.setField(favorIngest, "database", database);
            ReflectionTestUtils.setField(favorIngest, "favorRepository", favorRepository);
            var reactionIngest = mock(ReactionIngest.class);
            var index = mock(Index.class);
            for (var ingest : List.of(commentIngest, postingIngest)) {
                ReflectionTestUtils.setField(ingest, "database", database);
                ReflectionTestUtils.setField(ingest, "reactionIngest", reactionIngest);
                ReflectionTestUtils.setField(ingest, "favorIngest", favorIngest);
                ReflectionTestUtils.setField(ingest, "index", index);
            }
            ReflectionTestUtils.setField(commentIngest, "commentRepository", comments);
            // Recommendation scoring uses APOC, which the test database does not require.
            ReflectionTestUtils.setField(commentIngest, "postingRepository", mock(PostingRepository.class));
            ReflectionTestUtils.setField(postingIngest, "postingRepository", postings);
            ReflectionTestUtils.setField(postingIngest, "commentIngest", commentIngest);
            ReflectionTestUtils.setField(postingIngest, "publicationRepository", mock(PublicationRepository.class));
            tx.run("""
                CREATE (a:MoeraNode {name: 'first_0'}), (b:MoeraNode {name: 'second_0'}),
                       (author:MoeraNode {name: 'author_0'}), (commenter:MoeraNode {name: 'commenter_0'}),
                       (a)<-[:SOURCE]-(p:Posting:Entry {id: 'post', revisionId: 'latest'})-[:OWNER]->(a),
                       (b)<-[:SOURCE]-(q:Posting:Entry {id: 'post'})-[:OWNER]->(author),
                       (a)<-[:SOURCE]-(:Posting:Entry {id: 'other'})-[:OWNER]->(author),
                       (p)<-[:UNDER]-(:Comment:Entry {id: 'comment'})-[:OWNER]->(commenter),
                       (q)<-[:UNDER]-(:Comment:Entry {id: 'comment'})-[:OWNER]->(author)
                """).consume();
            test.accept(tx, database);
        }
    }

}
