package com.pedacinhodemaria.modules.order.controller;

import com.pedacinhodemaria.config.SecurityConfig;
import com.pedacinhodemaria.modules.auth.domain.UserRole;
import com.pedacinhodemaria.modules.auth.security.JwtAuthenticationFilter;
import com.pedacinhodemaria.modules.auth.security.JwtService;
import com.pedacinhodemaria.modules.order.domain.OrderStatus;
import com.pedacinhodemaria.modules.order.domain.OrderType;
import com.pedacinhodemaria.modules.order.domain.PaymentMethod;
import com.pedacinhodemaria.modules.order.domain.PaymentMode;
import com.pedacinhodemaria.modules.order.dto.PublicOrderResponse;
import com.pedacinhodemaria.modules.order.service.CreateOrderUseCase;
import com.pedacinhodemaria.modules.order.service.OrderQueryService;
import com.pedacinhodemaria.modules.order.service.PickupTimePolicy;
import com.pedacinhodemaria.modules.order.service.SendOrderReadyWhatsAppMessageUseCase;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import javax.crypto.SecretKey;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalTime;
import java.util.Date;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Segurança HTTP real (SecurityFilterChain de verdade) dos endpoints de pedidos, no mesmo formato de
 * KitchenOrderControllerSecurityTest. Cobre o envio manual de WhatsApp (somente KITCHEN/OWNER), a
 * manutenção do que precisa ser público e o contrato das rotas sob /api/v1/orders/**.
 *
 * Depende de application-test.yml (jwt.secret e demais propriedades do SecurityConfig), igual ao
 * teste da cozinha.
 */
@WebMvcTest(controllers = OrderController.class)
@Import({SecurityConfig.class, JwtAuthenticationFilter.class, JwtService.class})
@ActiveProfiles("test")
class OrderControllerSecurityTest {

    private static final String WHATSAPP = "/api/v1/orders/PM-ABCDE/whatsapp-ready-message";

    @Value("${jwt.secret}")
    private String testSecret;

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtService jwtService;
    @Autowired @Qualifier("requestMappingHandlerMapping") private RequestMappingHandlerMapping handlerMapping;

    @MockBean private CreateOrderUseCase createOrderUseCase;
    @MockBean private OrderQueryService orderQueryService;
    @MockBean private PickupTimePolicy pickupTimePolicy;
    @MockBean private SendOrderReadyWhatsAppMessageUseCase sendUseCase;

    // ---------- POST /api/v1/orders/{code}/whatsapp-ready-message: somente equipe interna ----------

    @Test
    void whatsappSemJwtRetorna401ENuncaChamaOUseCase() throws Exception {
        mockMvc.perform(post(WHATSAPP)).andExpect(status().isUnauthorized());

        verifyNoInteractions(sendUseCase);
    }

    @Test
    void whatsappComJwtKitchenPermiteAcesso() throws Exception {
        mockMvc.perform(post(WHATSAPP).header("Authorization", "Bearer " + tokenFor(UserRole.KITCHEN)))
                .andExpect(status().isNoContent());

        verify(sendUseCase).execute("PM-ABCDE", false, "teste@exemplo.com");
    }

    @Test
    void whatsappRegistraQuemPediuEARepassaAConfirmacaoDeReenvio() throws Exception {
        mockMvc.perform(post(WHATSAPP).param("confirmResend", "true")
                        .header("Authorization", "Bearer " + tokenFor(UserRole.KITCHEN)))
                .andExpect(status().isNoContent());

        verify(sendUseCase).execute("PM-ABCDE", true, "teste@exemplo.com");
    }

    @Test
    void whatsappComJwtOwnerPermiteAcesso() throws Exception {
        mockMvc.perform(post(WHATSAPP).header("Authorization", "Bearer " + tokenFor(UserRole.OWNER)))
                .andExpect(status().isNoContent());

        verify(sendUseCase).execute("PM-ABCDE", false, "teste@exemplo.com");
    }

    @Test
    void whatsappComRoleNaoAutorizadaRetorna403() throws Exception {
        mockMvc.perform(post(WHATSAPP).header("Authorization", "Bearer " + tokenWithRawRole("CUSTOMER")))
                .andExpect(status().isForbidden());

        verifyNoInteractions(sendUseCase);
    }

