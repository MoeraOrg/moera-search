package org.moera.search.data;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.moera.lib.node.types.BodyFormat;
import org.moera.lib.node.types.CommentInfo;
import org.moera.lib.node.types.PostingInfo;
import org.moera.lib.node.types.PostingOperations;
import org.moera.lib.node.types.SearchEntryInfo;
import org.moera.lib.node.types.SearchEntryType;
import org.moera.lib.node.types.body.Body;
import org.moera.lib.node.types.principal.Principal;
import org.moera.search.Workload;
import org.moera.search.global.RequestCounter;
import org.moera.search.index.Index;
import org.moera.search.index.LanguageAnalyzer;
import org.moera.search.scanner.Upgrader;
import org.moera.search.scanner.ingest.CommentIngest;
import org.moera.search.scanner.ingest.PostingIngest;
import org.neo4j.driver.GraphDatabase;
import org.neo4j.driver.Transaction;
import org.neo4j.driver.TransactionContext;
import org.neo4j.driver.Values;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

@EnabledIfSystemProperty(named = "neo4j.test.uri", matches = ".+")
class EntryBodyTest {

    @Test
    void searchReturnsTheStoredBodyAlongsideThePreview() {
        var mapper = new ObjectMapper();
        withGraph((tx, database) -> {
            tx.run(
                """
                CREATE (n:MoeraNode {name: 'source_0'}),
                       (p:Posting:Entry {id: 'posting', documentId: 'posting-doc', moment: 1}),
                       (c:Comment:Entry {id: 'comment', documentId: 'comment-doc', moment: 2}),
                       (old:Posting:Entry {id: 'old', documentId: 'old-doc', moment: 3,
                                          bodyPreview: '{}'}),
                       (h:Hashtag {name: '#example'}),
                       (p)-[:SOURCE]->(n), (p)-[:OWNER]->(n),
                       (c)-[:SOURCE]->(n), (c)-[:OWNER]->(n), (c)-[:UNDER]->(p),
                       (old)-[:SOURCE]->(n), (old)-[:OWNER]->(n),
                       (p)-[:MARKED_WITH]->(h), (c)-[:MARKED_WITH]->(h), (old)-[:MARKED_WITH]->(h)
                """
            ).consume();
            var postings = new PostingRepository();
            var comments = new CommentRepository();
            var entries = new EntryRepository();
            for (var repository : List.of(postings, comments, entries)) {
                ReflectionTestUtils.setField(repository, "database", database);
            }
            ReflectionTestUtils.setField(comments, "objectMapper", mapper);
            ReflectionTestUtils.setField(entries, "objectMapper", mapper);

            var postingBody = """
                {"subject":"Title","text":"Full posting","linkPreviews":[{"url":"https://example.org"}]}
                """.strip();
            var posting = new PostingInfo();
            posting.setBody(new Body(postingBody));
            posting.setBodyPreview(new Body("{\"text\":\"Posting preview\"}"));
            posting.setBodyFormat(BodyFormat.MESSAGE);
            postings.fillPosting("source_0", "posting", posting);

            var commentBody = "{\"text\":\"Full comment\"}";
            var comment = new CommentInfo();
            comment.setBody(new Body(commentBody));
            comment.setBodyPreview(new Body("{\"text\":\"Comment preview\"}"));
            comments.fillComment("source_0", "posting", "comment", comment);

            for (var results : List.of(
                entries.findDocuments(
                    SearchEntryType.ALL, List.of("old-doc", "comment-doc", "posting-doc"), null, false
                ),
                entries.findEntriesByHashtag(
                    SearchEntryType.ALL, List.of("#example"), null, false,
                    null, null, null, null, null, false, 3L, null, 10
                )
            )) {
                var oldResult = mapper.valueToTree(findPosting(results, "old"));
                assertThat(oldResult.has("body")).isFalse();
                assertThat(oldResult.path("bodyPreview").stringValue()).isEqualTo("{}");

                var commentResult = mapper.valueToTree(
                    results.stream().filter(entry -> "comment".equals(entry.getCommentId())).findFirst().orElseThrow()
                );
                assertThat(commentResult.path("body").asString(null)).isEqualTo(commentBody);
                assertThat(commentResult.path("bodyPreview").stringValue()).isEqualTo("{\"text\":\"Comment preview\"}");

                var postingResult = mapper.valueToTree(findPosting(results, "posting"));
                assertThat(postingResult.path("body").asString(null)).isEqualTo(postingBody);
                assertThat(postingResult.path("bodyPreview").stringValue())
                    .isEqualTo("{\"subject\":\"Title\",\"text\":\"Posting preview\"}");
                assertThat(postingResult.path("bodyFormat").stringValue()).isEqualTo("message");
            }

            tx.run("MATCH (c:Comment {id: 'comment'}) SET c.viewPrincipal = 'signed'").consume();
            var commentDocuments = List.of("comment-doc");
            assertThat(entries.findDocuments(SearchEntryType.COMMENT, commentDocuments, null, false))
                .singleElement().satisfies(result -> assertThat(result.getBody()).isNull());
            assertThat(entries.findDocuments(SearchEntryType.COMMENT, commentDocuments, null, true))
                .singleElement().satisfies(result -> assertThat(result.getBody().getEncoded()).isEqualTo(commentBody));

            tx.run(
                """
                MATCH (p:Posting {id: 'posting'})<-[:UNDER]-(c:Comment {id: 'comment'})
                SET c.viewPrincipal = 'public', p.viewPrincipal = 'signed'
                """
            ).consume();
            assertCommentBody(entries, false, null);
            assertCommentBody(entries, true, commentBody);

            tx.run(
                """
                MATCH (p:Posting {id: 'posting'})
                SET p.viewPrincipal = 'public', p.viewCommentsPrincipal = 'signed'
                """
            ).consume();
            assertCommentBody(entries, false, null);
            assertCommentBody(entries, true, commentBody);

            tx.run(
                """
                MATCH (p:Posting {id: 'posting'})
                SET p.viewCommentsPrincipal = 'node:authorized_0'
                """
            ).consume();
            assertCommentBody(entries, true, null);

            tx.run("MATCH (p:Posting {id: 'posting'}) REMOVE p.viewCommentsPrincipal").consume();
            assertCommentBody(entries, true, null);
        });
    }

