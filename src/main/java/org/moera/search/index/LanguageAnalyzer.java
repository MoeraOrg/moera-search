package org.moera.search.index;

import java.util.List;

import com.github.pemistahl.lingua.api.Language;
import com.github.pemistahl.lingua.api.LanguageDetector;
import com.github.pemistahl.lingua.api.LanguageDetectorBuilder;
import org.moera.search.util.Util;
import org.springframework.stereotype.Component;
import org.springframework.util.ObjectUtils;

@Component
public class LanguageAnalyzer {

    private static final Language[] SUPPORTED_LANGUAGES = {
        Language.ENGLISH,
        Language.HEBREW,
        Language.POLISH,
        Language.RUSSIAN,
        Language.UKRAINIAN
    };

    private final LanguageDetector detector;

    public LanguageAnalyzer() {
        detector = LanguageDetectorBuilder.fromLanguages(SUPPORTED_LANGUAGES).build();
    }

    public String analyze(IndexedDocument document) {
        if (!ObjectUtils.isEmpty(document.getSubject())) {
            var lang = detector.detectLanguageOf(document.getSubject());
            if (lang == Language.RUSSIAN) {
                document.setSubjectRu(document.getSubject());
            }
        }
        if (!ObjectUtils.isEmpty(document.getText())) {
            var lang = detector.detectLanguageOf(Util.clearHtml(document.getText()));
            if (lang == Language.RUSSIAN) {
                document.setTextRu(document.getText());
            }
        }
        if (!ObjectUtils.isEmpty(document.getMediaText())) {
            var lang = detector.detectLanguageOf(Util.clearHtml(document.getMediaText()));
            if (lang == Language.RUSSIAN) {
                document.setMediaTextRu(document.getMediaText());
            }
        }

        return detectLanguage(document.getSubject(), document.getText(), document.getMediaText());
    }

    public String detectLanguage(String subject, String text, String mediaText) {
        var full = new StringBuilder();
        if (!ObjectUtils.isEmpty(subject)) {
            full.append(subject);
        }
        if (!ObjectUtils.isEmpty(text)) {
            full.append(' ').append(text);
        }
        if (!ObjectUtils.isEmpty(mediaText)) {
            full.append(' ').append(mediaText);
        }
        var language = detector.detectLanguageOf(full.toString());
        return language == Language.UNKNOWN ? null : language.getIsoCode639_1().toString();
    }

    public List<String> getSearchFields(String text) {
        var lang = detector.detectLanguageOf(text);
        return switch (lang) {
            case RUSSIAN -> List.of("subject^2", "text", "mediaText", "subjectRu^2", "textRu", "mediaTextRu");
            default -> List.of("subject^2", "text", "mediaText");
        };
    }

}
