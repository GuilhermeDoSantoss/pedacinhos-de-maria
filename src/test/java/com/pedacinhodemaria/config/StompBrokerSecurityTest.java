package com.pedacinhodemaria.config;

import com.pedacinhodemaria.modules.auth.domain.UserRole;
import com.pedacinhodemaria.modules.auth.security.JwtService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessagingException;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessageType;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.messaging.simp.broker.SimpleBrokerMessageHandler;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ExecutorSubscribableChannel;
import org.springframework.messaging.support.MessageBuilder;

import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * S36/S37: o interceptor REAL na frente do BROKER SIMPLES REAL do Spring (SimpleBrokerMessageHandler) e do
 * SimpMessagingTemplate, a mesma peça com que o backend publica em /topic. Os canais são síncronos, então o
 * resultado é determinístico. O transporte WebSocket e a decodificação dos frames de texto não participam:
 * cada frame do cliente entra direto em clientInboundChannel, como o StompSubProtocolHandler faria.
 *
 * Os testes "sem interceptor" demonstram a CONDIÇÃO DO FRAMEWORK que torna os ataques possíveis (um SEND de
 * cliente em /topic é roteado ao broker; assinaturas com curinga casam com vários destinos). Eles descrevem o
 * Spring, não o nosso código: se uma versão futura do Spring mudar isso, eles falham e avisam.
 * Os demais testes afirmam o comportamento seguro. Não sobe contexto Spring, nem rede, nem banco.
 */
class StompBrokerSecurityTest {

    private static final String SECRET = "uma-chave-de-teste-com-pelo-menos-256-bits-de-tamanho-para-hmac-sha";
    private static final String KITCHEN_TOPIC = "/topic/kitchen-orders";
    private static final String ORDER_TOPIC = "/topic/order-status/PM-A1B2C";
    private static final String OTHER_ORDER_TOPIC = "/topic/order-status/PM-ZZZZZ";

    private record Delivered(String sessionId, String destination, String payload) { }

    private final JwtService jwtService = new JwtService(SECRET, 3600000L);
    private final StompAuthChannelInterceptor interceptor = new StompAuthChannelInterceptor(jwtService);

    private final ExecutorSubscribableChannel clientInbound = new ExecutorSubscribableChannel();
    private final ExecutorSubscribableChannel clientOutbound = new ExecutorSubscribableChannel();
    private final ExecutorSubscribableChannel brokerChannel = new ExecutorSubscribableChannel();
    private final SimpleBrokerMessageHandler broker =
            new SimpleBrokerMessageHandler(clientInbound, clientOutbound, brokerChannel, List.of("/topic"));
    private final SimpMessagingTemplate serverTemplate = new SimpMessagingTemplate(brokerChannel);
    private final List<Delivered> delivered = new CopyOnWriteArrayList<>();
    private final AtomicInteger subscriptionIds = new AtomicInteger();

    @BeforeEach
    void startBroker() {
        clientInbound.addInterceptor(interceptor);
        clientOutbound.subscribe(message -> collectIfApplicationMessage(delivered, message));
        broker.start();
    }

    @AfterEach
    void stopBroker() {
        broker.stop();
    }

    // ---------- cliente simulado ----------

    /** Uma sessão STOMP: guarda o usuário definido no CONNECT e repassa cada frame ao canal de entrada. */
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

        boolean sendTo(StompCommand command, String destination, String payload) {
            StompHeaderAccessor accessor = StompHeaderAccessor.create(command);
            accessor.setSessionId(sessionId);
            accessor.setDestination(destination);
            return send(accessor, payload);
        }

        private boolean send(StompHeaderAccessor accessor) {
            return send(accessor, "");
        }

