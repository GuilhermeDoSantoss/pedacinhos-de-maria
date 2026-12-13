package com.pedacinhodemaria.modules.order.service;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

class OrderCodeGeneratorTest {

    private static final Pattern NEW_FORMAT = Pattern.compile("PM-[A-HJKMNP-Z2-9]{8}");

    private final OrderCodeGenerator generator = new OrderCodeGenerator();

    @Test
    void generatedCodesHaveThePrefixAndEightSymbolsFromTheUnambiguousAlphabet() {
        for (int i = 0; i < 10_000; i++) {
            String code = generator.generate();
            assertThat(NEW_FORMAT.matcher(code).matches()).as(code).isTrue();
            assertThat(code.substring(OrderCodeGenerator.PREFIX.length())).doesNotContainPattern("[01OIL]");
        }
    }

    @Test
    void alphabetHasThirtyOneDistinctSymbolsGivingAboutFortyBitsOfEntropy() {
        Set<Character> symbols = new HashSet<>();
        for (char c : OrderCodeGenerator.ALPHABET.toCharArray()) {
            symbols.add(c);
        }
        assertThat(symbols).hasSize(31);
        double bits = OrderCodeGenerator.CODE_LENGTH * (Math.log(31) / Math.log(2));
        assertThat(bits).isGreaterThan(39.0);
    }

    @Test
    void consecutiveCodesAreNotSequentialOrRepeated() {
        Set<String> codes = new HashSet<>();
        String previous = generator.generate();
        for (int i = 0; i < 5_000; i++) {
            String next = generator.generate();
            assertThat(next).isNotEqualTo(previous);
            assertThat(codes.add(next)).as("duplicado: " + next).isTrue();
            previous = next;
        }
    }

    @Test
    void everySymbolIsDrawnWithRoughlyUniformFrequency() {
        int[] counts = new int[128];
        int draws = 31_000;
        for (int i = 0; i < draws; i++) {
            String body = generator.generate().substring(OrderCodeGenerator.PREFIX.length());
            for (char c : body.toCharArray()) {
                counts[c]++;
            }
        }
        double expected = (double) draws * OrderCodeGenerator.CODE_LENGTH / OrderCodeGenerator.ALPHABET.length();
        for (char c : OrderCodeGenerator.ALPHABET.toCharArray()) {
            assertThat((double) counts[c]).as("símbolo " + c).isBetween(expected * 0.92, expected * 1.08);
        }
    }

    @Test
    void lookupFormatAcceptsLegacyAndNewCodes() {
        assertThat(OrderCodeGenerator.isWellFormedLookupCode("PM-ABCDE")).isTrue();
        assertThat(OrderCodeGenerator.isWellFormedLookupCode(generator.generate())).isTrue();
        assertThat(OrderCodeGenerator.isWellFormedLookupCode("a".repeat(32))).isTrue();
    }

    @Test
    void lookupFormatRejectsMalformedInput() {
        assertThat(OrderCodeGenerator.isWellFormedLookupCode(null)).isFalse();
        assertThat(OrderCodeGenerator.isWellFormedLookupCode("")).isFalse();
        assertThat(OrderCodeGenerator.isWellFormedLookupCode("a".repeat(33))).isFalse();
        assertThat(OrderCodeGenerator.isWellFormedLookupCode("../etc/passwd")).isFalse();
        assertThat(OrderCodeGenerator.isWellFormedLookupCode("PM-AB CD")).isFalse();
        assertThat(OrderCodeGenerator.isWellFormedLookupCode("PM-ABCDE\n")).isFalse();
        assertThat(OrderCodeGenerator.isWellFormedLookupCode("PM-ÁBCDE")).isFalse();
        assertThat(OrderCodeGenerator.isWellFormedLookupCode("{\"$ne\":null}")).isFalse();
    }
}
