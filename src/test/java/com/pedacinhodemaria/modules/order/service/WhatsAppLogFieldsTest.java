package com.pedacinhodemaria.modules.order.service;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import com.pedacinhodemaria.testsupport.logging.LogCapture;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Campos seguros para os logs do WhatsApp. Todos os valores são fictícios: nenhum telefone, wamid, código de pedido ou
 * segredo real aparece aqui.
 */
class WhatsAppLogFieldsTest {

    private static final String SECRET_A = "app-secret-ficticio-0001-aaaaaaaa";
    private static final String SECRET_B = "app-secret-ficticio-0002-bbbbbbbb";
    private static final String PHONE = "11987654321";
    private static final String WAMID_1 = "wamid.HBgNNTUxMTk4NzY1NDMyMRUCABIYFDNBRkFLRUZBS0VGQUtFRkFLRQA=";
    private static final String WAMID_2 = "wamid.HBgNNTUxMTk4NzY1NDMyMRUCABIYFDNBRkFLRUZBS0VGQUtFRkFLRQB=";
    private static final String REF_FORMAT = "v1\\.[0-9a-f]{8}\\.[0-9a-f]{24}";

    // ------------------------------------------------------------------ referência do wamid (HMAC)

    @Nested
    class MessageReference {

        @Test
        void theSameSecretGivesTheSameReferenceInAnyInstanceSoSendAndWebhookCorrelateAcrossRestarts() {
            WhatsAppLogFields first = WhatsAppLogFields.fromAppSecret(SECRET_A);
            WhatsAppLogFields afterRestart = WhatsAppLogFields.fromAppSecret(SECRET_A);

            assertThat(first.messageRef(WAMID_1)).isEqualTo(afterRestart.messageRef(WAMID_1)).matches(REF_FORMAT);
            assertThat(first.keyId()).isEqualTo(afterRestart.keyId()).matches("[0-9a-f]{8}");
            assertThat(first.correlationAvailable()).isTrue();
        }

        @Test
        void distinctIdentifiersGiveDistinctReferences() {
            WhatsAppLogFields fields = WhatsAppLogFields.fromAppSecret(SECRET_A);
            assertThat(fields.messageRef(WAMID_1)).isNotEqualTo(fields.messageRef(WAMID_2));

            Set<String> refs = new HashSet<>();
            for (int i = 0; i < 2_000; i++) {
                refs.add(fields.messageRef("wamid.ficticio." + i));
            }
            assertThat(refs).hasSize(2_000);
        }

        @Test
        void rotatingTheSecretChangesBothTheReferenceAndTheKeyId() {
            WhatsAppLogFields before = WhatsAppLogFields.fromAppSecret(SECRET_A);
            WhatsAppLogFields after = WhatsAppLogFields.fromAppSecret(SECRET_B);

            assertThat(after.keyId()).isNotEqualTo(before.keyId());
            assertThat(after.messageRef(WAMID_1)).isNotEqualTo(before.messageRef(WAMID_1));
            assertThat(after.messageRef(WAMID_1)).contains("." + after.keyId() + ".");
        }

        @Test
        void theReferenceIsNeitherAPlainHashNorAnHmacWithTheRawSecret() throws Exception {
            String hex = WhatsAppLogFields.fromAppSecret(SECRET_A).messageRef(WAMID_1).substring(12);

            String plainHash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(WAMID_1.getBytes(StandardCharsets.UTF_8)));
            String rawSecretHmac = HexFormat.of().formatHex(hmac(SECRET_A.getBytes(StandardCharsets.UTF_8), WAMID_1));

            assertThat(plainHash).doesNotContain(hex);
            assertThat(rawSecretHmac).doesNotContain(hex);
        }

        @Test
        void theReferenceKeepsNoFragmentOfTheIdentifierNorOfThePhone() {
            String ref = WhatsAppLogFields.fromAppSecret(SECRET_A).messageRef(WAMID_1);

            for (int i = 0; i + 4 <= WAMID_1.length(); i++) {
                assertThat(ref).doesNotContain(WAMID_1.substring(i, i + 4));
            }
            assertThat(ref).doesNotContain(PHONE).doesNotContain("5511");
        }

        @Test
        void withoutAUsableSecretThereIsExplicitlyNoCorrelationAndNothingDerivedFromTheIdentifier() {
            for (String unusable : new String[]{null, "", "   ", "curto-demais", "segredo com espacos 1234567890",
                    "segredo\tcom-tab-1234567890", "segredo\ncom-quebra-123456789"}) {
                WhatsAppLogFields fields = WhatsAppLogFields.fromAppSecret(unusable);

                assertThat(fields.correlationAvailable()).as(String.valueOf(unusable)).isFalse();
                assertThat(fields.keyId()).isEqualTo(WhatsAppLogFields.NO_KEY);
                assertThat(fields.messageRef(WAMID_1)).isEqualTo(WhatsAppLogFields.UNAVAILABLE);
                assertThat(fields.messageRef(WAMID_2)).as("constante: não correlaciona nada")
                        .isEqualTo(WhatsAppLogFields.UNAVAILABLE);
            }
        }

