package com.pedacinhodemaria.config;

import com.pedacinhodemaria.modules.auth.security.JwtService;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import org.springframework.beans.factory.annotation.Autowired;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.lang.NonNull;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessagingException;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessageType;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;

import java.security.Principal;
import java.time.Clock;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Autenticação e autorização de WebSocket/STOMP para /ws e /ws-sockjs
 * (ver WebSocketConfig). Um único interceptor cobre as duas preocupações,
 * porque Kitchen Dashboard e Customer App compartilham exatamente o mesmo
 * endpoint de conexão — não há como diferenciá-los no CONNECT em si, só a
 * partir de qual tópico cada sessão tenta assinar.
 *
 * CONNECT é OPCIONALMENTE autenticado: um cliente que nunca envia
 * Authorization (o Customer, que nunca faz login) segue conectado como
 * anônimo — rejeitar todo CONNECT sem credencial quebraria o
 * acompanhamento de pedido, que é uma decisão de produto preservada
 * deliberadamente. Um cliente que ENVIA Authorization, porém com um JWT
 * inválido ou expirado, é rejeitado — esse caminho nunca é acionado pelo
 * Customer, que nunca manda esse header.
 *
 * A autorização real acontece no SUBSCRIBE, por destino:
 *  - /topic/kitchen-orders: exige a sessão ter sido autenticada no CONNECT
 *    com role KITCHEN ou OWNER.
 *  - /topic/order-status/{orderCode}: sem exigência de login (preserva o
 *    Customer sem conta), mas limitada por sessão — ver
 *    MAX_ORDER_TOPICS_PER_SESSION abaixo.
 *  - QUALQUER outro destino é rejeitado (negação por padrão). Em especial os
 *    que contêm * ? { }: o broker simples do Spring os trata como padrões
 *    (curingas) e entregaria à sessão os eventos de vários destinos — a
 *    cozinha inteira e o status de todos os pedidos — contornando as duas
 *    regras acima e o limite por sessão.
 *
 * Clientes nunca publicam: SEND e MESSAGE vindos de um cliente são sempre
 * rejeitados. O backend não tem @MessageMapping e só o servidor publica em
 * /topic (OrderEventPublisher, via SimpMessagingTemplate, que não passa por
 * este interceptor); o broker simples roteia um SEND de cliente em /topic
 * direto aos assinantes, o que permitiria forjar pedidos confirmados na
 * cozinha e status de pedido.
 *
 * O frame STOMP (alias do CONNECT na versão 1.2) recebe o mesmo tratamento
 * do CONNECT.
 */
@Component
@Slf4j
public class StompAuthChannelInterceptor implements ChannelInterceptor {

    private static final String BEARER_PREFIX = "Bearer ";
    private static final String KITCHEN_TOPIC = "/topic/kitchen-orders";
    private static final String CUSTOMER_TOPIC_PREFIX = "/topic/order-status/";

    /**
     * Sufixo aceito em /topic/order-status/{orderCode}: só letras, dígitos, '-' e '_' (1 a 32). Exclui
     * * ? { } e '/', que tornariam o destino um padrão ou um subcaminho. Mais permissivo que o formato
     * atual do OrderCodeGenerator (PM-XXXXX) de propósito: a regra aqui é "nunca um padrão", não validar
     * o código; a existência do pedido não é verificada neste interceptor.
     */
    private static final Pattern ORDER_CODE = Pattern.compile("[A-Za-z0-9_-]{1,32}");

    /**
     * OrderCodeGenerator produz ~26 bits de entropia (5 caracteres base36)
     * — o bastante para não ser adivinhado por acidente, mas não para
     * resistir a uma varredura automatizada sem limite de tentativas (uma
     * conexão STOMP aberta pode tentar SUBSCRIBE em muitos códigos por
     * segundo, sem o custo de um round-trip HTTP por tentativa). Um
     * cliente legítimo assina exatamente 1 tópico de pedido por sessão
     * (ver main.js: subscribeToOrderStatus é chamado uma única vez, no
     * evento 'order-created'). O limite abaixo é a defesa contra
     * enumeração, sem exigir login do Customer nem alterar o formato do
     * orderCode (que precisa continuar curto para ser lido em voz alta no
     * balcão — ver OrderCodeGenerator).
     */
    private static final int MAX_ORDER_TOPICS_PER_SESSION = 3;