    @Test
    void whatsappComTokenInvalidoOuAdulteradoRetorna401() throws Exception {
        mockMvc.perform(post(WHATSAPP).header("Authorization", "Bearer abc.def.ghi"))
                .andExpect(status().isUnauthorized());

        String tampered = tokenFor(UserRole.KITCHEN) + "x";
        mockMvc.perform(post(WHATSAPP).header("Authorization", "Bearer " + tampered))
                .andExpect(status().isUnauthorized());

        verifyNoInteractions(sendUseCase);
    }

    @Test
    void whatsappComBarraFinalSemJwtNaoExecutaOEnvio() throws Exception {
        int status = mockMvc.perform(post(WHATSAPP + "/")).andReturn().getResponse().getStatus();

        assertThat(status).isBetween(400, 499);
        verifyNoInteractions(sendUseCase);
    }

    @Test
    void outroMetodoNoCaminhoDoWhatsappNaoExecutaOEnvio() throws Exception {
        for (var request : List.of(get(WHATSAPP), put(WHATSAPP), delete(WHATSAPP))) {
            int status = mockMvc.perform(request).andReturn().getResponse().getStatus();
            assertThat(status).as(request.toString()).isBetween(400, 499);
        }
        verifyNoInteractions(sendUseCase);
    }

    // ---------- o que continua público ----------

    @Test
    void consultaPublicaDoPedidoFuncionaSemJwtESemTelefone() throws Exception {
        when(orderQueryService.getByOrderCode("PM-ABCDE")).thenReturn(new PublicOrderResponse(
                "PM-ABCDE", "Maria", "Feijoada", "Arroz", List.of(), List.of(), new BigDecimal("28.90"),
                LocalTime.of(12, 30), OrderType.TAKEAWAY, true, PaymentMethod.PIX, PaymentMode.AT_COUNTER,
                OrderStatus.RECEIVED));

        mockMvc.perform(get("/api/v1/orders/PM-ABCDE"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.orderCode").value("PM-ABCDE"))
                .andExpect(jsonPath("$.phoneNumber").doesNotExist())
                .andExpect(jsonPath("$.observation").doesNotExist());
    }

    @Test
    void politicaDeHorarioContinuaPublica() throws Exception {
        when(pickupTimePolicy.getOpeningTime()).thenReturn(LocalTime.of(11, 0));
        when(pickupTimePolicy.getClosingTime()).thenReturn(LocalTime.of(15, 0));

        mockMvc.perform(get("/api/v1/orders/pickup-time-policy")).andExpect(status().isOk());
    }

    @Test
    void criacaoDePedidoContinuaPublica() throws Exception {
        // corpo inválido de propósito: 400 prova que a requisição passou pela segurança e chegou à validação
        mockMvc.perform(post("/api/v1/orders").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
    }

    // ---------- contrato de rotas ----------

    /**
     * /api/v1/orders/** é público no SecurityConfig, com exceção do WhatsApp. Uma rota nova neste
     * controller nasceria pública. Este teste obriga a decidir: se a rota nova é interna, declare um
     * matcher específico ANTES de /api/v1/orders/** e atualize a lista abaixo.
     */
    @Test
    void rotasDoOrderControllerSaoExatamenteAsEsperadas() {
        Set<String> routes = new TreeSet<>();
        handlerMapping.getHandlerMethods().forEach((info, method) -> {
            if (method.getBeanType() == OrderController.class) {
                for (var requestMethod : info.getMethodsCondition().getMethods()) {
                    for (String pattern : info.getPatternValues()) {
                        routes.add(requestMethod.name() + " " + pattern);
                    }
                }
            }
        });

        assertThat(routes).as("Nova rota em OrderController: decida se é pública e revise o SecurityConfig")
                .containsExactlyInAnyOrder(
                        "GET /api/v1/orders/pickup-time-policy",
                        "GET /api/v1/orders/{orderCode}",
                        "POST /api/v1/orders",
                        "POST /api/v1/orders/{orderCode}/whatsapp-ready-message");
    }

    private String tokenFor(UserRole role) {
        return jwtService.generateToken("teste@exemplo.com", role);
    }

    private String tokenWithRawRole(String rawRole) {
        SecretKey key = Keys.hmacShaKeyFor(testSecret.getBytes(StandardCharsets.UTF_8));
        Instant now = Instant.now();
        return Jwts.builder()
                .subject("teste@exemplo.com")
                .claim("role", rawRole)
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plusSeconds(3600)))
                .signWith(key)
                .compact();
    }
}
