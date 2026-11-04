package com.pedacinhodemaria.shared.exception;

import com.pedacinhodemaria.shared.dto.ApiError;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * S38 P2 — códigos HTTP corretos para erros do próprio Spring MVC, preservando ApiError e o
 * mapeamento de exceções de domínio. MockMvc standalone: exercita o DispatcherServlet real e o
 * GlobalExceptionHandler real, mas não a cadeia do Spring Security nem o container.
 *
 * Sem a correção do handler, os cenários 405, 415, 406, enum inválido e parâmetro ausente caem
 * em handleUnexpected (500).
 */
class GlobalExceptionHandlerHttpErrorsTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new ProbeController())
                .setControllerAdvice(handler)
                .build();
    }

    @Test
    void metodoNaoPermitidoRetorna405ComCabecalhoAllow() throws Exception {
        mockMvc.perform(post("/t/only-get"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(header().string("Allow", containsString("GET")))
                .andExpect(jsonPath("$.status").value(405))
                .andExpect(jsonPath("$.error").value("Method Not Allowed"))
                .andExpect(jsonPath("$.path").value("/t/only-get"));
    }

    @Test
    void contentTypeNaoSuportadoRetorna415() throws Exception {
        mockMvc.perform(post("/t/json").contentType(MediaType.TEXT_PLAIN).content("texto"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.status").value(415))
                .andExpect(jsonPath("$.message").value("Tipo de conteúdo não suportado"));
    }

    @Test
    void acceptIncompativelRetorna406SemCorpo() throws Exception {
        mockMvc.perform(get("/t/produces-json").accept(MediaType.APPLICATION_XML))
                .andExpect(status().isNotAcceptable())
                .andExpect(content().string(""));
    }

    @Test
    void enumInvalidoEmParametroRetorna400SemRefletirOValorEnviado() throws Exception {
        mockMvc.perform(get("/t/enum").param("color", "VALOR-ESTRANHO-XYZ"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message", containsString("color")))
                .andExpect(content().string(not(containsString("VALOR-ESTRANHO-XYZ"))));
    }

    @Test
    void parametroObrigatorioAusenteRetorna400() throws Exception {
        mockMvc.perform(get("/t/required"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Parâmetro obrigatório ausente: name"));
    }

    @Test
    void jsonSintaticamenteInvalidoContinuaRetornando400() throws Exception {
        mockMvc.perform(post("/t/json").contentType(MediaType.APPLICATION_JSON).content("{ nao e json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Corpo da requisição inválido"));
    }

    @Test
    void jsonExcessivamenteProfundoRetorna400() throws Exception {
        int depth = 1500; // acima do limite padrão de aninhamento do Jackson (1000)
        String body = "{\"a\":" + "[".repeat(depth) + "]".repeat(depth) + "}";

        mockMvc.perform(post("/t/json").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));
    }

    @Test
    void validacaoDeBeanContinuaRetornando400ComFieldErrors() throws Exception {
        mockMvc.perform(post("/t/valid").contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("Validation Failed"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("name"));
    }

    @Test
    void erroDeNegocioPreservaOStatusDoDominioEntreOutrosQueNaoSao404() throws Exception {
        mockMvc.perform(get("/t/business"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.message").value("regra de negócio violada"));
    }

    @Test
    void falhaInesperadaContinuaRetornando500SemVazarDetalhesInternos() throws Exception {
        mockMvc.perform(get("/t/boom"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.status").value(500))
                .andExpect(content().string(not(containsString("segredo-interno"))))
                .andExpect(content().string(not(containsString("IllegalStateException"))));
    }

    @Test
    void recursoInexistenteRetorna404SemRefletirOCaminho() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/menu/nao-existe");

        ResponseEntity<ApiError> response = handler.handleStandardWebException(
                new NoResourceFoundException(HttpMethod.GET, "api/v1/menu/nao-existe"), request);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().status()).isEqualTo(404);
        assertThat(response.getBody().message()).isEqualTo("Recurso não encontrado");
    }

    @Test
    void rotaSemHandlerRetorna404() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/x");

        ResponseEntity<ApiError> response = handler.handleStandardWebException(
                new NoHandlerFoundException("GET", "/x", HttpHeaders.EMPTY), request);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void corpoAcimaDoLimiteDetectadoNaLeituraRetorna413() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/orders");
        HttpMessageNotReadableException ex = new HttpMessageNotReadableException(
                "I/O error while reading input message",
                new RuntimeException("embrulho", new RequestBodyTooLargeException(16 * 1024)),
                mock(HttpInputMessage.class));

        ResponseEntity<ApiError> response = handler.handleMalformedRequestBody(ex, request);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.PAYLOAD_TOO_LARGE);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().status()).isEqualTo(413);
        assertThat(response.getBody().message()).doesNotContain("16384");
    }

    @Test
    void erroDeLeituraSemRelacaoComLimiteContinuaSendo400() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/orders");
        HttpMessageNotReadableException ex = new HttpMessageNotReadableException(
                "outro erro", new java.io.IOException("conexão interrompida"), mock(HttpInputMessage.class));

        ResponseEntity<ApiError> response = handler.handleMalformedRequestBody(ex, request);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    // ---- apoio ----------------------------------------------------------------

    enum Color { RED, BLUE }

    record Sample(@NotBlank(message = "nome obrigatório") String name) {
    }

    static class RuleViolation extends BusinessException {
        RuleViolation() {
            super("regra de negócio violada");
        }

        @Override
        public HttpStatus getHttpStatus() {
            return HttpStatus.UNPROCESSABLE_ENTITY;
        }
    }

    @RestController
    @RequestMapping("/t")
    static class ProbeController {

        @GetMapping("/only-get")
        public String onlyGet() {
            return "ok";
        }

        @GetMapping("/enum")
        public String enumParam(@RequestParam(required = false) Color color) {
            return String.valueOf(color);
        }

        @GetMapping("/required")
        public String required(@RequestParam String name) {
            return name;
        }

        @PostMapping(value = "/json", consumes = MediaType.APPLICATION_JSON_VALUE)
        public String json(@RequestBody Map<String, Object> body) {
            return "ok";
        }

        @PostMapping(value = "/valid", consumes = MediaType.APPLICATION_JSON_VALUE)
        public String valid(@Valid @RequestBody Sample body) {
            return "ok";
        }

        @GetMapping(value = "/produces-json", produces = MediaType.APPLICATION_JSON_VALUE)
        public Map<String, String> producesJson() {
            return Map.of("ok", "true");
        }

        @GetMapping("/business")
        public String business() {
            throw new RuleViolation();
        }

        @GetMapping("/boom")
        public String boom() {
            throw new IllegalStateException("segredo-interno");
        }
    }
}
