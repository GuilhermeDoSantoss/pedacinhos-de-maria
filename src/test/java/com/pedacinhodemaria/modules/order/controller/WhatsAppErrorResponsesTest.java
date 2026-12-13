package com.pedacinhodemaria.modules.order.controller;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pedacinhodemaria.config.SecurityConfig;
import com.pedacinhodemaria.modules.auth.domain.UserRole;
import com.pedacinhodemaria.modules.auth.security.JwtAuthenticationFilter;
import com.pedacinhodemaria.modules.auth.security.JwtService;
import com.pedacinhodemaria.modules.order.service.CreateOrderUseCase;
import com.pedacinhodemaria.modules.order.service.OrderQueryService;
import com.pedacinhodemaria.modules.order.service.PickupTimePolicy;
import com.pedacinhodemaria.modules.order.service.RevokeWhatsAppConsentUseCase;
import com.pedacinhodemaria.modules.order.service.SendOrderReadyWhatsAppMessageUseCase;
import com.pedacinhodemaria.shared.dto.ApiError;
import com.pedacinhodemaria.shared.exception.BusinessException;
import com.pedacinhodemaria.shared.exception.GlobalExceptionHandler;
import com.pedacinhodemaria.shared.exception.OrderNotFoundException;
import com.pedacinhodemaria.shared.exception.OrderNotReadyForNotificationException;
import com.pedacinhodemaria.shared.exception.PhoneNumberNotAvailableException;
import com.pedacinhodemaria.shared.exception.ReadyNotificationConfirmationRequiredException;
import com.pedacinhodemaria.shared.exception.ReadyNotificationConflictException;
import com.pedacinhodemaria.shared.exception.ReadyNotificationNotRecordedException;
import com.pedacinhodemaria.shared.exception.WhatsAppConsentRequiredException;
import com.pedacinhodemaria.shared.exception.WhatsAppConsentRevokedException;
import com.pedacinhodemaria.shared.exception.WhatsAppResultUnknownException;
import com.pedacinhodemaria.testsupport.logging.LogCapture;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.Arguments;
import org.springframework.http.HttpStatus;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.mock.http.MockHttpInputMessage;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.handler.HandlerExceptionResolverComposite;
import org.springframework.web.servlet.mvc.method.annotation.ExceptionHandlerExceptionResolver;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Advice restrito do WhatsApp na configuração real do Spring MVC (SecurityFilterChain de verdade, advices registrados
 * explicitamente): mesma resposta que o handler global daria, log sem código completo, sem dado de infraestrutura e sem
 * exceção anexada, e nenhuma interferência fora dos dois controllers e dos oito tipos tratados. Valores fictícios.
 */
@WebMvcTest(controllers = {OrderController.class, WhatsAppConsentController.class})
@Import({SecurityConfig.class, JwtAuthenticationFilter.class, JwtService.class, GlobalExceptionHandler.class,
        WhatsAppErrorResponses.class, WhatsAppErrorResponsesTest.OtherController.class})
@ActiveProfiles("test")
class WhatsAppErrorResponsesTest {

    private static final String CODE = "PM-K7R2M9QX";
    private static final String MASKED = "PM-*****9QX";
    private static final String READY = "/api/v1/orders/" + CODE + "/whatsapp-ready-message";
    private static final String OPT_OUT = "/api/v1/orders/" + CODE + "/whatsapp-opt-out";
    private static final String OTHER = "/api/v1/kitchen/e2c-teste/" + CODE;
    private static final String GENERIC_500 = "Ocorreu um erro inesperado. Tente novamente em instantes.";
    private static final String PHONE = "11987654321";
    private static final String WA_ID = "5511987654321";
    private static final String WAMID = "wamid.HBgNNTUxMTk4NzY1NDMyMRUCABIYFDNBRkFLRUZBS0VGQUtFRkFLRQA=";
    private static final String SECRET = "app-secret-ficticio-0001-aaaaaaaa";
    private static final String INFRA = "E11000 dup key: { _id: \"" + PHONE + "\" } cluster0.segredo.mongodb.net "
            + CODE + " " + WAMID + " " + WA_ID + " " + SECRET + " {\"body\":\"PARAR\"}";
    private static final String GLOBAL_LOGGER = GlobalExceptionHandler.class.getName();

