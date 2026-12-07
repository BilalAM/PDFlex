package io.github.pdfx.core.text;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class SearchFoldTest {

    @Test
    void hangulSyllablesAreNotFoldedToTheirInitialLetter() {
        char[] folded = SearchService.fold("한국 하고", SearchService.Options.DEFAULT);
        assertThat(folded[0]).isNotEqualTo(folded[3]); // 한 and 하 must stay different
        assertThat(new String(folded)).isEqualTo("한국 하고");
    }

    @Test
    void accentsAreIgnoredByDefault() {
        assertThat(new String(SearchService.fold("München", SearchService.Options.DEFAULT))).isEqualTo("munchen");
    }

    @Test
    void ligaturesBecomePlainLetters() {
        assertThat(TextExtractor.normalize("ﬁnance")).isEqualTo("finance");
        assertThat(TextExtractor.normalize("Grüße")).isEqualTo("Grüße");
    }
}
