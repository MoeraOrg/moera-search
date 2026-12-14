package org.moera.search.index;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class LanguageAnalyzerTest {

    private final LanguageAnalyzer analyzer = new LanguageAnalyzer();

    @ParameterizedTest
    @CsvSource({
        "en, The children are playing outside while their parents prepare dinner.",
        "he, הילדים משחקים בחוץ בזמן שההורים שלהם מכינים ארוחת ערב.",
        "pl, Dzieci bawią się na dworze podczas gdy ich rodzice przygotowują kolację.",
        "ru, Дети играют на улице пока их родители готовят ужин.",
        "uk, Діти граються надворі поки їхні батьки готують вечерю."
    })
    void returnsIsoCodeForSupportedLanguages(String expectedCode, String subject) {
        var document = new IndexedDocument();
        document.setSubject(subject);

        assertThat(analyzer.analyze(document)).isEqualTo(expectedCode);
        assertThat(document.getSubjectRu()).isEqualTo("ru".equals(expectedCode) ? subject : null);
    }

    @Test
    void detectsMainLanguageAcrossFieldsAndPreservesRussianSearchFields() {
        var document = new IndexedDocument();
        document.setSubject("A walk in the city");
        document.setText("<p>Сегодня мы гуляли по городу и фотографировали старинные здания.</p>");
        document.setMediaText("На снимке видны старые дома и широкая площадь перед театром.");

        assertThat(analyzer.analyze(document)).isEqualTo("ru");
        assertThat(document.getSubjectRu()).isNull();
        assertThat(document.getTextRu()).isEqualTo(document.getText());
        assertThat(document.getMediaTextRu()).isEqualTo(document.getMediaText());
    }

    @Test
    void detectsLanguageFromMediaWhenThereIsNoSubjectOrBodyText() {
        var document = new IndexedDocument();
        document.setMediaText("На знімку видно старовинні будинки та широку площу перед театром.");

        assertThat(analyzer.analyze(document)).isEqualTo("uk");
        assertThat(document.getMediaTextRu()).isNull();
    }

    @Test
    void returnsNullForAnEmptyDocument() {
        assertThat(analyzer.analyze(new IndexedDocument())).isNull();
    }

    @Test
    void returnsNullWhenTextHasNoIdentifiableLanguage() {
        assertThat(analyzer.detectLanguage(null, "123?!", null)).isNull();
    }

}