    private final JwtService jwtService;
    private final Clock clock;

    private final Map<String, Set<String>> orderTopicsBySession = new ConcurrentHashMap<>();

    // Expiração do JWT apresentado no CONNECT, por sessão autenticada (epoch ms). O token só é validado no CONNECT;
    // sem isto uma sessão da cozinha aberta continuaria recebendo /topic/kitchen-orders (com telefone do cliente)
    // depois de o token vencer. Sessões anônimas (Customer App) não entram aqui e não expiram.
    private final Map<String, Long> authExpiresAtBySession = new ConcurrentHashMap<>();

    private final ChannelInterceptor outboundInterceptor = new ChannelInterceptor() {
        @Override
        public Message<?> preSend(@NonNull Message<?> message, @NonNull MessageChannel channel) {
            return expireOutbound(message);
        }
    };

    public StompAuthChannelInterceptor(JwtService jwtService) {
        this(jwtService, Clock.systemUTC());
    }

    @Autowired
    public StompAuthChannelInterceptor(JwtService jwtService, Clock clock) {
        this.jwtService = jwtService;
        this.clock = clock;
    }

    /** Interceptor do clientOutboundChannel: nenhuma entrega a uma sessão cujo token já venceu. */
    public ChannelInterceptor outboundInterceptor() {
        return outboundInterceptor;
    }

    @Override
    public Message<?> preSend(@NonNull Message<?> message, @NonNull MessageChannel channel) {
        StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        if (accessor == null || accessor.getCommand() == null) {
            return message;
        }

        StompCommand command = accessor.getCommand();
        if (command != StompCommand.CONNECT && command != StompCommand.STOMP && command != StompCommand.DISCONNECT
                && isAuthExpired(accessor.getSessionId())) {
            // O Spring responde ERROR e fecha a conexão; o Kitchen Dashboard vê a queda e volta ao login.
            log.info("STOMP_SESSION_EXPIRED direction=inbound frame={}", command);
            throw new MessagingException("Sessão expirada");
        }
        if (command == StompCommand.CONNECT || command == StompCommand.STOMP) {
            handleConnect(accessor);
        } else if (command == StompCommand.SUBSCRIBE) {
            handleSubscribe(accessor);
        } else if (command == StompCommand.SEND || command == StompCommand.MESSAGE) {
            rejectClientPublish(accessor);
        }

        return message;
    }

    @EventListener
    public void onSessionDisconnect(SessionDisconnectEvent event) {
        orderTopicsBySession.remove(event.getSessionId());
        authExpiresAtBySession.remove(event.getSessionId());
    }

    private boolean isAuthExpired(String sessionId) {
        Long expiresAt = sessionId == null ? null : authExpiresAtBySession.get(sessionId);
        return expiresAt != null && clock.millis() >= expiresAt;
    }

    private Message<?> expireOutbound(Message<?> message) {
        if (!SimpMessageType.MESSAGE.equals(SimpMessageHeaderAccessor.getMessageType(message.getHeaders()))) {
            return message;
        }
        String sessionId = SimpMessageHeaderAccessor.getSessionId(message.getHeaders());
        if (!isAuthExpired(sessionId)) {
            return message;
        }
        // Troca a entrega por um ERROR: o StompSubProtocolHandler envia o frame e fecha a sessão WebSocket.
        log.info("STOMP_SESSION_EXPIRED direction=outbound");
        StompHeaderAccessor error = StompHeaderAccessor.create(StompCommand.ERROR);
        error.setSessionId(sessionId);
        error.setMessage("Sessão expirada");
        return MessageBuilder.createMessage(new byte[0], error.getMessageHeaders());
    }

