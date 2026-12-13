package com.pedacinhodemaria.config;

import com.pedacinhodemaria.modules.auth.domain.UserRole;
import com.pedacinhodemaria.modules.auth.security.JwtService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessagingException;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.messaging.simp.broker.SimpleBrokerMessageHandler;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ExecutorSubscribableChannel;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;

import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * O JWT da cozinha só é validado no CONNECT. Depois que ele vence, a sessão aberta não pode continuar recebendo
 * /topic/kitchen-orders (o evento leva o telefone do cliente): a entrega vira um ERROR (o Spring fecha a conexão) e
 * novos frames do cliente são recusados. Interceptor real na frente do broker simples real do Spring.
 */
class StompSessionExpiryTest {

    private static final String SECRET = "uma-chave-de-teste-com-pelo-menos-256-bits-de-tamanho-para-hmac-sha";
    private static final String KITCHEN_TOPIC = "/topic/kitchen-orders";
    private static final String ORDER_TOPIC = "/topic/order-status/PM-A1B2C";
    private static final long TOKEN_TTL_MS = 3_600_000L;

    /** Relógio ajustável que começa no instante real: o token é emitido com o relógio do sistema. */
    private static final class TestClock extends Clock {
        private volatile long millis = System.currentTimeMillis();

        void advance(Duration d) {
            millis += d.toMillis();
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return Instant.ofEpochMilli(millis);
        }
    }

    private record Outbound(String sessionId, StompCommand command, String payload) { }

    private final TestClock clock = new TestClock();
    private final JwtService jwtService = new JwtService(SECRET, TOKEN_TTL_MS);
    private final StompAuthChannelInterceptor interceptor = new StompAuthChannelInterceptor(jwtService, clock);

    private final ExecutorSubscribableChannel clientInbound = new ExecutorSubscribableChannel();
    private final ExecutorSubscribableChannel clientOutbound = new ExecutorSubscribableChannel();
    private final ExecutorSubscribableChannel brokerChannel = new ExecutorSubscribableChannel();
    private final SimpleBrokerMessageHandler broker =
            new SimpleBrokerMessageHandler(clientInbound, clientOutbound, brokerChannel, List.of("/topic"));
    private final SimpMessagingTemplate serverTemplate = new SimpMessagingTemplate(brokerChannel);
    private final List<Outbound> outbound = new CopyOnWriteArrayList<>();
    private final AtomicInteger subscriptionIds = new AtomicInteger();

    @BeforeEach
    void start() {
        clientInbound.addInterceptor(interceptor);
        clientOutbound.addInterceptor(interceptor.outboundInterceptor());
        clientOutbound.subscribe(this::collect);
        broker.start();
    }

    @AfterEach
    void stop() {
        broker.stop();
    }

    private void collect(Message<?> message) {
        StompHeaderAccessor stomp = StompHeaderAccessor.wrap(message);
        StompCommand command = stomp.getCommand();
        if (command == null && SimpMessageHeaderAccessor.getMessageType(message.getHeaders()) != null) {
            command = switch (SimpMessageHeaderAccessor.getMessageType(message.getHeaders())) {
                case MESSAGE -> StompCommand.MESSAGE;
                case CONNECT_ACK -> StompCommand.CONNECTED;
                default -> null;
            };
        }
        Object payload = message.getPayload();
        String text = payload instanceof byte[] bytes ? new String(bytes, StandardCharsets.UTF_8) : String.valueOf(payload);
        outbound.add(new Outbound(SimpMessageHeaderAccessor.getSessionId(message.getHeaders()), command, text));
    }

    private List<Outbound> to(String sessionId, StompCommand command) {
        return outbound.stream().filter(o -> sessionId.equals(o.sessionId()) && o.command() == command).toList();
    }

    private final class Client {
        private final String sessionId;
        private Principal user;

        Client(String sessionId) {
            this.sessionId = sessionId;
        }