    @Value("${jwt.secret}") private String jwtSecret;
    @Autowired private MockMvc mockMvc;
    @Autowired private JwtService jwtService;
    @Autowired private ObjectMapper objectMapper;
    @Autowired @Qualifier("handlerExceptionResolver") private HandlerExceptionResolver handlerExceptionResolver;

    @MockBean private CreateOrderUseCase createOrderUseCase;
    @MockBean private OrderQueryService orderQueryService;
    @MockBean private PickupTimePolicy pickupTimePolicy;
    @MockBean private SendOrderReadyWhatsAppMessageUseCase sendUseCase;
    @MockBean private RevokeWhatsAppConsentUseCase revokeUseCase;

    private LogCapture adviceLog;
    private LogCapture globalLog;

    @BeforeEach
    void resetOtherController() {
        OtherController.failure = null;
    }

    @BeforeEach
    void captureLogs() {
        adviceLog = LogCapture.of(WhatsAppErrorResponses.class);
        globalLog = LogCapture.of(GLOBAL_LOGGER);
    }

    @AfterEach
    void releaseLogs() {
        adviceLog.close();
        globalLog.close();
    }

    /** Controller fora do escopo do advice, sob /api/v1/kitchen/** (KITCHEN/OWNER). Só existe neste teste. */
    @RestController
    static class OtherController {
        static volatile RuntimeException failure;

        @PostMapping("/api/v1/kitchen/e2c-teste/{orderCode}")
        ResponseEntity<Void> fail(@PathVariable String orderCode) {
            throw failure;
        }
    }

    static Stream<BusinessException> theSevenHandledBusinessExceptions() {
        return Stream.of(new OrderNotReadyForNotificationException(CODE), new ReadyNotificationConflictException(CODE),
                new ReadyNotificationConfirmationRequiredException(CODE), new ReadyNotificationNotRecordedException(CODE),
                new WhatsAppConsentRequiredException(CODE), new WhatsAppConsentRevokedException(CODE),
                new PhoneNumberNotAvailableException(CODE));
    }

    // ---------- 1-5. paridade dos sete tipos de negócio ----------

    @ParameterizedTest
    @MethodSource("theSevenHandledBusinessExceptions")
    void eachHandledBusinessExceptionGetsExactlyTheGlobalResponseAndASafeSingleLogLine(BusinessException failure)
            throws Exception {
        doThrow(failure).when(sendUseCase).execute(anyString(), anyBoolean(), any());
        Map<String, Object> expected = globalBusinessBody(failure, READY);

        MvcResult result = mockMvc.perform(post(READY).header("Authorization", kitchen())).andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(failure.getHttpStatus().value());
        assertThat(bodyWithoutTimestamp(result)).isEqualTo(expected);
        assertThat(globalLog.events()).as("o handler global não registra de novo").isEmpty();
        assertThat(adviceLog.messages()).singleElement().asString()
                .isEqualTo("WHATSAPP_HTTP_ERROR route=/api/v1/orders/{orderCode}/whatsapp-ready-message order=" + MASKED
                        + " status=" + failure.getHttpStatus().value() + " type=" + failure.getClass().getSimpleName());
        assertSafe(adviceLog);
    }

    @Test
    void theOptOutEndpointIsCoveredWithTheSameParity() throws Exception {
        PhoneNumberNotAvailableException failure = new PhoneNumberNotAvailableException(CODE);
        doThrow(failure).when(revokeUseCase).execute(anyString(), any());
        Map<String, Object> expected = globalBusinessBody(failure, OPT_OUT);

        MvcResult result = mockMvc.perform(post(OPT_OUT).header("Authorization", kitchen())).andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(422);
        assertThat(bodyWithoutTimestamp(result)).isEqualTo(expected);
        assertThat(globalLog.events()).isEmpty();
        assertThat(adviceLog.messages()).singleElement().asString().contains("route=/api/v1/orders/{orderCode}/whatsapp-opt-out")
                .contains("order=" + MASKED).contains("status=422");
        assertSafe(adviceLog);
    }

    // ---------- 8. exceção de transporte ----------