        @Test
        void absentOrOversizedIdentifiersProduceNoReference() {
            WhatsAppLogFields fields = WhatsAppLogFields.fromAppSecret(SECRET_A);

            assertThat(fields.messageRef(null)).isEqualTo(WhatsAppLogFields.ABSENT);
            assertThat(fields.messageRef("")).isEqualTo(WhatsAppLogFields.ABSENT);
            assertThat(fields.messageRef("   ")).isEqualTo(WhatsAppLogFields.ABSENT);
            assertThat(fields.messageRef("w".repeat(WhatsAppLogFields.MAX_IDENTIFIER_CHARS + 1)))
                    .isEqualTo(WhatsAppLogFields.INVALID);
            assertThat(fields.messageRef("wamid.\r\nlinha-forjada")).as("o HMAC aceita qualquer texto e nada vaza")
                    .matches(REF_FORMAT);
        }

        @Test
        void noResultNorToStringNorFieldCarriesTheSecretOrTheDerivedKey() throws Exception {
            WhatsAppLogFields fields = WhatsAppLogFields.fromAppSecret(SECRET_A);
            byte[] derived = hmac(SECRET_A.getBytes(StandardCharsets.UTF_8), WhatsAppLogFields.KEY_DERIVATION_LABEL);
            String derivedHex = HexFormat.of().formatHex(derived);
            String secretHex = HexFormat.of().formatHex(SECRET_A.getBytes(StandardCharsets.UTF_8));

            for (String output : new String[]{fields.toString(), fields.keyId(), fields.messageRef(WAMID_1)}) {
                assertThat(output).doesNotContain(SECRET_A).doesNotContain(secretHex.substring(0, 16))
                        .doesNotContain(derivedHex.substring(0, 16));
            }
            assertThat(derivedHex).as("o kid não é um pedaço da subchave").doesNotContain(fields.keyId());
            assertThat(secretHex).as("o kid não é um pedaço do segredo").doesNotContain(fields.keyId());

            for (Field field : WhatsAppLogFields.class.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers())) {
                    continue;
                }
                field.setAccessible(true);
                assertThat(field.get(fields)).as("campo " + field.getName() + " não guarda o segredo em texto")
                        .isNotEqualTo(SECRET_A);
            }
        }
    }

    // ------------------------------------------------------------------ código do pedido

    @Nested
    class OrderCode {

        @Test
        void aCurrentCodeKeepsOnlyThePrefixAndTheLastThreeSymbols() {
            assertThat(WhatsAppLogFields.order("PM-K7R2M9QX")).isEqualTo("PM-*****9QX");
        }

        @Test
        void theMaskDoesNotRevealTheLength() {
            assertThat(WhatsAppLogFields.order("PM-K7R2M9QXAB")).isEqualTo("PM-*****XAB");
        }

        @Test
        void shortAndLegacyCodesAreFullyMasked() {
            assertThat(WhatsAppLogFields.order("PM-AB3CD")).isEqualTo("PM-*****");
            assertThat(WhatsAppLogFields.order("PM-K7R2M9Q")).isEqualTo("PM-*****");
            assertThat(WhatsAppLogFields.order("PM-")).isEqualTo("PM-*****");
        }

        @Test
        void malformedOrAbsentCodesRevealNothing() {
            assertThat(WhatsAppLogFields.order(null)).isEqualTo(WhatsAppLogFields.ABSENT);
            assertThat(WhatsAppLogFields.order("")).isEqualTo(WhatsAppLogFields.ABSENT);
            assertThat(WhatsAppLogFields.order("  ")).isEqualTo(WhatsAppLogFields.ABSENT);
            assertThat(WhatsAppLogFields.order("pm-k7r2m9qx")).isEqualTo("***");
            assertThat(WhatsAppLogFields.order("XX-K7R2M9QX")).isEqualTo("***");
            assertThat(WhatsAppLogFields.order(PHONE)).isEqualTo("***");
            assertThat(WhatsAppLogFields.order("PM-K7R2M\r\nFAKE")).isEqualTo("PM-*****");
            assertThat(WhatsAppLogFields.order("PM-K7R2M9Q\u001b[31m")).isEqualTo("PM-*****");
            assertThat(WhatsAppLogFields.order("PM-" + "A".repeat(40))).isEqualTo("PM-*****");
        }
    }

    // ------------------------------------------------------------------ texto livre

    @Nested
    class FreeText {

        @Test
        void lineBreaksEscapeAndAsciiControlsCannotForgeLogLines() {
            String result = WhatsAppLogFields.safe("ana\r\nWHATSAPP_READY_ACCEPTED_BY_API order=x\u001b[31m\u0000\u007f\t");

            assertThat(result).doesNotContain("\r").doesNotContain("\n").doesNotContain("\u001b")
                    .doesNotContain("\u0000").doesNotContain("\u007f").doesNotContain("\t").doesNotContain(" ");
            assertThat(result.chars()).allMatch(c -> c >= 0x20 && c != 0x7f);
        }

        @Test
        void unicodeSeparatorsAndInvisibleFormatCharactersAreRemoved() {
            String result = WhatsAppLogFields.safe("a b c\u0085d‮e​f g");

            assertThat(result).doesNotContain(" ").doesNotContain(" ").doesNotContain("\u0085")
                    .doesNotContain("‮").doesNotContain("​").doesNotContain(" ").startsWith("a");
        }

        @Test
        void longValuesAreTruncatedWithoutSplittingCharacters() {
            String result = WhatsAppLogFields.safe("x".repeat(500));
            assertThat(result).hasSize(WhatsAppLogFields.MAX_FIELD_CHARS + 1).endsWith("…");

            String emoji = WhatsAppLogFields.safe("😀".repeat(100));
            assertThat(emoji.codePointCount(0, emoji.length())).isEqualTo(WhatsAppLogFields.MAX_FIELD_CHARS + 1);
            assertThat(emoji.chars().filter(c -> Character.isSurrogate((char) c)).count() % 2).isZero();
        }

        @Test
        void absentValuesAreMarkedAndOrdinaryValuesKept() {
            assertThat(WhatsAppLogFields.safe(null)).isEqualTo(WhatsAppLogFields.ABSENT);
            assertThat(WhatsAppLogFields.safe("")).isEqualTo(WhatsAppLogFields.ABSENT);
            assertThat(WhatsAppLogFields.safe("ana.silva@exemplo.test")).isEqualTo("ana.silva@exemplo.test");
        }

        @Test
        void sanitizingIsNotRedactionSoSensitiveValuesMustNeverBePassedToIt() {
            // Proposital: safe() só neutraliza caracteres perigosos e limita tamanho; um telefone continua telefone.
            assertThat(WhatsAppLogFields.safe(PHONE)).contains(PHONE);
        }
    }

    // ------------------------------------------------------------------ exceções

    @Nested
    class ErrorType {

        @Test
        void neverIncludesTheMessageNorTheCause() {
            IllegalStateException ex = new IllegalStateException("E11000 dup key: { _id: \"" + PHONE + "\" }",
                    new RuntimeException("cluster0.segredo.mongodb.net " + SECRET_A));

            String result = WhatsAppLogFields.errorType(ex);

            assertThat(result).startsWith("IllegalStateException@").doesNotContain(PHONE).doesNotContain("E11000")
                    .doesNotContain("segredo").doesNotContain(SECRET_A).doesNotContain("RuntimeException");
        }

        @Test
        void pointsToTheFirstFrameOfTheProject() {
            String result = WhatsAppLogFields.errorType(new IllegalArgumentException("x"));

            assertThat(result).matches("IllegalArgumentException@WhatsAppLogFieldsTest\\$ErrorType\\.pointsToTheFirstFrameOfTheProject:\\d+");
        }

        @Test
        void withoutProjectFramesOrWithoutExceptionItStaysMinimal() {
            RuntimeException noStack = new RuntimeException("segredo");
            noStack.setStackTrace(new StackTraceElement[0]);

            assertThat(WhatsAppLogFields.errorType(noStack)).isEqualTo("RuntimeException");
            assertThat(WhatsAppLogFields.errorType(null)).isEqualTo(WhatsAppLogFields.ABSENT);
            assertThat(WhatsAppLogFields.errorType(new RuntimeException("mensagem-secreta") { }))
                    .doesNotContain("mensagem-secreta").isNotBlank();
        }
    }

    // ------------------------------------------------------------------ fbtrace_id

    @Nested
    class TraceId {

        @Test
        void onlyAShortTokenOfSafeCharactersIsKept() {
            assertThat(WhatsAppLogFields.trace("AbC_123-xyz")).isEqualTo("AbC_123-xyz");
            assertThat(WhatsAppLogFields.trace("A".repeat(64))).hasSize(64);
        }

        @Test
        void anythingElseBecomesInvalidOrAbsent() {
            assertThat(WhatsAppLogFields.trace("A".repeat(65))).isEqualTo(WhatsAppLogFields.INVALID);
            assertThat(WhatsAppLogFields.trace("abc\r\nWHATSAPP_FAKE")).isEqualTo(WhatsAppLogFields.INVALID);
            assertThat(WhatsAppLogFields.trace("abc def")).isEqualTo(WhatsAppLogFields.INVALID);
            assertThat(WhatsAppLogFields.trace("\u001b[31m")).isEqualTo(WhatsAppLogFields.INVALID);
            assertThat(WhatsAppLogFields.trace(null)).isEqualTo(WhatsAppLogFields.ABSENT);
            assertThat(WhatsAppLogFields.trace("")).isEqualTo(WhatsAppLogFields.ABSENT);
        }
    }

    // ------------------------------------------------------------------ LogCapture (ferramenta de teste)

    @Nested
    class LogCaptureTool {

        private static final String LOGGER = "com.pedacinhodemaria.testsupport.logcapture.amostra";

        @Test
        void logLinesBuiltOnlyFromSafeFieldsCarryNoSensitiveValue() {
            WhatsAppLogFields fields = WhatsAppLogFields.fromAppSecret(SECRET_A);
            try (LogCapture capture = LogCapture.of(LOGGER)) {
                LoggerFactory.getLogger(LOGGER).error("WHATSAPP_SAMPLE order={} mref={} errorType={} trace={} by={}",
                        WhatsAppLogFields.order("PM-K7R2M9QX"), fields.messageRef(WAMID_1),
                        WhatsAppLogFields.errorType(new IllegalStateException(PHONE)),
                        WhatsAppLogFields.trace("abc\r\nx"), WhatsAppLogFields.safe("ana\r\nFAKE"));

                assertThat(capture.events()).hasSize(1);
                capture.assertNoneContain("PM-K7R2M9QX", WAMID_1, PHONE, SECRET_A, "\r", "\n");
                capture.assertNoThrowable();
            }
        }

        @Test
        void detectsASensitiveValueInTheMessageArgumentsOrMdc() {
            try (LogCapture capture = LogCapture.of(LOGGER)) {
                LoggerFactory.getLogger(LOGGER).info("telefone={}", PHONE);

                assertThatThrownBy(() -> capture.assertNoneContain(PHONE)).isInstanceOf(AssertionError.class);
            }
            try (LogCapture capture = LogCapture.of(LOGGER)) {
                org.slf4j.MDC.put("phone", PHONE);
                try {
                    LoggerFactory.getLogger(LOGGER).info("sem dado na mensagem");
                } finally {
                    org.slf4j.MDC.remove("phone");
                }
                assertThatThrownBy(() -> capture.assertNoneContain(PHONE)).isInstanceOf(AssertionError.class);
            }
        }

        @Test
        void detectsAThrowableAndSensitiveTextInsideItsChain() {
            try (LogCapture capture = LogCapture.of(LOGGER)) {
                LoggerFactory.getLogger(LOGGER).error("falha", new IllegalStateException("x",
                        new RuntimeException("dup key " + PHONE)));

                assertThatThrownBy(capture::assertNoThrowable).isInstanceOf(AssertionError.class);
                assertThatThrownBy(() -> capture.assertNoneContain(PHONE)).isInstanceOf(AssertionError.class);
            }
        }

        @Test
        void closingDetachesTheAppenderRestoresTheLevelAndStopsCapturing() {
            Logger logger = (Logger) LoggerFactory.getLogger(LOGGER);
            logger.setLevel(Level.WARN);
            try {
                LogCapture capture = LogCapture.of(LOGGER);
                LoggerFactory.getLogger(LOGGER).debug("capturado mesmo com o nível WARN configurado");
                assertThat(capture.events()).hasSize(1);
                capture.close();

                assertThat(logger.getLevel()).isEqualTo(Level.WARN);
                assertThat(logger.iteratorForAppenders()).toIterable()
                        .noneMatch(appender -> appender.getName() != null && appender.getName().startsWith("LogCapture-"));
                LoggerFactory.getLogger(LOGGER).warn("depois de fechar");
                assertThat(capture.events()).hasSize(1);
            } finally {
                logger.setLevel(null);
            }
        }

        @Test
        void capturesAreIsolatedPerLogger() {
            try (LogCapture first = LogCapture.of(LOGGER + ".a"); LogCapture second = LogCapture.of(LOGGER + ".b")) {
                LoggerFactory.getLogger(LOGGER + ".a").info("só no primeiro");

                assertThat(first.messages()).containsExactly("só no primeiro");
                assertThat(second.events()).isEmpty();
            }
        }
    }

    private static byte[] hmac(byte[] key, String data) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
    }
}
