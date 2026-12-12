package com.pedacinhodemaria.modules.order.dto;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ConsentTextVersionDeserializerTest {

    private record Holder(@com.fasterxml.jackson.databind.annotation.JsonDeserialize(using = ConsentTextVersionDeserializer.class) String version,
                          String next) {
    }

    private final ObjectMapper mapper = new ObjectMapper();

    private Holder read(String versionJson) throws Exception {
        return mapper.readValue("{\"version\":" + versionJson + ",\"next\":\"ok\"}", Holder.class);
    }

    @Test
    void aShortVersionLabelIsKept() throws Exception {
        for (String label : new String[]{"v1", "v2", "2026-11.a", "V_1-b"}) {
            assertThat(read("\"" + label + "\"").version()).as(label).isEqualTo(label);
        }
        assertThat(read("\"" + "a".repeat(ConsentTextVersionDeserializer.MAX_LENGTH) + "\"").version()).hasSize(32);
    }

    @Test
    void theLengthBoundaryIsExact() throws Exception {
        assertThat(read("\"" + "a".repeat(33) + "\"").version()).isNull();
    }

    @Test
    void anythingElseBecomesNullAndTheFollowingFieldsAreStillRead() throws Exception {
        for (String invalid : new String[]{"null", "\"\"", "\" v1\"", "\"v1\\n\"", "\"v1;\"", "\"vé1\"", "0", "false", "[1,[2]]", "{\"x\":{\"y\":1}}"}) {
            Holder holder = read(invalid);

            assertThat(holder.version()).as(invalid).isNull();
            assertThat(holder.next()).as("seguinte, após " + invalid).isEqualTo("ok");
        }
    }
}
