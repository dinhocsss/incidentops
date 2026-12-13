package com.incidentops.unit;

import com.incidentops.service.TextNormalizer;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TextNormalizerTest {

    @Test
    void normalizeActionTrimsLowercasesStripsPunctuationAndCollapsesSpaces() {
        String first = "  Verificar uso de CPU (pod: order-service_1)!  ";
        String second = "verificar   uso de cpu pod order/service-1?";
        String third = "VERIFICAR, uso; de: 'CPU' [pod] {order\\service.1}\"";

        String expected = "verificar uso de cpu pod order service 1";

        assertThat(TextNormalizer.normalizeAction(first)).isEqualTo(expected);
        assertThat(TextNormalizer.normalizeAction(second)).isEqualTo(expected);
        assertThat(TextNormalizer.normalizeAction(third)).isEqualTo(expected);
    }

    @Test
    void normalizeActionHandlesNullBlankAndPunctuationOnly() {
        assertThat(TextNormalizer.normalizeAction(null)).isEmpty();
        assertThat(TextNormalizer.normalizeAction("")).isEmpty();
        assertThat(TextNormalizer.normalizeAction("   \t\n  ")).isEmpty();
        assertThat(TextNormalizer.normalizeAction("...---___///()[]{}!?")).isEmpty();
    }

    @Test
    void normalizeActionPreservesUnicodeCharacters() {
        assertThat(TextNormalizer.normalizeAction("  Testar Conexão (HikariCP) - pool_size! "))
                .isEqualTo("testar conexão hikaricp pool size");
    }

    @Test
    void tokenizeSplitsOnNonAlphanumericDiscardsShortTokensAndDeduplicatesPreservingOrder() {
        List<String> tokens = TextNormalizer.tokenize(
                "HTTP_504 timeout no checkout: a b 1 order-service timeout HTTP-504 tráfego!"
        );

        assertThat(tokens).containsExactly("http", "504", "timeout", "no", "checkout", "order", "service", "tráfego");
    }

    @Test
    void tokenizeHandlesNullBlankAndShortOnlyInputs() {
        assertThat(TextNormalizer.tokenize(null)).isEmpty();
        assertThat(TextNormalizer.tokenize("   ")).isEmpty();
        assertThat(TextNormalizer.tokenize("a b c 1 - _ /")).isEmpty();
    }

    @Test
    void normalizeFilterTrimsLowercasesAndReturnsNullForBlank() {
        assertThat(TextNormalizer.normalizeFilter("  Order-Service  ")).isEqualTo("order-service");
        assertThat(TextNormalizer.normalizeFilter(null)).isNull();
        assertThat(TextNormalizer.normalizeFilter("   ")).isNull();
    }
}