    private void handleConnect(StompHeaderAccessor accessor) {
        String header = accessor.getFirstNativeHeader("Authorization");
        if (header == null || !header.startsWith(BEARER_PREFIX)) {
            return; // sem credencial — segue anônimo (fluxo do Customer)
        }

        try {
            Claims claims = jwtService.parseAndValidate(header.substring(BEARER_PREFIX.length()));
            String email = jwtService.extractEmail(claims);
            String role = jwtService.extractRole(claims);

            Authentication authentication = new UsernamePasswordAuthenticationToken(
                    email, null, List.of(new SimpleGrantedAuthority("ROLE_" + role)));
            accessor.setUser(authentication);
            Date expiration = claims.getExpiration();
            if (accessor.getSessionId() != null && expiration != null) {
                authExpiresAtBySession.put(accessor.getSessionId(), expiration.getTime());
            }
        } catch (JwtException | IllegalArgumentException ex) {
            log.debug("CONNECT STOMP rejeitado: {}", ex.getClass().getSimpleName());
            throw new MessagingException("Token inválido ou expirado");
        }
    }

    private void handleSubscribe(StompHeaderAccessor accessor) {
        String destination = accessor.getDestination();

        if (KITCHEN_TOPIC.equals(destination)) {
            authorizeKitchenSubscription(accessor);
        } else if (isCustomerOrderTopic(destination)) {
            throttleCustomerSubscription(accessor, destination);
        } else {
            // Negação por padrão. O destino não é registrado: é controlado pelo cliente.
            log.warn("SUBSCRIBE STOMP rejeitado: destino fora da lista de permitidos (sessão {})",
                    accessor.getSessionId());
            throw new MessagingException("Destino não permitido");
        }
    }

    private static boolean isCustomerOrderTopic(String destination) {
        return destination != null
                && destination.startsWith(CUSTOMER_TOPIC_PREFIX)
                && ORDER_CODE.matcher(destination.substring(CUSTOMER_TOPIC_PREFIX.length())).matches();
    }

    /**
     * Nenhum cliente publica via STOMP (ver o Javadoc da classe). O destino não é registrado: é controlado
     * pelo cliente.
     */
    private void rejectClientPublish(StompHeaderAccessor accessor) {
        log.warn("Publicação STOMP de cliente rejeitada (sessão {}, frame {})",
                accessor.getSessionId(), accessor.getCommand());
        throw new MessagingException("Clientes não podem publicar mensagens");
    }

    /**
     * accessor.getUser() aqui reflete o Principal associado no CONNECT
     * desta mesma sessão STOMP — o Spring propaga isso automaticamente
     * entre frames da mesma sessão (StompSubProtocolHandler), sem esta
     * classe precisar guardar estado de autenticação por sessão.
     */
    private void authorizeKitchenSubscription(StompHeaderAccessor accessor) {
        Principal user = accessor.getUser();
        boolean authorized = user instanceof Authentication auth && auth.getAuthorities().stream()
                .map(Object::toString)
                .anyMatch(role -> role.equals("ROLE_KITCHEN") || role.equals("ROLE_OWNER"));

        if (!authorized) {
            log.debug("SUBSCRIBE a {} rejeitado — sessão sem role KITCHEN/OWNER", KITCHEN_TOPIC);
            throw new MessagingException("Não autorizado a assinar este tópico");
        }
    }

    private void throttleCustomerSubscription(StompHeaderAccessor accessor, String destination) {
        Set<String> topics = orderTopicsBySession.computeIfAbsent(
                accessor.getSessionId(), id -> ConcurrentHashMap.newKeySet());
        topics.add(destination);

        if (topics.size() > MAX_ORDER_TOPICS_PER_SESSION) {
            log.warn("Sessão STOMP {} excedeu o limite de tópicos de pedido distintos numa única conexão", accessor.getSessionId());
            throw new MessagingException("Limite de assinaturas excedido");
        }
    }
}