    @Test
    void theTransportExceptionKeepsTheGeneric500AndLogsOnlySafeFields() throws Exception {
        doThrow(WhatsAppEndpointFailureException.of("READY_MESSAGE",
                new IllegalStateException(INFRA, new RuntimeException(INFRA))))
                .when(sendUseCase).execute(anyString(), anyBoolean(), any());
        Map<String, Object> expected = globalUnexpectedBody(READY);

        MvcResult result = mockMvc.perform(post(READY).header("Authorization", kitchen())).andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(500);
        assertThat(bodyWithoutTimestamp(result)).isEqualTo(expected).containsEntry("message", GENERIC_500);
        assertThat(result.getResponse().getContentAsString(StandardCharsets.UTF_8)).doesNotContain(PHONE).doesNotContain("E11000")
                .doesNotContain(WAMID).doesNotContain(SECRET).doesNotContain("PARAR");
        assertThat(globalLog.events()).isEmpty();
        assertThat(adviceLog.messages()).singleElement().asString()
                .startsWith("WHATSAPP_HTTP_FAILURE route=/api/v1/orders/{orderCode}/whatsapp-ready-message order=" + MASKED
                        + " status=500 endpoint=READY_MESSAGE errorType=IllegalStateException@");
        assertSafe(adviceLog);
    }

    @Test
    void theTransportExceptionIsAlsoHandledOnTheOptOutEndpoint() throws Exception {
        doThrow(WhatsAppEndpointFailureException.of("OPT_OUT", new IllegalStateException(INFRA)))
                .when(revokeUseCase).execute(anyString(), any());
        Map<String, Object> expected = globalUnexpectedBody(OPT_OUT);

        MvcResult result = mockMvc.perform(post(OPT_OUT).header("Authorization", kitchen())).andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(500);
        assertThat(bodyWithoutTimestamp(result)).isEqualTo(expected);
        assertThat(globalLog.events()).isEmpty();
        assertThat(adviceLog.messages()).singleElement().asString().contains("endpoint=OPT_OUT");
        assertSafe(adviceLog);
    }

    // ---------- 7. o que o advice não cobre continua no tratamento original ----------

    @Test
    void uncoveredBusinessExceptionsOnWhatsAppEndpointsStayWithTheGlobalHandler() throws Exception {
        doThrow(new OrderNotFoundException(CODE)).when(sendUseCase).execute(anyString(), anyBoolean(), any());
        assertThat(mockMvc.perform(post(READY).header("Authorization", kitchen())).andReturn().getResponse().getStatus())
                .isEqualTo(404);

        doThrow(new WhatsAppResultUnknownException("TIMEOUT", true)).when(sendUseCase).execute(anyString(), anyBoolean(), any());
        assertThat(mockMvc.perform(post(READY).header("Authorization", kitchen())).andReturn().getResponse().getStatus())
                .isEqualTo(504);

        assertThat(adviceLog.events()).isEmpty();
        assertThat(globalLog.messages()).hasSize(2).allMatch(m -> m.startsWith("Erro de negócio: "));
    }

    @Test
    void anInfrastructureFailureOnAWhatsAppEndpointIsConvertedByTheControllerAndNeverReachesTheGlobalHandler()
            throws Exception {
        doThrow(new IllegalStateException(INFRA, new RuntimeException(INFRA))).when(sendUseCase)
                .execute(anyString(), anyBoolean(), any());
        Map<String, Object> expected = globalUnexpectedBody(READY);

        MvcResult result = mockMvc.perform(post(READY).header("Authorization", kitchen())).andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(500);
        assertThat(bodyWithoutTimestamp(result)).isEqualTo(expected);
        assertThat(globalLog.events()).isEmpty();
        assertThat(adviceLog.messages()).singleElement().asString().contains("endpoint=READY_MESSAGE")
                .contains("errorType=IllegalStateException@");
        assertSafe(adviceLog);
    }

    // ---------- exceções com contrato HTTP próprio: nunca convertidas ----------

    static Stream<Arguments> exceptionsThatKeepTheirOwnHandling() {
        return Stream.of(
                Arguments.of(new AccessDeniedException("negado"), 500),
                Arguments.of(new BadCredentialsException("credenciais"), 401),
                Arguments.of(new ResponseStatusException(HttpStatus.CONFLICT, "conflito deliberado"), 500),
                Arguments.of(new ErrorResponseException(HttpStatus.UNPROCESSABLE_ENTITY), 500),
                Arguments.of(new HttpMessageNotReadableException("corpo inválido", new MockHttpInputMessage(new byte[0])), 400));
    }