        Client connect(String bearerOrNull) {
            StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.CONNECT);
            accessor.setSessionId(sessionId);
            if (bearerOrNull != null) {
                accessor.setNativeHeader("Authorization", "Bearer " + bearerOrNull);
            }
            send(accessor);
            this.user = accessor.getUser();
            return this;
        }

        boolean subscribe(String destination) {
            StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
            accessor.setSessionId(sessionId);
            accessor.setSubscriptionId("sub-" + subscriptionIds.incrementAndGet());
            accessor.setDestination(destination);
            return send(accessor);
        }

        private boolean send(StompHeaderAccessor accessor) {
            if (user != null) {
                accessor.setUser(user);
            }
            accessor.setLeaveMutable(true);
            try {
                clientInbound.send(MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders()));
                return true;
            } catch (MessagingException rejected) {
                return false;
            }
        }
    }

    private Client kitchen(String sessionId) {
        return new Client(sessionId).connect(jwtService.generateToken("cozinha@exemplo.com", UserRole.KITCHEN));
    }

    @Test
    void antesDeVencerOTokenACozinhaRecebeNormalmente() {
        Client kitchen = kitchen("k1");
        assertThat(kitchen.subscribe(KITCHEN_TOPIC)).isTrue();

        clock.advance(Duration.ofMinutes(59));
        serverTemplate.convertAndSend(KITCHEN_TOPIC, "pedido-1");

        assertThat(to("k1", StompCommand.MESSAGE)).extracting(Outbound::payload).containsExactly("pedido-1");
        assertThat(to("k1", StompCommand.ERROR)).isEmpty();
    }

    @Test
    void depoisDeVencerOTokenAEntregaViraErrorESemOConteudoDoPedido() {
        Client kitchen = kitchen("k1");
        kitchen.subscribe(KITCHEN_TOPIC);

        clock.advance(Duration.ofMillis(TOKEN_TTL_MS).plusSeconds(1));
        serverTemplate.convertAndSend(KITCHEN_TOPIC, "pedido-com-telefone");

        assertThat(to("k1", StompCommand.MESSAGE)).isEmpty();
        assertThat(to("k1", StompCommand.ERROR)).hasSize(1);
        assertThat(outbound).noneMatch(o -> o.payload().contains("pedido-com-telefone"));
    }

    @Test
    void depoisDeVencerOTokenNovosFramesDoClienteSaoRecusados() {
        Client kitchen = kitchen("k1");

        clock.advance(Duration.ofMillis(TOKEN_TTL_MS));

        assertThat(kitchen.subscribe(KITCHEN_TOPIC)).isFalse();
    }

    @Test
    void sessaoAnonimaDoClienteNaoExpira() {
        Client customer = new Client("c1").connect(null);
        assertThat(customer.subscribe(ORDER_TOPIC)).isTrue();

        clock.advance(Duration.ofDays(2));
        serverTemplate.convertAndSend(ORDER_TOPIC, "pronto");

        assertThat(to("c1", StompCommand.MESSAGE)).extracting(Outbound::payload).containsExactly("pronto");
        assertThat(to("c1", StompCommand.ERROR)).isEmpty();
    }

    @Test
    void desconexaoLimpaOEstadoDaSessao() {
        Client kitchen = kitchen("k1");
        kitchen.subscribe(KITCHEN_TOPIC);
        interceptor.onSessionDisconnect(new SessionDisconnectEvent(this,
                MessageBuilder.createMessage(new byte[0], StompHeaderAccessor.create(StompCommand.DISCONNECT).getMessageHeaders()),
                "k1", CloseStatus.NORMAL));
        clock.advance(Duration.ofMillis(TOKEN_TTL_MS).plusSeconds(1));

        // sem estado da sessão "k1", uma reconexão anônima com o mesmo id não herda a expiração
        Client reconnected = new Client("k1").connect(null);
        assertThat(reconnected.subscribe(ORDER_TOPIC)).isTrue();
    }
}
