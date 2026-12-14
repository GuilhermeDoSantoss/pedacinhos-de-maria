package com.pedacinhodemaria.modules.order.service;

import com.pedacinhodemaria.modules.menu.domain.Drink;
import com.pedacinhodemaria.modules.menu.domain.Extra;
import com.pedacinhodemaria.modules.menu.domain.SideDish;
import com.pedacinhodemaria.modules.menu.service.DrinkService;
import com.pedacinhodemaria.modules.menu.service.ExtraService;
import com.pedacinhodemaria.modules.menu.service.MenuService;
import com.pedacinhodemaria.modules.menu.domain.Meal;
import com.pedacinhodemaria.modules.menu.service.SideDishService;
import com.pedacinhodemaria.modules.order.domain.Order;
import com.pedacinhodemaria.modules.order.domain.WhatsAppConsent;
import com.pedacinhodemaria.modules.order.domain.OrderDrinkSnapshot;
import com.pedacinhodemaria.modules.order.domain.OrderExtraSnapshot;
import com.pedacinhodemaria.modules.order.domain.OrderStatus;
import com.pedacinhodemaria.modules.order.domain.OrderType;
import com.pedacinhodemaria.modules.order.domain.PaymentMethod;
import com.pedacinhodemaria.modules.order.domain.PaymentMode;
import com.pedacinhodemaria.modules.order.dto.CreateOrderRequest;
import com.pedacinhodemaria.modules.order.dto.OrderResponse;
import com.pedacinhodemaria.modules.order.repository.OrderRepository;
import com.pedacinhodemaria.modules.order.mapper.OrderMapper;
import com.pedacinhodemaria.modules.order.websocket.OrderEventPublisher;
import com.pedacinhodemaria.modules.payment.service.OnlinePaymentAvailability;
import com.pedacinhodemaria.shared.exception.OrderIdempotencyException;
import com.pedacinhodemaria.shared.exception.PaymentNotAllowedException;
import com.pedacinhodemaria.shared.exception.InvalidPaymentModeException;
import com.pedacinhodemaria.shared.exception.InvalidPhoneNumberException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Orquestra a criação de um pedido: valida, resolve prato + acompanhamento +
 * extras, calcula o total, persiste, e dispara o efeito colateral mais
 * importante do sistema — notificar a cozinha em tempo real.
 *
 * Pedido AT_COUNTER (padrão) nasce RECEIVED e vai à cozinha na hora. Pedido
 * ONLINE nasce PENDING_PAYMENT e NÃO é publicado: só chega à cozinha quando o
 * pagamento for confirmado.
 *
 * Camada: application (use case). Não conhece detalhes de MongoDB nem de
 * STOMP — depende de abstrações (OrderRepository, OrderEventPublisher)
 * injetadas, o que permite trocar a implementação de qualquer uma das duas
 * sem alterar esta classe.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class CreateOrderUseCase {

    private static final int MAX_CODE_GENERATION_ATTEMPTS = 5;
    /** Formato aceito para a chave: o que crypto.randomUUID() do navegador gera cabe aqui. */
    private static final Pattern IDEMPOTENCY_KEY = Pattern.compile("^[A-Za-z0-9_-]{16,64}$");

    private final MenuService menuService;
    private final SideDishService sideDishService;
    private final ExtraService extraService;
    private final DrinkService drinkService;
    private final OrderRepository orderRepository;
    private final OrderMapper orderMapper;
    private final OrderEventPublisher eventPublisher;
    private final OrderCodeGenerator codeGenerator;
    private final PickupTimePolicy pickupTimePolicy;
    private final PhoneNumberNormalizer phoneNumberNormalizer;
    private final OnlinePaymentAvailability onlinePaymentAvailability;

    /**
     * Cria um pedido e, se for de balcão, notifica a cozinha em tempo real.
     *
     * Regra de negócio: preço/nome do prato, acompanhamento e cada extra são
     * copiados (snapshot) para o pedido no momento da criação — se o Owner
     * mudar o cardápio depois, pedidos já em andamento não são afetados.
     *
     * O total (`totalPrice`) é sempre calculado aqui, no backend — nunca
     * confiado a um valor vindo do frontend. O Customer App mostra um total
     * estimado só para UX; este método é a única fonte de verdade sobre
     * quanto o pedido de fato custa.
     *
     * @throws InvalidPaymentModeException se o pedido for ONLINE com forma de pagamento diferente de PIX
     * @throws PaymentNotAllowedException se o pedido for ONLINE e o pagamento online estiver indisponível
     * @throws com.pedacinhodemaria.shared.exception.MealNotFoundException se o mealId não existir ou não estiver ativo
     * @throws com.pedacinhodemaria.shared.exception.SideDishNotFoundException se o sideDishId não existir ou não estiver ativo
     * @throws com.pedacinhodemaria.shared.exception.ExtraNotFoundException se algum extraId não existir ou não estiver ativo
     * @throws com.pedacinhodemaria.shared.exception.InvalidPickupTimeException se o horário estiver fora da janela de funcionamento ou no passado
     */
    public OrderResponse execute(CreateOrderRequest request) {
        return execute(request, null);
    }

    /**
     * Criação idempotente. Com a chave (cabeçalho Idempotency-Key), repetir a MESMA tentativa devolve o pedido
     * já criado, sem gravar outro e sem avisar a cozinha de novo: cobre o segundo clique, a nova tentativa depois
     * de um timeout e duas requisições simultâneas (o índice único do banco decide quem grava). A mesma chave
     * com outro conteúdo é recusada. Sem a chave o comportamento é o de sempre.
     *
     * @throws OrderIdempotencyException chave fora do formato (400) ou já usada para outro pedido (409)
     */
    public OrderResponse execute(CreateOrderRequest request, String idempotencyKey) {
        String key = requireValidKey(idempotencyKey);
        String fingerprint = key == null ? null : fingerprintOf(request);
        if (key != null) {
            Optional<Order> existing = orderRepository.findByIdempotencyKey(key);
            if (existing.isPresent()) {
                return replay(existing.get(), fingerprint);
            }
        }

        PaymentMode paymentMode = resolvePaymentMode(request);

        Meal meal = menuService.getActiveMealOrThrow(request.mealId());
        SideDish sideDish = resolveSideDish(meal, request.sideDishId());
        List<Extra> extras = resolveExtras(request.extraIds());
        List<Drink> drinks = resolveDrinks(request.drinkIds());

        pickupTimePolicy.validate(request.pickupTime());

        BigDecimal totalPrice = calculateTotal(meal, sideDish, extras, drinks);

        Order order = Order.builder()
                .orderCode(generateUniqueOrderCode())
                .customerName(request.customerName().trim())
                .mealId(meal.getId())
                .mealName(meal.getName())
                .mealPrice(meal.getPrice())
                .mealPrepTimeMinutes(meal.getEstimatedPrepTimeMinutes())
                .sideDishId(sideDish != null ? sideDish.getId() : null)
                .sideDishName(sideDish != null ? sideDish.getName() : null)
                .sideDishPrice(sideDish != null ? sideDish.getPrice() : null)
                .extras(toExtraSnapshots(extras))
                .drinks(toDrinkSnapshots(drinks))
                .totalPrice(totalPrice)
                .observation(sanitizeObservation(request.observation()))
                .phoneNumber(resolvePhoneNumber(request.orderType(), request.phoneNumber()))
                .orderType(request.orderType())
                .needsDisposableCutlery(normalizeCutlery(request.orderType(), request.needsDisposableCutlery()))
                .pickupTime(request.pickupTime())
                .paymentMethod(request.paymentMethod())
                .paymentMode(paymentMode)
                .status(paymentMode == PaymentMode.ONLINE ? OrderStatus.PENDING_PAYMENT : OrderStatus.RECEIVED)
                .idempotencyKey(key)
                .idempotencyFingerprint(fingerprint)
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();

        // Sem autorização válida o pedido segue normalmente; só não haverá aviso por WhatsApp.
        order.setWhatsappConsent(WhatsAppConsent.evaluate(request.whatsappOptIn(), request.whatsappConsentTextVersion(),
                request.orderType(), order.getPhoneNumber() != null, Instant.now()));

        Order saved;
        try {
            saved = saveWithUniqueCode(order);
        } catch (IdempotentReplay replay) {
            // outra requisição com a mesma chave gravou primeiro: este pedido não existe, vale o dela
            return replay(replay.winner, fingerprint);
        }
        log.info("Pedido criado: {} — prato: {} + {} — total: {} — modo: {} — status: {}",
                saved.getOrderCode(), saved.getMealName(), saved.getSideDishName(), saved.getTotalPrice(),
                paymentMode, saved.getStatus());

        OrderResponse response = orderMapper.toResponse(saved);
        // Pedido online só é publicado quando o pagamento for confirmado.
        if (paymentMode == PaymentMode.AT_COUNTER) {
            publishSafely(response, saved.getOrderCode());
        }
        return response;
    }

    /**
     * O pedido de balcão já está gravado: o aviso à cozinha é de melhor esforço e uma falha nele nunca vira erro para
     * o cliente (que tentaria de novo) nem desfaz o pedido. O OrderEventPublisher já não lança; esta é a segunda barreira,
     * igual à de ConfirmOrderPaymentUseCase.
     */
    private void publishSafely(OrderResponse response, String orderCode) {
        try {
            eventPublisher.publishOrderCreated(response);
        } catch (RuntimeException ex) {
            log.error("ORDER_CREATED_PUBLISH_FAILED orderCode={} errorType={}", orderCode, ex.getClass().getSimpleName());
        }
    }

    /** Ausente equivale a AT_COUNTER; ONLINE só existe com PIX, único meio online suportado. */
    private PaymentMode resolvePaymentMode(CreateOrderRequest request) {
        PaymentMode mode = request.paymentMode() != null ? request.paymentMode() : PaymentMode.AT_COUNTER;
        if (mode == PaymentMode.ONLINE && request.paymentMethod() != PaymentMethod.PIX) {
            throw new InvalidPaymentModeException("O pagamento online só aceita PIX");
        }
        // Sem provedor pronto o pedido nasceria PENDING_PAYMENT sem nunca poder ser pago nem chegar à cozinha.
        if (mode == PaymentMode.ONLINE && !onlinePaymentAvailability.isAvailable()) {
            log.warn("ORDER_ONLINE_REFUSED reason=ONLINE_PAYMENT_UNAVAILABLE");
            throw new PaymentNotAllowedException(
                    "O pagamento online está indisponível no momento. Escolha pagar no balcão.");
        }
        return mode;
    }

    private SideDish resolveSideDish(Meal meal, String sideDishId) {
        if (!meal.isRequiresSideDish()) {
            return null;
        }
        return sideDishService.getActiveSideDishOrThrow(sideDishId);
    }

    /** extraIds é opcional no request — null vira lista vazia, nunca erro de validação. */
    private List<Extra> resolveExtras(List<String> extraIds) {
        if (extraIds == null || extraIds.isEmpty()) {
            return List.of();
        }
        return extraIds.stream()
                .map(extraService::getActiveExtraOrThrow)
                .toList();
    }

    private List<Drink> resolveDrinks(List<String> drinkIds) {
        if (drinkIds == null || drinkIds.isEmpty()) {
            return List.of();
        }
        return drinkIds.stream()
                .map(drinkService::getActiveDrinkOrThrow)
                .toList();
    }

    private List<OrderExtraSnapshot> toExtraSnapshots(List<Extra> extras) {
        return extras.stream()
                .map(extra -> OrderExtraSnapshot.builder()
                        .extraId(extra.getId())
                        .extraName(extra.getName())
                        .extraPrice(extra.getPrice())
                        .build())
                .toList();
    }

    private List<OrderDrinkSnapshot> toDrinkSnapshots(List<Drink> drinks) {
        return drinks.stream()
                .map(drink -> OrderDrinkSnapshot.builder()
                        .drinkId(drink.getId())
                        .drinkName(drink.getName())
                        .drinkPrice(drink.getPrice())
                        .build())
                .toList();
    }

    /**
     * sideDish.getPrice() pode ser null (acompanhamento incluso sem custo
     * adicional) — tratado como ZERO aqui, não como erro. Cada extra sempre
     * tem preço não-nulo (garantido no domínio Extra), então a soma dos
     * extras nunca precisa desse mesmo tratamento defensivo.
     */
    private BigDecimal calculateTotal(Meal meal, SideDish sideDish, List<Extra> extras, List<Drink> drinks) {
        BigDecimal total = meal.getPrice();

        if (sideDish != null && sideDish.getPrice() != null) {
            total = total.add(sideDish.getPrice());
        }
        for (Extra extra : extras) {
            total = total.add(extra.getPrice());
        }
        for (Drink drink : drinks) {
            total = total.add(drink.getPrice());
        }
        return total;
    }

    /**
     * orderCode é gerado com SecureRandom (ver OrderCodeGenerator) — colisão é muito improvável,
     * mas uma colisão quebraria a garantia de unicidade do capability token. Tenta algumas vezes
     * antes de desistir. A verificação aqui é só otimização: quem garante a unicidade é o índice
     * único order_code_unique, tratado em saveWithUniqueCode.
     */
    /**
     * Duas requisições simultâneas podem sortear o mesmo código entre a verificação e a gravação;
     * o índice único rejeita a segunda com DuplicateKeyException. Em vez de devolver 500, sorteia
     * outro código e tenta de novo (tentativas limitadas). Só o índice de orderCode pode causar
     * essa exceção na coleção de pedidos.
     */
    private Order saveWithUniqueCode(Order order) {
        for (int attempt = 1; ; attempt++) {
            try {
                return orderRepository.save(order);
            } catch (DuplicateKeyException ex) {
                if (order.getIdempotencyKey() != null) {
                    Optional<Order> winner = orderRepository.findByIdempotencyKey(order.getIdempotencyKey());
                    if (winner.isPresent()) {
                        throw new IdempotentReplay(winner.get());
                    }
                }
                if (attempt >= MAX_CODE_GENERATION_ATTEMPTS) {
                    throw new IllegalStateException("Não foi possível gravar o pedido com um orderCode único após "
                            + MAX_CODE_GENERATION_ATTEMPTS + " tentativas", ex);
                }
                log.warn("Colisão de orderCode na gravação (tentativa {}) — gerando outro código", attempt);
                order.setOrderCode(generateUniqueOrderCode());
            }
        }
    }

    /** Sinal interno: a gravação perdeu a corrida para outra requisição com a mesma chave de idempotência. */
    private static final class IdempotentReplay extends RuntimeException {
        private final transient Order winner;

        private IdempotentReplay(Order winner) {
            super(null, null, false, false);
            this.winner = winner;
        }
    }

    private String requireValidKey(String idempotencyKey) {
        if (idempotencyKey == null) {
            return null;
        }
        if (!IDEMPOTENCY_KEY.matcher(idempotencyKey).matches()) {
            throw OrderIdempotencyException.malformedKey();
        }
        return idempotencyKey;
    }

    /** Resumo do conteúdo do pedido; só o resumo é gravado, nunca o conteúdo em si. */
    private static String fingerprintOf(CreateOrderRequest request) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(request.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 indisponível", ex);
        }
    }

    private OrderResponse replay(Order existing, String fingerprint) {
        if (fingerprint == null || !fingerprint.equals(existing.getIdempotencyFingerprint())) {
            log.warn("ORDER_CREATE_IDEMPOTENCY_CONFLICT status={}", existing.getStatus());
            throw OrderIdempotencyException.keyReusedWithAnotherOrder();
        }
        log.info("ORDER_CREATE_REPLAYED status={} mode={}", existing.getStatus(), existing.getPaymentMode());
        return orderMapper.toResponse(existing);
    }

    private String generateUniqueOrderCode() {
        for (int attempt = 0; attempt < MAX_CODE_GENERATION_ATTEMPTS; attempt++) {
            String candidate = codeGenerator.generate();
            if (orderRepository.findByOrderCode(candidate).isEmpty()) {
                return candidate;
            }
            log.warn("Colisão de orderCode detectada na tentativa {} — regenerando", attempt + 1);
        }
        throw new IllegalStateException("Não foi possível gerar um orderCode único após "
                + MAX_CODE_GENERATION_ATTEMPTS + " tentativas");
    }

    /**
     * Garante a invariante "cutelaria só existe para TAKEAWAY" no momento da
     * criação, independente do que o frontend mandou. Defesa em profundidade:
     * mesmo que um bug no Customer App envie needsDisposableCutlery=true
     * junto com orderType=DINE_IN, o backend nunca persiste essa combinação
     * inconsistente — força null, que é o valor correto para "pergunta não
     * se aplica".
     */
    private Boolean normalizeCutlery(OrderType orderType, Boolean requested) {
        if (orderType != OrderType.TAKEAWAY) {
            return null;
        }
        return requested != null && requested;
    }

    private String resolvePhoneNumber(OrderType orderType, String phoneNumber) {
        boolean required = orderType == OrderType.TAKEAWAY;
        try {
            return phoneNumberNormalizer.normalizeAndValidate(phoneNumber, required);
        } catch (IllegalArgumentException ex) {
            throw new InvalidPhoneNumberException(ex.getMessage());
        }
    }

    /** Corta espaços e limita tamanho — a validação de 140 chars já ocorreu no DTO, isso é defesa em profundidade. */
    private String sanitizeObservation(String observation) {
        return observation == null ? null : observation.trim();
    }
}