    @ParameterizedTest
    @MethodSource("exceptionsThatKeepTheirOwnHandling")
    void exceptionsWithTheirOwnContractReachTheGlobalHandlerUnchanged(RuntimeException failure, int statusBefore)
            throws Exception {
        doThrow(failure).when(sendUseCase).execute(anyString(), anyBoolean(), any());
        doThrow(failure).when(revokeUseCase).execute(anyString(), any());

        assertThat(mockMvc.perform(post(READY).header("Authorization", kitchen())).andReturn().getResponse().getStatus())
                .isEqualTo(statusBefore);
        assertThat(mockMvc.perform(post(OPT_OUT).header("Authorization", kitchen())).andReturn().getResponse().getStatus())
                .isEqualTo(statusBefore);

        assertThat(adviceLog.events()).as("não convertidas").isEmpty();
        int expectedGlobalEvents = failure instanceof BadCredentialsException ? 0 : 2; // handleAuthException não loga
        assertThat(globalLog.events()).hasSize(expectedGlobalEvents);
    }

    @Test
    void anErrorIsNeverCaughtByTheConversion() throws Exception {
        doThrow(new AssertionError("erro fictício")).when(sendUseCase).execute(anyString(), anyBoolean(), any());

        assertThat(mockMvc.perform(post(READY).header("Authorization", kitchen())).andReturn().getResponse().getStatus())
                .isEqualTo(500);
        assertThat(adviceLog.events()).isEmpty();
        assertThat(globalLog.messages()).singleElement().asString().startsWith("Erro não tratado em ");
    }

    @Test
    void otherOrderEndpointsKeepTheirOriginalHandling() throws Exception {
        doThrow(new OrderNotFoundException(CODE)).when(orderQueryService).getByOrderCode(CODE);
        assertThat(mockMvc.perform(get("/api/v1/orders/" + CODE)).andReturn().getResponse().getStatus()).isEqualTo(404);

        doThrow(new IllegalStateException("falha fictícia")).when(orderQueryService).getByOrderCode(CODE);
        assertThat(mockMvc.perform(get("/api/v1/orders/" + CODE)).andReturn().getResponse().getStatus()).isEqualTo(500);

        assertThat(adviceLog.events()).isEmpty();
        assertThat(globalLog.messages()).hasSize(2);
        assertThat(globalLog.messages().get(0)).startsWith("Erro de negócio: ");
        assertThat(globalLog.messages().get(1)).startsWith("Erro não tratado em ");
    }

    // ---------- 6. outros controllers continuam no tratamento original ----------

    @Test
    void theSameExceptionTypesThrownByAnotherControllerStayWithTheGlobalHandler() throws Exception {
        Map<String, Object> expected = globalUnexpectedBody(OTHER);
        OtherController.failure = new ReadyNotificationConflictException(CODE);
        MvcResult conflict = mockMvc.perform(post(OTHER).header("Authorization", kitchen())).andReturn();
        assertThat(conflict.getResponse().getStatus()).isEqualTo(409);

        OtherController.failure = WhatsAppEndpointFailureException.of("READY_MESSAGE", new IllegalStateException("x"));
        MvcResult failure = mockMvc.perform(post(OTHER).header("Authorization", kitchen())).andReturn();
        assertThat(failure.getResponse().getStatus()).isEqualTo(500);
        assertThat(bodyWithoutTimestamp(failure)).isEqualTo(expected);

        assertThat(adviceLog.events()).as("fora de OrderController e WhatsAppConsentController").isEmpty();
        assertThat(globalLog.messages()).hasSize(2);
        assertThat(globalLog.messages().get(0)).startsWith("Erro de negócio: ");
        assertThat(globalLog.messages().get(1)).startsWith("Erro não tratado em ");
    }

    // ---------- 9. segurança intacta ----------

    @Test
    void withoutATokenOrWithTheWrongRoleSecurityAnswersBeforeAnyHandler() throws Exception {
        doThrow(new ReadyNotificationConflictException(CODE)).when(sendUseCase).execute(anyString(), anyBoolean(), any());
        doThrow(new PhoneNumberNotAvailableException(CODE)).when(revokeUseCase).execute(anyString(), any());

        assertThat(mockMvc.perform(post(READY)).andReturn().getResponse().getStatus()).isEqualTo(401);
        assertThat(mockMvc.perform(post(OPT_OUT)).andReturn().getResponse().getStatus()).isEqualTo(401);
        assertThat(mockMvc.perform(post(READY).header("Authorization", rawRole("CUSTOMER"))).andReturn().getResponse()
                .getStatus()).isEqualTo(403);
        assertThat(mockMvc.perform(post(OPT_OUT).header("Authorization", rawRole("CUSTOMER"))).andReturn().getResponse()
                .getStatus()).isEqualTo(403);

        verifyNoInteractions(sendUseCase, revokeUseCase);
        assertThat(adviceLog.events()).isEmpty();
        assertThat(globalLog.events()).isEmpty();
    }

