package com.pedacinhodemaria.config;

import com.pedacinhodemaria.shared.exception.GlobalExceptionHandler;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * S38 P4 — cadeia real: RequestBodyLimitFilter → DispatcherServlet → Jackson →
 * GlobalExceptionHandler. Prova que a exceção lançada no meio da leitura do corpo (caminho sem
 * Content-Length) chega ao cliente como 413 ApiError e que o controller não é executado.
 * É MockMvc standalone: não exercita o Tomcat nem o Spring Security.
 */
class RequestBodyLimitMvcIntegrationTest {

    private static final int LIMIT = 64;

    private final AtomicInteger controllerCalls = new AtomicInteger();
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        RequestBodyLimitFilter limit = new RequestBodyLimitFilter(List.of(), LIMIT, new HttpErrorResponseWriter(List.of()));
        mockMvc = MockMvcBuilders.standaloneSetup(new ProbeController(controllerCalls))
                .addFilters(new HideContentLengthFilter(), limit)
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void corpoAcimaDoLimiteSemContentLengthVira413ApiErrorENaoExecutaOController() throws Exception {
        String body = "{\"nome\":\"" + "x".repeat(200) + "\"}";

        mockMvc.perform(post("/api/t/json").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.status").value(413))
                .andExpect(jsonPath("$.error").value("Payload Too Large"))
                .andExpect(jsonPath("$.path").value("/api/t/json"))
                .andExpect(content().string(not(containsString("RequestBodyTooLargeException"))));

        assertThat(controllerCalls.get()).isZero();
    }

    @Test
    void corpoDentroDoLimiteSemContentLengthChegaAoControllerNormalmente() throws Exception {
        mockMvc.perform(post("/api/t/json").contentType(MediaType.APPLICATION_JSON).content("{\"nome\":\"ana\"}"))
                .andExpect(status().isOk())
                .andExpect(content().string("ok"));

        assertThat(controllerCalls.get()).isEqualTo(1);
    }

    @Test
    void contentLengthDeclaradoAcimaDoLimiteERejeitadoPeloFiltroSemChegarAoController() throws Exception {
        MockMvc withDeclaredLength = MockMvcBuilders.standaloneSetup(new ProbeController(controllerCalls))
                .addFilters(new RequestBodyLimitFilter(List.of(), LIMIT, new HttpErrorResponseWriter(List.of())))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
        String body = "{\"nome\":\"" + "x".repeat(200) + "\"}";

        withDeclaredLength.perform(post("/api/t/json").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.status").value(413));

        assertThat(controllerCalls.get()).isZero();
    }

    @Test
    void jsonMalformadoDentroDoLimiteContinuaSendo400() throws Exception {
        mockMvc.perform(post("/api/t/json").contentType(MediaType.APPLICATION_JSON).content("{ nao e json"))
                .andExpect(status().isBadRequest());

        assertThat(controllerCalls.get()).isZero();
    }

    // ---- apoio ----------------------------------------------------------------

    /** Faz o Content-Length parecer ausente (como em Transfer-Encoding: chunked) para forçar a leitura em streaming. */
    private static final class HideContentLengthFilter extends OncePerRequestFilter {
        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                throws ServletException, IOException {
            chain.doFilter(new HttpServletRequestWrapper(request) {
                @Override
                public long getContentLengthLong() {
                    return -1;
                }

                @Override
                public int getContentLength() {
                    return -1;
                }
            }, response);
        }
    }

    @RestController
    @RequestMapping("/api/t")
    static class ProbeController {

        private final AtomicInteger calls;

        ProbeController(AtomicInteger calls) {
            this.calls = calls;
        }

        @PostMapping(value = "/json", consumes = MediaType.APPLICATION_JSON_VALUE)
        public String json(@RequestBody Map<String, Object> body) {
            calls.incrementAndGet();
            return "ok";
        }
    }
}