    @Test
    void migrationBackfillsUnchangedRevisionsThroughRegularUpdates() throws IOException {
        var migration = new ClassPathResource("db/migration/V37__rescan_entry_bodies.cypher")
            .getContentAsString(StandardCharsets.UTF_8);
        withGraph((tx, database) -> {
            tx.run(
                """
                CREATE (n:MoeraNode {name: 'source_0'}),
                       (p:Posting:Entry {id: 'posting', documentId: 'posting-doc', revisionId: 'p1', classifiedAt: 30}),
                       (c:Comment:Entry {id: 'comment', documentId: 'comment-doc', revisionId: 'c1', scannedAt: 40}),
                       (u:Upgrade)-[:RESCAN]->(forced:Posting:Entry {id: 'forced', revisionId: 'f1'}),
                       (complete:Posting:Entry {id: 'complete', revisionId: 'e1', body: '{}'}),
                       (incomplete:Posting:Entry {id: 'incomplete'}),
                       (p)-[:SOURCE]->(n), (forced)-[:SOURCE]->(n),
                       (complete)-[:SOURCE]->(n), (incomplete)-[:SOURCE]->(n), (c)-[:UNDER]->(p)
                """
            ).consume();
            for (int i = 0; i < 2; i++) {
                for (var statement : migration.strip().split(";")) {
                    tx.run(statement.strip()).consume();
                }
            }
            var upgrades = new UpgradeRepository();
            var postings = new PostingRepository();
            var comments = new CommentRepository();
            for (var repository : List.of(upgrades, postings, comments)) {
                ReflectionTestUtils.setField(repository, "database", database);
            }
            assertThat(upgrades.findPostingsToRescan(10)).containsExactlyInAnyOrder(
                new UpgradeRepository.PostingRescan("source_0", "posting", false),
                new UpgradeRepository.PostingRescan("source_0", "forced", true)
            );
            assertThat(upgrades.findCommentsToRescan(10))
                .containsExactly(new UpgradeRepository.CommentRescan("source_0", "posting", "comment", false));

            var index = mock(Index.class);
            when(index.getRevision("posting-doc")).thenReturn(new EntryRevision("p1", "public", false, null));
            when(index.getRevision("comment-doc")).thenReturn(new EntryRevision("c1", "public", false, null));
            var postingIngest = new PostingIngest();
            var commentIngest = new CommentIngest();
            for (var ingest : List.of(postingIngest, commentIngest)) {
                ReflectionTestUtils.setField(ingest, "database", database);
                ReflectionTestUtils.setField(ingest, "index", index);
            }
            ReflectionTestUtils.setField(postingIngest, "postingRepository", postings);
            ReflectionTestUtils.setField(commentIngest, "commentRepository", comments);

            var posting = new PostingInfo();
            posting.setId("posting");
            posting.setRevisionId("p1");
            posting.setBody(new Body("{\"text\":\"Full posting\"}"));
            postingIngest.update("source_0", posting, () -> null);
            var operations = new PostingOperations();
            operations.setViewComments(Principal.SIGNED);
            posting.setOperations(operations);
            postingIngest.update("source_0", posting, () -> null);

            var comment = new CommentInfo();
            comment.setId("comment");
            comment.setPostingId("posting");
            comment.setRevisionId("c1");
            comment.setBody(new Body());
            commentIngest.update("source_0", comment, () -> null);

            var updated = tx.run(
                """
                MATCH (p:Posting {id: 'posting'})<-[:UNDER]-(c:Comment {id: 'comment'})
                RETURN p.body AS postingBody, p.classifiedAt AS classifiedAt, c.body AS commentBody,
                       c.scannedAt AS scannedAt, p.viewCommentsPrincipal AS viewCommentsPrincipal
                """
            ).single();
            assertThat(updated.get("postingBody").asString()).isEqualTo("{\"text\":\"Full posting\"}");
            assertThat(updated.get("classifiedAt").asLong()).isEqualTo(30L);
            assertThat(updated.get("commentBody").asString()).isEqualTo("{}");
            assertThat(updated.get("scannedAt").asLong()).isEqualTo(40L);
            assertThat(updated.get("viewCommentsPrincipal").asString()).isEqualTo("signed");
            verify(index, times(2)).getRevision("posting-doc");
            verify(index).getRevision("comment-doc");
            verifyNoMoreInteractions(index);
        });
    }

