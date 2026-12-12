package com.pedacinhodemaria.modules.order.controller;

import com.pedacinhodemaria.config.SecurityConfig;
import com.pedacinhodemaria.modules.auth.domain.UserRole;
import com.pedacinhodemaria.modules.auth.security.JwtAuthenticationFilter;
import com.pedacinhodemaria.modules.auth.security.JwtService;
import com.pedacinhodemaria.modules.order.service.RevokeWhatsAppConsentUseCase;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Segurança HTTP real da revogação registrada pela equipe. A rota está sob /api/v1/orders/**, que é pública por
 * padrão: sem o matcher específico do SecurityConfig, qualquer pessoa poderia revogar o consentimento de outro
 * cliente. Estes testes travam essa regra.
 */
@WebMvcTest(controllers = WhatsAppConsentController.class)
@Import({SecurityConfig.class, JwtAuthenticationFilter.class, JwtService.class})
@ActiveProfiles("test")
class WhatsAppConsentControllerSecurityTest {

    private static final String OPT_OUT = "/api/v1/orders/PM-ABCDE/whatsapp-opt-out";

    @Value("${jwt.secret}")
    private String testSecret;

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtService jwtService;

    @MockBean private RevokeWhatsAppConsentUseCase revokeUseCase;

    @Test
    void semJwtRetorna401ENaoRegistraNada() throws Exception {
        mockMvc.perform(post(OPT_OUT)).andExpect(status().isUnauthorized());

        verifyNoInteractions(revokeUseCase);
    }

    @Test
    void kitchenRegistraARevogacaoERepassaQuemFez() throws Exception {
        mockMvc.perform(post(OPT_OUT).header("Authorization", "Bearer " + jwtService.generateToken("teste@exemplo.com", UserRole.KITCHEN)))
                .andExpect(status().isNoContent());

        verify(revokeUseCase).execute("PM-ABCDE", "teste@exemplo.com");
    }

    @Test
    void ownerRegistraARevogacao() throws Exception {
        mockMvc.perform(post(OPT_OUT).header("Authorization", "Bearer " + jwtService.generateToken("dona@exemplo.com", UserRole.OWNER)))
                .andExpect(status().isNoContent());

        verify(revokeUseCase).execute("PM-ABCDE", "dona@exemplo.com");
    }

    @Test
    void roleNaoAutorizadaRetorna403() throws Exception {
        mockMvc.perform(post(OPT_OUT).header("Authorization", "Bearer " + tokenWithRawRole("CUSTOMER")))
                .andExpect(status().isForbidden());

        verifyNoInteractions(revokeUseCase);
    }

    @Test
    void tokenInvalidoOuAdulteradoRetorna401() throws Exception {
        mockMvc.perform(post(OPT_OUT).header("Authorization", "Bearer abc.def.ghi")).andExpect(status().isUnauthorized());
        mockMvc.perform(post(OPT_OUT).header("Authorization",
                "Bearer " + jwtService.generateToken("teste@exemplo.com", UserRole.KITCHEN) + "x")).andExpect(status().isUnauthorized());

        verifyNoInteractions(revokeUseCase);
    }

    @Test
    void variacoesDeCaminhoEMetodoSemJwtNaoRegistramNada() throws Exception {
        int trailingSlash = mockMvc.perform(post(OPT_OUT + "/")).andReturn().getResponse().getStatus();
        assertThat(trailingSlash).isBetween(400, 499);
        for (var request : java.util.List.of(get(OPT_OUT), put(OPT_OUT), delete(OPT_OUT))) {
            assertThat(mockMvc.perform(request).andReturn().getResponse().getStatus()).as(request.toString()).isBetween(400, 499);
        }
        verifyNoInteractions(revokeUseCase);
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
