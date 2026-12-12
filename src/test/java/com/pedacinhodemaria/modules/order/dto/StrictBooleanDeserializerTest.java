package com.pedacinhodemaria.modules.order.dto;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class StrictBooleanDeserializerTest {

    record Holder(@JsonDeserialize(using = StrictBooleanDeserializer.class) Boolean optIn, String other) {
    }

    private final ObjectMapper mapper = new ObjectMapper();

    private Holder read(String json) throws Exception {
        return mapper.readValue(json, Holder.class);
    }

    @Test
    void onlyTheJsonLiteralsTrueAndFalseAreRead() throws Exception {
        assertThat(read("{\"optIn\":true,\"other\":\"x\"}").optIn()).isTrue();
        assertThat(read("{\"optIn\":false}").optIn()).isFalse();
    }

    @Test
    void absentOrNullMeansNotInformed() throws Exception {
        assertThat(read("{\"other\":\"x\"}").optIn()).isNull();
        assertThat(read("{\"optIn\":null}").optIn()).isNull();
    }

    @Test
    void textNumbersAndStructuresAreNeverCoercedIntoAConsentAndDoNotBreakTheRequest() throws Exception {
        for (String invalid : new String[]{"\"true\"", "\"sim\"", "\"TRUE\"", "1", "0", "1.5", "[true]", "{\"v\":true}", "\"\""}) {
            Holder holder = read("{\"optIn\":" + invalid + ",\"other\":\"depois\"}");

            assertThat(holder.optIn()).as("valor: " + invalid).isNull();
            assertThat(holder.other()).as("o campo seguinte continua sendo lido: " + invalid).isEqualTo("depois");
        }
    }
}