    @Test
    void migrationBackfillsMissingLanguagesFromStoredEntriesInBatches() throws IOException {
        var migration = new ClassPathResource("db/migration/V38__backfill_entry_languages.cypher")
            .getContentAsString(StandardCharsets.UTF_8);
        withGraph((tx, database) -> {
            tx.run(
                """
                CREATE (p:Posting:Entry {id: 'posting', body: $posting, classifiedAt: 42}),
                       (c:Comment:Entry {id: 'comment', body: $comment, scannedAt: 30})-[:UNDER]->(p),
                       (:Posting:Entry {id: 'link', body: $link}),
                       (media:Comment:Entry {id: 'media', body: '{}'})-[:UNDER]->(p),
                       (:Attachment {textContent: 'На знімку видно старовинні будинки та широку площу перед театром.'})
                           -[:ATTACHED]->(media),
                       (:Attachment)-[:ATTACHED]->(media),
                       (:Attachment {title: 'The children are playing outside while their parents prepare dinner.'})
                           -[:ATTACHED]->(:Posting:Entry {id: 'invalid', body: 'invalid JSON'}),
                       (:Posting:Entry {id: 'missing', bodyPreview: $posting}),
                       (:Comment:Entry {id: 'known', body: $comment, language: 'en'}),
                       (:Posting:Entry {id: 'updated', body: $posting})-[:SOURCE]->(:MoeraNode {name: 'source_0'}),
                       (:Comment:Entry {id: 'removed', body: $comment})
                """,
                Values.parameters(
                    "posting", "{\"subject\":\"Сегодня мы гуляли по городу и фотографировали старинные здания.\"}",
                    "comment", "{\"text\":\"מחר נלך לטייל ביער כדי לראות את העצים ולשמוע את הציפורים.\"}",
                    "link", """
                        {"linkPreviews":[{"description":"Dzieci bawią się na dworze i słuchają śpiewu ptaków."}]}
                        """
                )
            ).consume();
            tx.run(
                "UNWIND range(1, $count) AS i CREATE (:Comment:Entry {id: toString(i), body: '{}'})",
                Values.parameters("count", Workload.UPGRADER_LANGUAGE_BATCH_SIZE)
            ).consume();
            tx.run(migration).consume();
            var postings = new PostingRepository();
            ReflectionTestUtils.setField(postings, "database", database);
            postings.setLanguage("source_0", "updated", "pl");
            tx.run("MATCH (c:Comment {id: 'removed'}) REMOVE c.body").consume();

            runUpgrader(database);

            assertThat(tx.run("MATCH (e:Entry) WHERE e.language IS NOT NULL RETURN e.id AS id, e.language AS language")
                .list(row -> row.get("id").asString() + ":" + row.get("language").asString()))
                .containsExactlyInAnyOrder(
                    "posting:ru", "comment:he", "link:pl", "media:uk", "invalid:en", "known:en", "updated:pl"
                );
            assertThat(tx.run("MATCH (e:Comment {body: '{}'}) WHERE e.language IS NULL RETURN count(e) AS n")
                .single().get("n").asInt()).isEqualTo(Workload.UPGRADER_LANGUAGE_BATCH_SIZE);
            assertThat(tx.run("MATCH (e:Entry) WHERE e.language IS NULL AND e.body IS NULL RETURN e.id AS id")
                .list(row -> row.get("id").asString())).containsExactlyInAnyOrder("missing", "removed");
            assertThat(tx.run("MATCH (:Posting {classifiedAt: 42})<-[:UNDER]-(:Comment {scannedAt: 30}) RETURN 1")
                .hasNext()).isTrue();
            assertThat(tx.run("MATCH (e:PendingLanguage) RETURN e").list()).isEmpty();
        });
    }

