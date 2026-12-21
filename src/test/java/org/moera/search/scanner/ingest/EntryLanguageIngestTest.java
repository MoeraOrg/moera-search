package org.moera.search.scanner.ingest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.function.Supplier;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.moera.lib.node.types.CommentInfo;
import org.moera.lib.node.types.PostingInfo;
import org.moera.lib.node.types.body.Body;
import org.moera.lib.node.types.body.LinkPreview;
import org.moera.search.data.AttachmentRepository;
import org.moera.search.data.CommentRepository;
import org.moera.search.data.Database;
import org.moera.search.data.EntryRevision;
import org.moera.search.data.PostingRepository;
import org.moera.search.data.PublicationRepository;
import org.moera.search.index.Index;
import org.moera.search.index.IndexedDocument;
import org.moera.search.index.LanguageAnalyzer;
import org.moera.search.media.MediaManager;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class EntryLanguageIngestTest {

    @Mock
    private Database database;
    @Mock
    private PostingRepository postingRepository;
    @Mock
    private CommentRepository commentRepository;
    @Mock
    private AttachmentRepository attachmentRepository;
    @Mock
    private Index index;

    @InjectMocks
    private PostingIngest postingIngest;
    @InjectMocks
    private CommentIngest commentIngest;
    @InjectMocks
    private AttachmentIngest attachmentIngest;

    @BeforeEach
    void setUp() {
        var analyzer = new LanguageAnalyzer();
        ReflectionTestUtils.setField(postingIngest, "languageAnalyzer", analyzer);
        ReflectionTestUtils.setField(commentIngest, "languageAnalyzer", analyzer);
        ReflectionTestUtils.setField(attachmentIngest, "languageAnalyzer", analyzer);
        for (var type : List.of(
            PublicationRepository.class, EntryLinksIngest.class, MediaManager.class,
            HashtagIngest.class, AttachmentIngest.class
        )) {
            var dependency = mock(type);
            ReflectionTestUtils.setField(postingIngest, null, dependency, type);
            ReflectionTestUtils.setField(commentIngest, null, dependency, type);
        }
        when(database.read(any())).thenAnswer(call -> call.<Supplier<?>>getArgument(0).get());
        doAnswer(call -> {
            call.getArgument(0, Runnable.class).run();
            return null;
        }).when(database).writeNoResult(any());
    }

    private void stubPublisherRead() {
        doAnswer(call -> {
            call.getArgument(0, Runnable.class).run();
            return null;
        }).when(database).readNoResult(any());
    }

    @Test
    void firstPostingIndexSavesLanguageDetectedFromLinkPreview() {
        stubPublisherRead();
        when(index.index(any())).thenReturn("document-id");
        var preview = new LinkPreview();
        preview.setTitle("Wycieczka do lasu");
        preview.setDescription("Jutro wybieramy się do lasu żeby zobaczyć stare drzewa i posłuchać śpiewu ptaków.");
        var body = new Body();
        body.setLinkPreviews(List.of(preview));
        var posting = new PostingInfo();
        posting.setId("posting-id");
        posting.setRevisionId("first-revision");
        posting.setBody(body);
        when(postingRepository.getRevision("source_0", "posting-id"))
            .thenReturn(new EntryRevision(null, "public", false, null));

        assertThat(postingIngest.update("source_0", posting, () -> null)).isEqualTo("document-id");

        verify(postingRepository).setDocumentId("source_0", "posting-id", "document-id");
        verify(postingRepository).setLanguage("source_0", "posting-id", "pl");
    }

    @Test
    void firstCommentIndexSavesLanguageDetectedFromBody() {
        stubPublisherRead();
        when(index.index(any())).thenReturn("document-id");
        var body = new Body();
        body.setText("<p>מחר נלך לטייל ביער כדי לראות את העצים ולשמוע את הציפורים.</p>");
        var comment = new CommentInfo();
        comment.setId("comment-id");
        comment.setPostingId("posting-id");
        comment.setRevisionId("first-revision");
        comment.setBody(body);
        when(commentRepository.getRevision("source_0", "posting-id", "comment-id"))
            .thenReturn(new EntryRevision(null, "public", false, null));

        assertThat(commentIngest.update("source_0", comment, () -> null)).isEqualTo("document-id");

        verify(commentRepository).setDocumentId("source_0", "posting-id", "comment-id", "document-id");
        verify(commentRepository).setLanguage("source_0", "posting-id", "comment-id", "he");
    }

    @ParameterizedTest
    @CsvSource({
        "en, The children are playing outside while their parents prepare dinner.",
        ", 123?!"
    })
    void editedPostingReplacesOrClearsLanguage(String language, String text) {
        stubPublisherRead();
        var previous = new EntryRevision("first-revision", "public", true, "public");
        when(postingRepository.getRevision("source_0", "posting-id")).thenReturn(previous);
        when(postingRepository.getDocumentId("source_0", "posting-id")).thenReturn("document-id");
        when(index.getRevision("document-id")).thenReturn(previous);
        var body = new Body();
        body.setText(text);
        var posting = new PostingInfo();
        posting.setId("posting-id");
        posting.setRevisionId("second-revision");
        posting.setBody(body);

        postingIngest.update("source_0", posting, () -> null);

        verify(postingRepository).setLanguage("source_0", "posting-id", language);
    }

    @Test
    void editedCommentUpdatesLanguage() {
        stubPublisherRead();
        var previous = new EntryRevision("first-revision", "public", true, null);
        when(commentRepository.getRevision("source_0", "posting-id", "comment-id")).thenReturn(previous);
        when(commentRepository.getDocumentId("source_0", "posting-id", "comment-id")).thenReturn("document-id");
        when(index.getRevision("document-id")).thenReturn(previous);
        var body = new Body();
        body.setText("Діти граються надворі поки їхні батьки готують вечерю.");
        var comment = new CommentInfo();
        comment.setId("comment-id");
        comment.setPostingId("posting-id");
        comment.setRevisionId("second-revision");
        comment.setBody(body);

        commentIngest.update("source_0", comment, () -> null);

        verify(commentRepository).setLanguage("source_0", "posting-id", "comment-id", "uk");
    }

    @Test
    void recognizedMediaTextUpdatesPostingLanguage() {
        var text = "На снимке видны старые дома и широкая площадь перед театром.";
        when(postingRepository.getDocumentId("source_0", "posting-id")).thenReturn("document-id");
        when(attachmentRepository.getMediaText("source_0", "posting-id")).thenReturn(text);
        var document = new IndexedDocument();
        when(index.get("document-id")).thenReturn(document);

        attachmentIngest.updateText("source_0", "posting-id", null, "media-id", null, text);

        verify(postingRepository).setLanguage("source_0", "posting-id", "ru");
        verify(index).update("document-id", document);
        assertThat(document.getMediaTextRu()).isEqualTo(text);
    }

    @Test
    void recognizedMediaTextUpdatesCommentLanguage() {
        var text = "הילדים משחקים בחוץ בזמן שההורים שלהם מכינים ארוחת ערב.";
        when(commentRepository.getDocumentId("source_0", "posting-id", "comment-id")).thenReturn("document-id");
        when(attachmentRepository.getMediaText("source_0", "posting-id", "comment-id")).thenReturn(text);
        var document = new IndexedDocument();
        when(index.get("document-id")).thenReturn(document);

        attachmentIngest.updateText("source_0", "posting-id", "comment-id", null, "media-id", null, text);

        verify(commentRepository).setLanguage("source_0", "posting-id", "comment-id", "he");
        verify(index).update("document-id", document);
        assertThat(document.getMediaText()).isEqualTo(text);
    }

}
