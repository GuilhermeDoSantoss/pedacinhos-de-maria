package com.pedacinhodemaria.shared.exception;

import com.pedacinhodemaria.testsupport.logging.LogCapture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Corpo malformado: o log diz em que rota e em que campo falhou, mas nunca o valor que o cliente enviou. A mensagem
 * do Jackson ecoa o valor ("Cannot deserialize value ... from String \"<valor>\"", "Unrecognized token '<valor>'"),
 * e o corpo de um pedido carrega nome, telefone e observação do cliente.
 */
class GlobalExceptionHandlerLogSafetyTest {

    private static final String SENTINEL = "VALOR-DO-CLIENTE-11987654321";

    enum Kind { A, B }

    record Probe(Kind kind, int quantity) {
    }

    @RestController
    static class ProbeController {
        @PostMapping("/t/probe")
        void probe(@RequestBody Probe body) {
        }
    }

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new ProbeController())
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void valorDeEnumInvalidoNaoVaiParaOLog() throws Exception {
        try (LogCapture log = LogCapture.of(GlobalExceptionHandler.class)) {
            mockMvc.perform(post("/t/probe").contentType(MediaType.APPLICATION_JSON)
                            .content("{\"kind\":\"" + SENTINEL + "\",\"quantity\":1}"))
                    .andExpect(status().isBadRequest());

            log.assertNoneContain(SENTINEL);
            assertThat(log.messages()).anyMatch(m -> m.contains("/t/probe") && m.contains("kind"));
        }
    }

    @Test
    void tokenInvalidoNaoVaiParaOLog() throws Exception {
        try (LogCapture log = LogCapture.of(GlobalExceptionHandler.class)) {
            mockMvc.perform(post("/t/probe").contentType(MediaType.APPLICATION_JSON)
                            .content("{\"kind\":\"A\",\"quantity\":" + SENTINEL + "}"))
                    .andExpect(status().isBadRequest());

            log.assertNoneContain(SENTINEL);
            assertThat(log.messages()).anyMatch(m -> m.contains("/t/probe"));
        }
    }
}
