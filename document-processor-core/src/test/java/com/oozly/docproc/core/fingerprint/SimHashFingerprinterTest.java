package com.oozly.docproc.core.fingerprint;

import com.oozly.docproc.core.lang.LanguageDetector;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SimHashFingerprinterTest {

    @Test
    void shouldSatisfyPigeonholeFourBandPropertyForDistanceAtMostThree() {
        long base = 0x1234_5678_9ABC_DEF0L;
        long threeBitsFlipped = base ^ (1L << 2) ^ (1L << 21) ^ (1L << 55);

        assertThat(SimHashFingerprinter.hammingDistance(base, threeBitsFlipped)).isEqualTo(3);

        short[] b1 = SimHashFingerprinter.splitIntoFourBands(base);
        short[] b2 = SimHashFingerprinter.splitIntoFourBands(threeBitsFlipped);

        boolean sharesBand = false;
        for (int i = 0; i < 4; i++) {
            if (b1[i] == b2[i]) {
                sharesBand = true;
                break;
            }
        }
        assertThat(sharesBand).isTrue();
    }

    @Test
    void shouldDetectLanguageFromTextWhenHtmlMetadataMissing() {
        assertThat(LanguageDetector.detectFromText("यह दस्तावेज़ हिंदी में लिखा गया है और खोज इंजन के लिए है")).isEqualTo("hi");
        assertThat(LanguageDetector.detectFromText("The distributed crawler is designed for web pages in the search engine")).isEqualTo("en");
        assertThat(LanguageDetector.detectFromText("El motor de búsqueda para las páginas web en español con enlaces")).isEqualTo("es");
    }
}