    @Test
    void migrationRecalculatesIndexedLanguagesFromCurrentBodiesAndRecognizedText() throws IOException {
        var migration = new ClassPathResource("db/migration/V39__recalculate_entry_languages.cypher")
            .getContentAsString(StandardCharsets.UTF_8);
        withGraph((tx, database) -> {
            tx.run(
                """
                CREATE (p:Posting:Entry {id: 'post', documentId: 'p', language: 'en', body: $body}),
                       (p)-[:SOURCE]->(:MoeraNode {name: 'source_0'}),
                       (c:Comment:Entry {id: 'ocr', documentId: 'c', language: 'en', body: '{}'}),
                       (c)-[:UNDER]->(p),
                       (:Attachment {textContent: 'На знімку видно старовинні будинки та широку площу перед театром.'})
                           -[:ATTACHED]->(c),
                       (:Posting:Entry {id: 'empty', documentId: 'e', language: 'pl', body: '{}'}),
                       (:Comment:Entry {id: 'unknown', documentId: 'u', body: $body}),
                       (:Comment:Entry {id: 'edited', documentId: 'a', body: $body, language: 'pl'})-[:UNDER]->(p),
                       (:Comment:Entry {id: 'missing', documentId: 'm', language: 'pl', bodyPreview: $body}),
                       (:Posting:Entry {id: 'unindexed', language: 'en', body: $body})
                """,
                Values.parameters("body", "{\"text\":\"מחר נלך לטייל ביער כדי לראות את העצים ולשמוע את הציפורים.\"}")
            ).consume();
            tx.run(migration).consume();
            assertThat(tx.run("MATCH (e:PendingLanguage) RETURN e.id AS id")
                .list(row -> row.get("id").asString()))
                .containsExactlyInAnyOrder("post", "ocr", "empty", "unknown", "edited");
            assertThat(tx.run("MATCH (p:Posting {id: 'post'}) RETURN p.language AS language")
                .single().get("language").asString()).isEqualTo("en");

            var comments = new CommentRepository();
            ReflectionTestUtils.setField(comments, "database", database);
            comments.setLanguage("source_0", "post", "edited", "ru");

            runUpgrader(database);

            assertThat(tx.run("MATCH (e:Entry) WHERE e.language IS NOT NULL RETURN e.id AS id, e.language AS language")
                .list(row -> row.get("id").asString() + ":" + row.get("language").asString()))
                .containsExactlyInAnyOrder(
                    "post:he", "ocr:uk", "unknown:he", "edited:ru", "missing:pl", "unindexed:en"
                );
            assertThat(tx.run("MATCH (e:PendingLanguage) RETURN e").list()).isEmpty();
        });
    }

    private void runUpgrader(Database database) {
        var upgrades = new UpgradeRepository();
        ReflectionTestUtils.setField(upgrades, "database", database);
        var upgrader = new Upgrader();
        ReflectionTestUtils.setField(upgrader, "database", database);
        ReflectionTestUtils.setField(upgrader, "requestCounter", new RequestCounter());
        ReflectionTestUtils.setField(upgrader, "upgradeRepository", upgrades);
        ReflectionTestUtils.setField(upgrader, "languageAnalyzer", new LanguageAnalyzer());
        upgrader.run();
    }

    private void assertCommentBody(EntryRepository entries, boolean signedIn, String expected) {
        for (var results : List.of(
            entries.findDocuments(SearchEntryType.COMMENT, List.of("comment-doc"), null, signedIn),
            entries.findEntriesByHashtag(
                SearchEntryType.COMMENT, List.of("#example"), null, false,
                null, null, null, null, null, signedIn, 3L, null, 10
            )
        )) {
            assertThat(results).singleElement().satisfies(result -> {
                var body = result.getBody();
                assertThat(body != null ? body.getEncoded() : null).isEqualTo(expected);
            });
        }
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
            test.accept(tx, database);
        }
    }

    private SearchEntryInfo findPosting(List<SearchEntryInfo> results, String postingId) {
        return results.stream()
            .filter(entry -> postingId.equals(entry.getPostingId()) && entry.getCommentId() == null)
            .findFirst()
            .orElseThrow();
    }

}
