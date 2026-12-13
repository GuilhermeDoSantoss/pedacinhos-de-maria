package com.pedacinhodemaria.modules.order.service;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class WhatsAppPhoneKeyTest {

    @Test
    void theNationalNumberAndTheMetaIdentifierGiveTheSameKeyWithOrWithoutTheNinthDigit() {
        String stored = WhatsAppPhoneKey.fromNational("21999998888");

        assertThat(stored).isEqualTo("2199998888");
        assertThat(WhatsAppPhoneKey.fromWaId("5521999998888")).isEqualTo(stored);
        assertThat(WhatsAppPhoneKey.fromWaId("552199998888")).isEqualTo(stored);
        assertThat(WhatsAppPhoneKey.fromNational("2199998888")).isEqualTo(stored);
    }

    @Test
    void aLandlineHasItsOwnKey() {
        assertThat(WhatsAppPhoneKey.fromNational("2133334444")).isEqualTo("2133334444");
        assertThat(WhatsAppPhoneKey.fromWaId("552133334444")).isEqualTo("2133334444");
    }

    @Test
    void theAreaCode55IsNotConfusedWithTheCountryCode() {
        assertThat(WhatsAppPhoneKey.fromNational("55999998888")).isEqualTo("5599998888");
        assertThat(WhatsAppPhoneKey.fromWaId("5555999998888")).isEqualTo("5599998888");
    }

    @Test
    void differentNumbersNeverShareAKey() {
        assertThat(WhatsAppPhoneKey.fromNational("21999998888")).isNotEqualTo(WhatsAppPhoneKey.fromNational("21999998889"));
        assertThat(WhatsAppPhoneKey.fromNational("21999998888")).isNotEqualTo(WhatsAppPhoneKey.fromNational("11999998888"));
    }

    @Test
    void numbersOutsideTheExpectedFormatGiveNoKey() {
        assertThat(WhatsAppPhoneKey.fromNational(null)).isNull();
        assertThat(WhatsAppPhoneKey.fromNational("123")).isNull();
        assertThat(WhatsAppPhoneKey.fromNational("123456789012")).isNull();
        assertThat(WhatsAppPhoneKey.fromWaId("14155552671")).as("número de outro país").isNull();
        assertThat(WhatsAppPhoneKey.fromWaId(null)).isNull();
        assertThat(WhatsAppPhoneKey.fromWaId("")).isNull();
    }

    @Test
    void theKeyIsAlwaysAreaCodePlusTheLastEightDigitsSoCollisionsOnlyBlockMoreNeverLess() {
        // dois números diferentes só colidem se tiverem o mesmo DDD e os mesmos 8 últimos dígitos: o efeito é bloquear
        // um aviso a mais (lado seguro), nunca liberar um número revogado
        assertThat(WhatsAppPhoneKey.fromNational("21999998888")).isEqualTo(WhatsAppPhoneKey.fromNational("2199998888"));
        assertThat(WhatsAppPhoneKey.fromNational("21999998888")).isNotEqualTo(WhatsAppPhoneKey.fromNational("22999998888"));
        // consequência assumida da equivalência do nono dígito: um fixo e um "celular" hipotético que apenas insere o 9
        // diante dos mesmos 8 dígitos têm a mesma chave. Na numeração real os 8 dígitos de um celular começam em 6 a 9
        // e os de um fixo em 2 a 5, então não há par real assim; se houvesse, o resultado seria bloquear a mais.
        assertThat(WhatsAppPhoneKey.fromNational("2133334444")).isEqualTo(WhatsAppPhoneKey.fromNational("21933334444"));
        assertThat(WhatsAppPhoneKey.fromNational("2133334444")).isNotEqualTo(WhatsAppPhoneKey.fromNational("2133334445"));
    }

    @Test
    void formattedInputsAndExtraNoiseGiveTheSameKeyAsTheDigits() {
        assertThat(WhatsAppPhoneKey.fromNational("(21) 99999-8888")).isEqualTo("2199998888");
        assertThat(WhatsAppPhoneKey.fromWaId("+55 (21) 99999-8888")).isEqualTo("2199998888");
    }

    @Test
    void aWaIdWithOtherLengthsOrCountriesIsNotMatchedToAnyBrazilianNumber() {
        assertThat(WhatsAppPhoneKey.fromWaId("55219999")).isNull();
        assertThat(WhatsAppPhoneKey.fromWaId("5521999998888777")).isNull();
        assertThat(WhatsAppPhoneKey.fromWaId("351912345678")).isNull();
    }

    /** Mesmo número do lote misto de WhatsAppWebhookMongoIntegrationTest, que só roda com MongoDB (CI). */
    @Test
    void theNinthDigitIsDroppedEvenWhenTheNumberStartsWithNineEight() {
        assertThat(WhatsAppPhoneKey.fromWaId("5521988887777")).isEqualTo("2188887777");
        assertThat(WhatsAppPhoneKey.fromNational("21988887777")).isEqualTo("2188887777");
        assertThat(WhatsAppPhoneKey.fromWaId("5521988887777")).isNotEqualTo("2198887777");
    }
}
