package com.pedacinhodemaria.config;

import com.pedacinhodemaria.modules.auth.domain.UserRole;
import com.pedacinhodemaria.modules.auth.security.JwtService;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessagingException;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.time.Instant;
import java.util.Date;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * S36/S37: o que o interceptor de entrada do STOMP decide para cada frame de CLIENTE. Complementa
 * StompAuthChannelInterceptorTest (que cobre CONNECT e os dois destinos conhecidos) com as lacunas:
 * SEND, MESSAGE, destinos com curinga ou desconhecidos, SUBSCRIBE sem destino, o alias STOMP do CONNECT
 * e os frames legítimos que precisam continuar passando. Não sobe contexto Spring, nem rede, nem banco.
 *
 * Premissa de negócio: o backend não tem @MessageMapping; nenhum cliente publica nada via STOMP. Só o
 * servidor publica (OrderEventPublisher, via SimpMessagingTemplate, que não passa por este interceptor).
 */
class StompAuthChannelInterceptorHardeningTest {

    private static final String SECRET = "uma-chave-de-teste-com-pelo-menos-256-bits-de-tamanho-para-hmac-sha";
    private static final String KITCHEN_TOPIC = "/topic/kitchen-orders";

    private final JwtService jwtService = new JwtService(SECRET, 3600000L);
    private final StompAuthChannelInterceptor interceptor = new StompAuthChannelInterceptor(jwtService);

    // ---------- helpers ----------