    @Test
    void ownerKeepsAccessAndASuccessfulCallProducesNoErrorLog() throws Exception {
        assertThat(mockMvc.perform(post(READY).header("Authorization", "Bearer " + jwtService.generateToken(
                "teste@exemplo.com", UserRole.OWNER))).andReturn().getResponse().getStatus()).isEqualTo(204);
        assertThat(adviceLog.events()).isEmpty();
        assertThat(globalLog.events()).isEmpty();
    }

    // ---------- 10. o Spring MVC real reconhece o advice, à frente do global ----------

    @Test
    void theRealMvcConfigurationRegistersTheAdviceRightBeforeTheGlobalHandler() {
        assertThat(handlerExceptionResolver).isInstanceOf(HandlerExceptionResolverComposite.class);
        ExceptionHandlerExceptionResolver exceptionResolver = ((HandlerExceptionResolverComposite) handlerExceptionResolver)
                .getExceptionResolvers().stream().filter(ExceptionHandlerExceptionResolver.class::isInstance)
                .map(ExceptionHandlerExceptionResolver.class::cast).findFirst().orElseThrow();
        List<Class<?>> advices = new ArrayList<>();
        exceptionResolver.getExceptionHandlerAdviceCache().keySet().forEach(advice -> advices.add(advice.getBeanType()));

        assertThat(advices).contains(WhatsAppErrorResponses.class, GlobalExceptionHandler.class);
        assertThat(advices.indexOf(WhatsAppErrorResponses.class)).isLessThan(advices.indexOf(GlobalExceptionHandler.class));
    }

    // ---------- apoio ----------

    private void assertSafe(LogCapture capture) {
        capture.assertNoneContain(CODE, PHONE, WA_ID, WAMID, SECRET, "E11000", "cluster0", "segredo", "PARAR",
                "/api/v1/orders/" + CODE, "\r", "\n");
        capture.assertNoThrowable();
    }

    private Map<String, Object> globalBusinessBody(BusinessException failure, String uri) {
        return withoutTimestamp(handlerBody(uri, request -> new GlobalExceptionHandler().handleBusinessException(failure, request)));
    }

    private Map<String, Object> globalUnexpectedBody(String uri) {
        return withoutTimestamp(handlerBody(uri, request -> new GlobalExceptionHandler()
                .handleUnexpected(new IllegalStateException("referência"), request)));
    }

    /**
     * Resposta que o handler global produz hoje para a mesma exceção e a mesma URI (chamado diretamente, fora do MVC).
     * Essa chamada de referência também escreve no log; as capturas são reabertas para não contaminar as asserções.
     */
    private Map<String, Object> handlerBody(String uri, Function<MockHttpServletRequest, ResponseEntity<ApiError>> handler) {
        Map<String, Object> body = objectMapper.convertValue(
                handler.apply(new MockHttpServletRequest("POST", uri)).getBody(), new TypeReference<>() { });
        releaseLogs();
        captureLogs();
        return body;
    }

    private Map<String, Object> bodyWithoutTimestamp(MvcResult result) throws Exception {
        return withoutTimestamp(objectMapper.readValue(result.getResponse().getContentAsString(StandardCharsets.UTF_8), new TypeReference<>() { }));
    }

    private static Map<String, Object> withoutTimestamp(Map<String, Object> body) {
        Map<String, Object> copy = new java.util.LinkedHashMap<>(body);
        assertThat(copy).containsKey("timestamp");
        copy.remove("timestamp");
        return copy;
    }

    private String kitchen() {
        return "Bearer " + jwtService.generateToken("teste@exemplo.com", UserRole.KITCHEN);
    }

    private String rawRole(String role) {
        SecretKey key = Keys.hmacShaKeyFor(jwtSecret.getBytes(StandardCharsets.UTF_8));
        Instant now = Instant.now();
        return "Bearer " + Jwts.builder().subject("teste@exemplo.com").claim("role", role).issuedAt(Date.from(now))
                .expiration(Date.from(now.plusSeconds(3600))).signWith(key).compact();
    }
}