        private boolean send(StompHeaderAccessor accessor, String payload) {
            if (user != null) {
                accessor.setUser(user);
            }
            accessor.setLeaveMutable(true);
            Message<byte[]> message = MessageBuilder.createMessage(
                    payload.getBytes(StandardCharsets.UTF_8), accessor.getMessageHeaders());
            try {
                clientInbound.send(message);
                return true;
            } catch (MessagingException rejected) {
                return false;
            }
        }
    }

    /**
     * CONNECT (anônimo) numa fixture SEM o interceptor. Um cliente STOMP real sempre abre a sessão com CONNECT, e o
     * SimpleBrokerMessageHandler do Spring 6 só entrega mensagens a sessões registradas por esse frame (a 4.3 entregava
     * a qualquer assinante). Sem o CONNECT, o broker aceita o SUBSCRIBE e depois descarta toda entrega: lista vazia.
     */
    private static void connectWithoutInterceptor(ExecutorSubscribableChannel inbound, String sessionId) {
        StompHeaderAccessor connect = StompHeaderAccessor.create(StompCommand.CONNECT);
        connect.setSessionId(sessionId);
        connect.setLeaveMutable(true);
        inbound.send(MessageBuilder.createMessage(new byte[0], connect.getMessageHeaders()));
    }

    private Client kitchen(String sessionId) {
        return new Client(sessionId).connect(jwtService.generateToken("cozinha@exemplo.com", UserRole.KITCHEN));
    }

    private Client anonymous(String sessionId) {
        return new Client(sessionId).connect(null);
    }

    /** O broker também emite CONNECT_ACK (o frame CONNECTED); só as mensagens de aplicação contam como entrega. */
    private static void collectIfApplicationMessage(List<Delivered> sink, Message<?> message) {
        if (SimpMessageType.MESSAGE.equals(SimpMessageHeaderAccessor.getMessageType(message.getHeaders()))) {
            sink.add(toDelivered(message));
        }
    }

    private static Delivered toDelivered(Message<?> message) {
        Object payload = message.getPayload();
        String text = payload instanceof byte[] bytes ? new String(bytes, StandardCharsets.UTF_8) : String.valueOf(payload);
        return new Delivered(SimpMessageHeaderAccessor.getSessionId(message.getHeaders()),
                SimpMessageHeaderAccessor.getDestination(message.getHeaders()), text);
    }

    private List<Delivered> deliveredTo(String sessionId) {
        return delivered.stream().filter(d -> sessionId.equals(d.sessionId())).toList();
    }

    // ---------- a condição do framework (sem o nosso interceptor) ----------

    @Test
    void semInterceptor_umSendDeClienteEmTopicoEEntregueAosAssinantes() {
        ExecutorSubscribableChannel openInbound = new ExecutorSubscribableChannel();
        ExecutorSubscribableChannel openOutbound = new ExecutorSubscribableChannel();
        ExecutorSubscribableChannel openBrokerChannel = new ExecutorSubscribableChannel();
        SimpleBrokerMessageHandler openBroker =
                new SimpleBrokerMessageHandler(openInbound, openOutbound, openBrokerChannel, List.of("/topic"));
        List<Delivered> seen = new CopyOnWriteArrayList<>();
        openOutbound.subscribe(message -> collectIfApplicationMessage(seen, message));
        openBroker.start();
        try {
            connectWithoutInterceptor(openInbound, "kitchen");
            connectWithoutInterceptor(openInbound, "anonimo");

            StompHeaderAccessor subscribe = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
            subscribe.setSessionId("kitchen");
            subscribe.setSubscriptionId("sub-k");
            subscribe.setDestination(KITCHEN_TOPIC);
            subscribe.setLeaveMutable(true);
            openInbound.send(MessageBuilder.createMessage(new byte[0], subscribe.getMessageHeaders()));

            StompHeaderAccessor forged = StompHeaderAccessor.create(StompCommand.SEND);
            forged.setSessionId("anonimo");
            forged.setDestination(KITCHEN_TOPIC);
            forged.setLeaveMutable(true);
            openInbound.send(MessageBuilder.createMessage("falso".getBytes(StandardCharsets.UTF_8), forged.getMessageHeaders()));

            assertThat(seen).extracting(Delivered::sessionId, Delivered::payload).containsExactly(
                    org.assertj.core.groups.Tuple.tuple("kitchen", "falso"));
        } finally {
            openBroker.stop();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"/topic/*", "/topic/**", "/topic/order-status/*"})
    void semInterceptor_umaAssinaturaComCuringaRecebeOsEventosDaCozinhaOuDosPedidos(String pattern) {
        ExecutorSubscribableChannel openInbound = new ExecutorSubscribableChannel();
        ExecutorSubscribableChannel openOutbound = new ExecutorSubscribableChannel();
        ExecutorSubscribableChannel openBrokerChannel = new ExecutorSubscribableChannel();
        SimpleBrokerMessageHandler openBroker =
                new SimpleBrokerMessageHandler(openInbound, openOutbound, openBrokerChannel, List.of("/topic"));
        SimpMessagingTemplate template = new SimpMessagingTemplate(openBrokerChannel);
        List<Delivered> seen = new CopyOnWriteArrayList<>();
        openOutbound.subscribe(message -> collectIfApplicationMessage(seen, message));
        openBroker.start();
        try {
            connectWithoutInterceptor(openInbound, "curioso");

            StompHeaderAccessor subscribe = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
            subscribe.setSessionId("curioso");
            subscribe.setSubscriptionId("sub-c");
            subscribe.setDestination(pattern);
            subscribe.setLeaveMutable(true);
            openInbound.send(MessageBuilder.createMessage(new byte[0], subscribe.getMessageHeaders()));

            template.convertAndSend(KITCHEN_TOPIC, "pedido-confirmado");
            template.convertAndSend(ORDER_TOPIC, "status");

            assertThat(seen).extracting(Delivered::sessionId).contains("curioso");
        } finally {
            openBroker.stop();
        }
    }

    // ---------- S37: forjar eventos oficiais ----------

    @Test
    void umSendAnonimoNuncaChegaAoPainelDaCozinha() {
        Client kitchenClient = kitchen("kitchen-1");
        assertThat(kitchenClient.subscribe(KITCHEN_TOPIC)).isTrue();
        Client attacker = anonymous("attacker-1");

        boolean accepted = attacker.sendTo(StompCommand.SEND, KITCHEN_TOPIC, "{\"orderCode\":\"PM-FALSO\"}");

        assertThat(deliveredTo("kitchen-1")).isEmpty();
        assertThat(accepted).isFalse();
    }

    @Test
    void umFrameMessageForjadoPorClienteNuncaChegaAoPainelDaCozinha() {
        Client kitchenClient = kitchen("kitchen-2");
        assertThat(kitchenClient.subscribe(KITCHEN_TOPIC)).isTrue();
        Client attacker = anonymous("attacker-2");

        boolean accepted = attacker.sendTo(StompCommand.MESSAGE, KITCHEN_TOPIC, "{\"orderCode\":\"PM-FALSO\"}");

        assertThat(deliveredTo("kitchen-2")).isEmpty();
        assertThat(accepted).isFalse();
    }

    @Test
    void ateUmaSessaoDaCozinhaNaoPublicaPeloCliente() {
        Client kitchenClient = kitchen("kitchen-3");
        assertThat(kitchenClient.subscribe(KITCHEN_TOPIC)).isTrue();

        boolean accepted = kitchenClient.sendTo(StompCommand.SEND, KITCHEN_TOPIC, "{\"orderCode\":\"PM-FALSO\"}");

        assertThat(deliveredTo("kitchen-3")).isEmpty();
        assertThat(accepted).isFalse();
    }

    @Test
    void umStatusDePedidoForjadoNuncaChegaAoClienteQueAcompanhaOPedido() {
        Client customer = anonymous("customer-1");
        assertThat(customer.subscribe(ORDER_TOPIC)).isTrue();
        Client attacker = anonymous("attacker-3");

        boolean accepted = attacker.sendTo(StompCommand.SEND, ORDER_TOPIC, "{\"status\":\"RECEIVED\"}");

        assertThat(deliveredTo("customer-1")).isEmpty();
        assertThat(accepted).isFalse();
    }

    // ---------- S37: assinaturas indevidas ----------

    @ParameterizedTest
    @ValueSource(strings = {"/topic/*", "/topic/**", "/topic/kitchen-*", "/topic/{x}",
            "/topic/order-status/*", "/topic/order-status/**", "/topic/outro"})
    void umClienteAnonimoNaoConsegueOuvirOsEventosDaCozinhaNemDeOutrosPedidos(String destination) {
        Client attacker = anonymous("attacker-4");

        boolean accepted = attacker.subscribe(destination);
        serverTemplate.convertAndSend(KITCHEN_TOPIC, "pedido-confirmado-com-telefone");
        serverTemplate.convertAndSend(OTHER_ORDER_TOPIC, "status-de-outro-pedido");

        assertThat(deliveredTo("attacker-4")).isEmpty();
        assertThat(accepted).isFalse();
    }

    @Test
    void umClienteAnonimoNaoAssinaOTopicoExatoDaCozinha() {
        Client attacker = anonymous("attacker-5");

        boolean accepted = attacker.subscribe(KITCHEN_TOPIC);
        serverTemplate.convertAndSend(KITCHEN_TOPIC, "pedido-confirmado-com-telefone");

        assertThat(deliveredTo("attacker-5")).isEmpty();
        assertThat(accepted).isFalse();
    }

    @Test
    void umClienteComTokenInvalidoNaoConectaENaoAssina() {
        Client attacker = new Client("attacker-6");
        // CONNECT com token inválido é rejeitado; o cliente segue sem usuário
        attacker.connect("token-invalido");

        boolean accepted = attacker.subscribe(KITCHEN_TOPIC);

        assertThat(deliveredTo("attacker-6")).isEmpty();
        assertThat(accepted).isFalse();
    }

    // ---------- o fluxo legítimo continua funcionando ----------

    @Test
    void aConfirmacaoDoPedidoPublicadaPeloServidorChegaAoPainelDaCozinha() {
        Client kitchenClient = kitchen("kitchen-4");
        assertThat(kitchenClient.subscribe(KITCHEN_TOPIC)).isTrue();

        serverTemplate.convertAndSend(KITCHEN_TOPIC, "pedido-confirmado");

        assertThat(deliveredTo("kitchen-4")).extracting(Delivered::payload).containsExactly("pedido-confirmado");
    }

    @Test
    void oStatusPublicadoPeloServidorChegaSoAoClienteDaqueleCodigo() {
        Client customer = anonymous("customer-2");
        Client otherCustomer = anonymous("customer-3");
        assertThat(customer.subscribe(ORDER_TOPIC)).isTrue();
        assertThat(otherCustomer.subscribe(OTHER_ORDER_TOPIC)).isTrue();

        serverTemplate.convertAndSend(ORDER_TOPIC, "READY");

        assertThat(deliveredTo("customer-2")).extracting(Delivered::payload).containsExactly("READY");
        assertThat(deliveredTo("customer-3")).isEmpty();
    }

    @Test
    void oPainelDaCozinhaNaoRecebeOsStatusDosClientes() {
        Client kitchenClient = kitchen("kitchen-5");
        assertThat(kitchenClient.subscribe(KITCHEN_TOPIC)).isTrue();

        serverTemplate.convertAndSend(ORDER_TOPIC, "READY");

        assertThat(deliveredTo("kitchen-5")).isEmpty();
    }

    @Test
    void depoisDeUmaTentativaRejeitadaOFluxoLegitimoSeguePreservado() {
        Client kitchenClient = kitchen("kitchen-6");
        assertThat(kitchenClient.subscribe(KITCHEN_TOPIC)).isTrue();
        Client attacker = anonymous("attacker-7");
        attacker.sendTo(StompCommand.SEND, KITCHEN_TOPIC, "falso");
        attacker.subscribe("/topic/*");

        serverTemplate.convertAndSend(KITCHEN_TOPIC, "legitimo");

        assertThat(deliveredTo("kitchen-6")).extracting(Delivered::payload).containsExactly("legitimo");
        assertThat(deliveredTo("attacker-7")).isEmpty();
    }
}