    private static Message<byte[]> toMessage(StompHeaderAccessor accessor) {
        accessor.setLeaveMutable(true);
        return MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());
    }

    private StompHeaderAccessor connectAccessor(StompCommand command, String sessionId, String bearerHeader) {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(command);
        accessor.setSessionId(sessionId);
        if (bearerHeader != null) {
            accessor.setNativeHeader("Authorization", bearerHeader);
        }
        return accessor;
    }

    /** Faz o CONNECT e devolve o usuário que o Spring associaria às frames seguintes da sessão. */
    private Principal connectAs(String sessionId, String token) {
        StompHeaderAccessor connect = connectAccessor(StompCommand.CONNECT, sessionId, "Bearer " + token);
        interceptor.preSend(toMessage(connect), null);
        return connect.getUser();
    }

    private Principal kitchenUser(String sessionId) {
        return connectAs(sessionId, jwtService.generateToken("cozinha@exemplo.com", UserRole.KITCHEN));
    }

    private StompHeaderAccessor frame(StompCommand command, String sessionId, String destination, Principal user) {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(command);
        accessor.setSessionId(sessionId);
        if (destination != null) {
            accessor.setDestination(destination);
        }
        if (user != null) {
            accessor.setUser(user);
        }
        return accessor;
    }

    private void assertRejected(StompHeaderAccessor accessor) {
        assertThatThrownBy(() -> interceptor.preSend(toMessage(accessor), null)).isInstanceOf(MessagingException.class);
    }

    private void assertAccepted(StompHeaderAccessor accessor) {
        assertThatCode(() -> interceptor.preSend(toMessage(accessor), null)).doesNotThrowAnyException();
    }

    private String tokenWithRawRole(String rawRole) {
        SecretKey key = Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8));
        Instant now = Instant.now();
        return Jwts.builder()
                .subject("teste@exemplo.com")
                .claim("role", rawRole)
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plusSeconds(3600)))
                .signWith(key)
                .compact();
    }

    // ---------- S37: SEND e MESSAGE de cliente nunca são aceitos ----------

    @ParameterizedTest
    @ValueSource(strings = {KITCHEN_TOPIC, "/topic/order-status/PM-A1B2C", "/topic/qualquer", "/app/qualquer", "/queue/x"})
    void sendDeUmCliente_anonimo_eRejeitadoParaQualquerDestino(String destination) {
        assertRejected(frame(StompCommand.SEND, "s-send-1", destination, null));
    }

    @Test
    void sendDeUmClienteAutenticadoComoCozinhaTambemERejeitado() {
        Principal kitchen = kitchenUser("s-send-2");

        assertRejected(frame(StompCommand.SEND, "s-send-2", KITCHEN_TOPIC, kitchen));
    }

    @Test
    void frameMessageEnviadoPorUmClienteERejeitado() {
        assertRejected(frame(StompCommand.MESSAGE, "s-msg-1", KITCHEN_TOPIC, null));
    }

    // ---------- S37: SUBSCRIBE é negado por padrão ----------

    @ParameterizedTest
    @ValueSource(strings = {
            "/topic/*", "/topic/**", "/topic/kitchen-*", "/topic/kitchen-order?", "/topic/{x}",
            "/topic/order-status/*", "/topic/order-status/**", "/topic/order-status/{codigo}",
            "/topic/order-status/", "/topic/order-status/PM-A1B2C/extra", "/topic/order-status/PM A1B2C",
            "/topic/order-status/PM-A1B2C?x=1", "/topic/order-status/PM-A1B2C*",
            "/topic/kitchen-orders/", "/topic/kitchen-orders/*", "/topic/kitchen-orders/extra",
            "/topic/outro", "/topic/", "/topic", "/queue/x", "/user/queue/x", "/app/x", "kitchen-orders"})
    void subscribeAnonimoAUmDestinoForaDaListaDePermitidosERejeitado(String destination) {
        assertRejected(frame(StompCommand.SUBSCRIBE, "s-sub-1", destination, null));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/topic/*", "/topic/**", "/topic/order-status/*", "/topic/outro", "/queue/x", "/user/queue/x"})
    void nemUmaSessaoDaCozinhaAssinaForaDaListaDePermitidos(String destination) {
        Principal kitchen = kitchenUser("s-sub-2");

        assertRejected(frame(StompCommand.SUBSCRIBE, "s-sub-2", destination, kitchen));
    }

    @ParameterizedTest
    @NullAndEmptySource
    void subscribeSemDestinoOuComDestinoVazioERejeitado(String destination) {
        assertRejected(frame(StompCommand.SUBSCRIBE, "s-sub-3", destination, null));
    }

    @Test
    void clienteComumNaoAssinaOsEventosInternosDaCozinha() {
        Principal customerLike = connectAs("s-sub-4", tokenWithRawRole("CUSTOMER"));

        assertRejected(frame(StompCommand.SUBSCRIBE, "s-sub-4", KITCHEN_TOPIC, customerLike));
    }

    @Test
    void reconexaoSemCredenciaisValidasNaoHerdaOAcessoDaSessaoAnterior() {
        Principal kitchen = kitchenUser("s-old");
        assertAccepted(frame(StompCommand.SUBSCRIBE, "s-old", KITCHEN_TOPIC, kitchen));

        // nova sessão, sem Authorization: anônima
        StompHeaderAccessor reconnect = connectAccessor(StompCommand.CONNECT, "s-new", null);
        interceptor.preSend(toMessage(reconnect), null);

        assertThat(reconnect.getUser()).isNull();
        assertRejected(frame(StompCommand.SUBSCRIBE, "s-new", KITCHEN_TOPIC, reconnect.getUser()));
    }

    // ---------- S36: o alias STOMP do CONNECT recebe o mesmo tratamento ----------

    @Test
    void frameStompComJwtInvalidoERejeitadoComoUmConnect() {
        assertRejected(connectAccessor(StompCommand.STOMP, "s-alias-1", "Bearer token-invalido"));
    }

    @Test
    void frameStompComJwtExpiradoERejeitado() {
        String expired = new JwtService(SECRET, -5000L).generateToken("cozinha@exemplo.com", UserRole.KITCHEN);

        assertRejected(connectAccessor(StompCommand.STOMP, "s-alias-2", "Bearer " + expired));
    }

    @Test
    void frameStompComJwtValidoAssociaOUsuarioDaCozinhaASessao() {
        String token = jwtService.generateToken("cozinha@exemplo.com", UserRole.KITCHEN);
        StompHeaderAccessor connect = connectAccessor(StompCommand.STOMP, "s-alias-3", "Bearer " + token);

        interceptor.preSend(toMessage(connect), null);

        assertThat(connect.getUser()).isNotNull();
        assertAccepted(frame(StompCommand.SUBSCRIBE, "s-alias-3", KITCHEN_TOPIC, connect.getUser()));
    }

    @Test
    void aMensagemDeErroNuncaRepeteOTokenRecebido() {
        StompHeaderAccessor connect = connectAccessor(StompCommand.CONNECT, "s-leak", "Bearer SEGREDO-DO-TOKEN");

        assertThatThrownBy(() -> interceptor.preSend(toMessage(connect), null))
                .isInstanceOf(MessagingException.class)
                .satisfies(ex -> assertThat(ex.getMessage()).doesNotContain("SEGREDO-DO-TOKEN"));
    }

    // ---------- o fluxo legítimo continua passando ----------

    @Test
    void aCozinhaAutenticadaContinuaAssinandoOTopicoDaCozinha() {
        Principal kitchen = kitchenUser("s-ok-1");

        assertAccepted(frame(StompCommand.SUBSCRIBE, "s-ok-1", KITCHEN_TOPIC, kitchen));
    }

    @Test
    void oDonoAutenticadoContinuaAssinandoOTopicoDaCozinha() {
        Principal owner = connectAs("s-ok-2", jwtService.generateToken("dono@exemplo.com", UserRole.OWNER));

        assertAccepted(frame(StompCommand.SUBSCRIBE, "s-ok-2", KITCHEN_TOPIC, owner));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/topic/order-status/PM-A1B2C", "/topic/order-status/PM-00000", "/topic/order-status/pm_a1-b2"})
    void oClienteSemLoginContinuaAcompanhandoOProprioPedido(String destination) {
        assertAccepted(frame(StompCommand.SUBSCRIBE, "s-ok-3", destination, null));
    }

    @Test
    void umCodigoDePedidoMuitoLongoNaoEUmDestinoValido() {
        assertRejected(frame(StompCommand.SUBSCRIBE, "s-ok-4",
                "/topic/order-status/" + "A".repeat(33), null));
    }

    @ParameterizedTest
    @ValueSource(strings = {"UNSUBSCRIBE", "DISCONNECT", "ACK", "NACK", "BEGIN", "COMMIT", "ABORT"})
    void osDemaisFramesDeControleNaoSaoAfetados(String command) {
        assertAccepted(frame(StompCommand.valueOf(command), "s-ok-5", null, null));
    }
}
