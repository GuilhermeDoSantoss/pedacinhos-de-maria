package com.pedacinhodemaria.modules.payment.gateway;

import com.pedacinhodemaria.modules.payment.domain.PaymentEventType;
import com.pedacinhodemaria.modules.payment.gateway.mercadopago.MercadoPagoOrderRequest;
import com.pedacinhodemaria.modules.payment.gateway.mercadopago.MercadoPagoOrderResponse;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * Adapter real de PaymentGateway para o Mercado Pago: Checkout Pro via Orders API (type=online,
 * processing_mode=manual). A criação devolve o checkout_url do Mercado Pago, para onde o cliente é
 * redirecionado e onde conclui o pagamento por PIX; o código Copia e Cola é mostrado lá, não aqui.
 *
 * ATIVADO SOMENTE quando app.payment.provider=mercadopago (ver @ConditionalOnProperty abaixo; sem a propriedade
 * o gateway ativo é UnavailablePaymentGateway). Enquanto o bean não é criado, nenhum @Value deste construtor é
 * sequer avaliado: é isso que garante que o projeto sobe normalmente sem Access Token configurado.
 *
 * O objeto payer é omitido por inteiro: com ele, payer.email seria obrigatório, e o sistema não coleta nem
 * inventa dados do cliente. Os tipos de meio de pagamento listados em
 * app.mercadopago.checkout.not-allowed-types são excluídos para que sobre apenas o PIX (bank_transfer); se a
 * exclusão realmente vale é uma verificação de Sandbox (MercadoPagoCheckoutProSandboxIT), e por isso a
 * aprovação também exige que o meio de pagamento da transação creditada seja o PIX.
 *
 * A idempotência repetindo a mesma chave não prova por quanto tempo o provedor retém a chave; por isso a
 * aplicação não repete createPayment por padrão (ver PaymentCreationPolicy). Produção não foi validada nem
 * ativada.
 *
 * RestClient (não WebClient/Feign/OkHttp) porque já está disponível via
 * spring-boot-starter-web, sem dependência nova — suficiente para uma
 * única chamada HTTP síncrona, sem necessidade de programação reativa.
 */
@Component
@ConditionalOnProperty(name = "app.payment.provider", havingValue = "mercadopago")
@Slf4j
public class MercadoPagoPaymentGateway implements PaymentGateway, ChargeCreationReadiness {

    private static final String ORDERS_PATH = "/v1/orders";

    /**
     * Menor validade que o provedor aceita para PIX online (30 min). O prazo de 5 minutos do cliente é
     * aplicado por CreatePaymentUseCase, e a cobrança é cancelada no provedor quando esse prazo vence
     * (cancelPayment); esta validade só limita a vida da cobrança se o cancelamento falhar.
     */
    private static final Duration REQUESTED_EXPIRATION = Duration.ofMinutes(30);

    /**
     * Tipos que a configuração SEMPRE precisa excluir para o checkout não oferecer outros meios além do PIX:
     * cartões, boleto, saldo em conta e carteiras digitais (wallet; digital_wallet não é um valor válido). Outros
     * tipos da conta, listados por GET /v1/payment_methods, entram por configuração depois da conferência no
     * Sandbox. bank_transfer, que carrega o PIX, nunca pode ser excluído.
     */
    private static final List<String> REQUIRED_EXCLUDED_TYPES =
            List.of("credit_card", "debit_card", "ticket", "account_money", "wallet");
    /** Literal de compilação (@Value só aceita constante); mantenha igual a REQUIRED_EXCLUDED_TYPES. */
    private static final String DEFAULT_NOT_ALLOWED_TYPES = "credit_card,debit_card,ticket,account_money,wallet";
    private static final Pattern METHOD_TOKEN = Pattern.compile("[a-z][a-z0-9_]*");
    private static final String CHECKOUT_ITEM_TITLE = "Pedido Pedacinho de Maria";
    private static final String EXPECTED_CURRENCY = "BRL";
    private static final String PIX_METHOD_ID = "pix";
    private static final String PIX_METHOD_TYPE = "bank_transfer";
    private static final List<String> TRUSTED_CHECKOUT_DOMAINS = List.of("mercadopago.com.br", "mercadopago.com");

    private final RestClient restClient;
    private final String accessToken;
    private final String returnUrl;
    private final List<String> notAllowedTypes;
    private final List<String> notAllowedIds;

    public MercadoPagoPaymentGateway(RestClient.Builder restClientBuilder, String baseUrl, String accessToken) {
        this(restClientBuilder, baseUrl, accessToken, "", DEFAULT_NOT_ALLOWED_TYPES, null);
    }

    public MercadoPagoPaymentGateway(RestClient.Builder restClientBuilder, String baseUrl, String accessToken,
                                     String returnUrl, String notAllowedTypes) {
        this(restClientBuilder, baseUrl, accessToken, returnUrl, notAllowedTypes, null);
    }

    public MercadoPagoPaymentGateway(RestClient.Builder restClientBuilder, String baseUrl, String accessToken,
                                     String returnUrl, String notAllowedTypes,
                                     ObjectProvider<ClientHttpRequestFactory> requestFactory) {
        this(restClientBuilder, baseUrl, accessToken, returnUrl, notAllowedTypes, "", requestFactory);
    }

    @Autowired
    public MercadoPagoPaymentGateway(RestClient.Builder restClientBuilder,
                                      @Value("${app.mercadopago.base-url}") String baseUrl,
                                      @Value("${app.mercadopago.access-token}") String accessToken,
                                      @Value("${app.mercadopago.checkout.return-url:}") String returnUrl,
                                      @Value("${app.mercadopago.checkout.not-allowed-types:" + DEFAULT_NOT_ALLOWED_TYPES + "}")
                                      String notAllowedTypes,
                                      @Value("${app.mercadopago.checkout.not-allowed-ids:}") String notAllowedIds,
                                      @Qualifier("mercadoPagoRequestFactory") ObjectProvider<ClientHttpRequestFactory> requestFactory) {
        this.returnUrl = returnUrl == null ? "" : returnUrl.strip();
        this.notAllowedTypes = MercadoPagoOrderRequest.parseTypes(notAllowedTypes);
        this.notAllowedIds = MercadoPagoOrderRequest.parseTypes(notAllowedIds);
        ClientHttpRequestFactory factory = requestFactory == null ? null : requestFactory.getIfAvailable();
        if (factory != null) {
            restClientBuilder.requestFactory(factory);
        }
        this.restClient = restClientBuilder.baseUrl(baseUrl).build();
        this.accessToken = accessToken;
    }

    @PostConstruct
    void warnIfTokenMissing() {
        if (accessToken == null || accessToken.isBlank()) {
            log.warn("MERCADOPAGO_GATEWAY_ACTIVE_WITHOUT_TOKEN — app.payment.provider=mercadopago está ativo, "
                    + "mas app.mercadopago.access-token está vazio. Toda chamada real falhará com 401 até o "
                    + "token ser configurado.");
        } else {
            log.info("MERCADOPAGO_GATEWAY_ACTIVE — chamadas reais ao Mercado Pago estão habilitadas.");
        }
    }

    @Override
    public PaymentGatewayResponse createPayment(PaymentGatewayRequest request) {
        if (checkoutConfigurationProblem() != null) {
            throw new PaymentGatewayValidationException("Checkout do Mercado Pago não configurado");
        }
        MercadoPagoOrderRequest body = MercadoPagoOrderRequest.forCheckoutPro(
                request.paymentId(), request.amount(), REQUESTED_EXPIRATION, CHECKOUT_ITEM_TITLE, returnUrl,
                notAllowedTypes, notAllowedIds);

        MercadoPagoOrderResponse response = send(() -> restClient.post()
                .uri(ORDERS_PATH)
                .header("Authorization", "Bearer " + accessToken)
                .header("X-Idempotency-Key", request.paymentId())
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .body(MercadoPagoOrderResponse.class));
        return toGatewayResponse(response, request);
    }

    @Override
    public PaymentGatewayStatus fetchPayment(String providerTransactionId) {
        return toGatewayStatus(send(() -> restClient.get()
                .uri(ORDERS_PATH + "/{id}", providerTransactionId)
                .header("Authorization", "Bearer " + accessToken)
                .retrieve()
                .body(MercadoPagoOrderResponse.class)), providerTransactionId);
    }

    /**
     * POST /v1/orders/{id}/cancel só vale para order ainda pendente. Em 409 (já paga ou já encerrada) o
     * estado real vem da consulta seguinte; o corpo da resposta de cancelamento nunca é usado como prova.
     * Só o 409 é absorvido: qualquer outra falha (inclusive 4xx ambíguo e 404) propaga sem consulta, e a
     * cobrança deve continuar sendo tratada como pagável.
     */
    @Override
    public PaymentGatewayStatus cancelPayment(String providerTransactionId) {
        try {
            send(() -> restClient.post()
                    .uri(ORDERS_PATH + "/{id}/cancel", providerTransactionId)
                    .header("Authorization", "Bearer " + accessToken)
                    .header("X-Idempotency-Key", "cancel-" + providerTransactionId)
                    .retrieve()
                    .toBodilessEntity());
        } catch (PaymentGatewayConflictException ex) {
            log.info("MERCADOPAGO_CANCEL_NOT_APPLICABLE — consultando o estado real da order");
        }
        return fetchPayment(providerTransactionId);
    }

    @Override
    public String providerName() {
        return "MERCADOPAGO";
    }

    /**
     * Pronto para criar cobranças quando há token, uma URL de retorno https para o Customer App e uma lista de
     * tipos excluídos que nunca remove bank_transfer (o PIX). Isso não prova que a restrição vale no provedor:
     * essa prova é do teste de Sandbox, e quem autoriza vender é app.payment.online.creation-enabled.
     */
    @Override
    public boolean canCreateCharges() {
        return unavailableReason() == null;
    }

    @Override
    public String unavailableReason() {
        if (isBlank(accessToken)) {
            return "Token do Mercado Pago não configurado";
        }
        return checkoutConfigurationProblem();
    }

    /** O que impede o checkout de ser enviado ao provedor com segurança; null quando a configuração está completa. */
    private String checkoutConfigurationProblem() {
        if (!isValidReturnUrl(returnUrl)) {
            return "URL de retorno do checkout (app.mercadopago.checkout.return-url) ausente ou fora de https";
        }
        return restrictionsProblem();
    }

    private String restrictionsProblem() {
        if (notAllowedTypes.isEmpty()) {
            return "Nenhum tipo de meio de pagamento excluído: o checkout ofereceria outros meios além do PIX";
        }
        if (notAllowedTypes.contains("digital_wallet")) {
            return "Tipo digital_wallet inválido: carteiras digitais são excluídas com o tipo wallet";
        }
        if (!notAllowedTypes.stream().allMatch(type -> METHOD_TOKEN.matcher(type).matches())
                || !notAllowedIds.stream().allMatch(id -> METHOD_TOKEN.matcher(id).matches())) {
            return "Tipo ou id de meio de pagamento excluído com formato inválido";
        }
        if (notAllowedTypes.contains(PIX_METHOD_TYPE) || notAllowedTypes.contains(PIX_METHOD_ID)
                || notAllowedIds.contains(PIX_METHOD_ID)) {
            return "O PIX (tipo bank_transfer, id pix) não pode ser excluído";
        }
        List<String> missing = REQUIRED_EXCLUDED_TYPES.stream().filter(type -> !notAllowedTypes.contains(type)).toList();
        if (!missing.isEmpty()) {
            return "Faltam tipos obrigatórios na exclusão de meios de pagamento: " + String.join(", ", missing);
        }
        return null;
    }

    private static boolean isValidReturnUrl(String url) {
        if (isBlank(url)) {
            return false;
        }
        try {
            URI uri = URI.create(url);
            return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null
                    && uri.getUserInfo() == null && uri.getFragment() == null;
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private <T> T send(Supplier<T> call) {
        try {
            return call.get();
        } catch (RestClientResponseException ex) {
            throw translateHttpError(ex);
        } catch (ResourceAccessException ex) {
            // timeout, conexão recusada, DNS
            log.warn("MERCADOPAGO_GATEWAY_UNAVAILABLE reason={}", ex.getClass().getSimpleName());
            throw new PaymentGatewayUnavailableException("Mercado Pago indisponível no momento");
        } catch (RestClientException ex) {
            // 2xx com corpo que não pôde ser lido (ex.: não-JSON)
            throw invalidResponse("corpo ilegível");
        }
    }

    /**
     * Estado da order segundo o provedor: processed+accredited é aprovado; expired (no status ou no
     * detalhe), canceled e failed são finais; qualquer outro (ex.: action_required) é pendente. É o mesmo
     * mapeamento da Webhook Lambda.
     */
    private PaymentGatewayStatus toGatewayStatus(MercadoPagoOrderResponse response, String requestedOrderId) {
        if (response == null || isBlank(response.id()) || isBlank(response.externalReference())
                || isBlank(response.totalAmount())) {
            throw invalidResponse("order sem id, external_reference ou total_amount");
        }
        if (!response.id().equals(requestedOrderId)) {
            throw invalidResponse("order devolvida diferente da consultada");
        }
        BigDecimal amount;
        try {
            amount = new BigDecimal(response.totalAmount());
        } catch (NumberFormatException ex) {
            throw invalidResponse("total_amount ilegível");
        }
        PaymentEventType state = toState(response.status(), response.statusDetail());
        if (state == PaymentEventType.PAYMENT_APPROVED && !isConfirmedPixPayment(response, amount)) {
            // Dinheiro possivelmente recebido por outro meio, em outra moeda ou sem prova do valor pago: nunca vira
            // aprovação automática. A order segue pendente e o caso precisa de conferência humana.
            log.error("MERCADOPAGO_APPROVAL_WITHOUT_PIX_EVIDENCE — order aprovada sem transação PIX creditada, "
                    + "em BRL e com o valor pago comprovado; não será confirmada automaticamente");
            state = PaymentEventType.PROVIDER_ACCEPTED;
        }
        return new PaymentGatewayStatus(response.id(), response.externalReference(), amount, response.currency(), state);
    }

    /**
     * Aprovação exige TODAS as evidências juntas: moeda BRL, uma transação processed/accredited cujo meio de
     * pagamento é o PIX (id pix e, quando informado, tipo bank_transfer) e a prova do valor pago. O valor pago
     * pode vir na transação (paid_amount) e/ou na order (total_paid_amount): ao menos um precisa vir e todos os
     * que vierem precisam ser exatamente o valor da order. Ausente, vazio, ilegível ou diferente não prova nada.
     */
    private boolean isConfirmedPixPayment(MercadoPagoOrderResponse response, BigDecimal orderAmount) {
        if (!EXPECTED_CURRENCY.equals(response.currency())) {
            return false;
        }
        return response.accreditedPayment()
                .filter(payment -> PIX_METHOD_ID.equals(payment.methodId()))
                .filter(payment -> payment.methodType() == null || PIX_METHOD_TYPE.equals(payment.methodType()))
                .filter(payment -> paidAmountsProveOrderAmount(orderAmount, payment.paidAmount(), response.totalPaidAmount()))
                .isPresent();
    }

    private static boolean paidAmountsProveOrderAmount(BigDecimal expected, String... paidAmounts) {
        List<String> informed = Arrays.stream(paidAmounts).filter(value -> !isBlank(value)).toList();
        if (informed.isEmpty()) {
            return false;
        }
        try {
            return informed.stream().allMatch(paid -> expected.compareTo(new BigDecimal(paid.strip())) == 0);
        } catch (NumberFormatException ex) {
            return false;
        }
    }

    private static PaymentEventType toState(String status, String statusDetail) {
        if ("processed".equals(status) && "accredited".equals(statusDetail)) {
            return PaymentEventType.PAYMENT_APPROVED;
        }
        if ("expired".equals(status) || "expired".equals(statusDetail)) {
            return PaymentEventType.PAYMENT_EXPIRED;
        }
        if ("canceled".equals(status) || "cancelled".equals(status)) {
            return PaymentEventType.PAYMENT_CANCELLED;
        }
        if ("failed".equals(status)) {
            return PaymentEventType.PAYMENT_FAILED;
        }
        return PaymentEventType.PROVIDER_ACCEPTED;
    }

    /**
     * Mapeamento para o contrato do port: o cliente é levado ao checkout_url, então a resposta só carrega a order,
     * o endereço do checkout e a validade. A criação confere que a order devolvida é a que foi pedida (referência,
     * valor e BRL) e que o endereço é https de um domínio do Mercado Pago. A validade vem do provedor; sem ela, ou
     * ilegível, a resposta é rejeitada em vez de cair em um relógio local, que seria uma segunda fonte de verdade.
     */
    private PaymentGatewayResponse toGatewayResponse(MercadoPagoOrderResponse response, PaymentGatewayRequest request) {
        if (response == null || isBlank(response.id())) {
            throw invalidResponse("order sem id");
        }
        if (!isTrustedCheckoutUrl(response.checkoutUrl())) {
            throw invalidResponse("checkout_url ausente ou fora do domínio do Mercado Pago");
        }
        if (!request.paymentId().equals(response.externalReference())) {
            throw invalidResponse("external_reference diferente do solicitado");
        }
        if (request.amount().compareTo(parseAmount(response.totalAmount())) != 0) {
            throw invalidResponse("total_amount diferente do solicitado");
        }
        if (response.currency() != null && !EXPECTED_CURRENCY.equals(response.currency())) {
            throw invalidResponse("moeda diferente de BRL");
        }
        return new PaymentGatewayResponse(response.id(), null, null, expiration(response), response.checkoutUrl());
    }

    /** O checkout_url é entregue ao cliente para redirecionamento: só https e só domínios do Mercado Pago. */
    private static boolean isTrustedCheckoutUrl(String url) {
        if (isBlank(url)) {
            return false;
        }
        try {
            URI uri = URI.create(url);
            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
            boolean trustedHost = TRUSTED_CHECKOUT_DOMAINS.stream()
                    .anyMatch(domain -> host.equals(domain) || host.endsWith("." + domain));
            return "https".equalsIgnoreCase(uri.getScheme()) && trustedHost && uri.getUserInfo() == null
                    && (uri.getPort() == -1 || uri.getPort() == 443);
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private BigDecimal parseAmount(String value) {
        if (isBlank(value)) {
            throw invalidResponse("total_amount ausente");
        }
        try {
            return new BigDecimal(value);
        } catch (NumberFormatException ex) {
            throw invalidResponse("total_amount ilegível");
        }
    }

    /** Validade da order: created_date mais a duração ISO-8601 de expiration_time. */
    private Instant expiration(MercadoPagoOrderResponse response) {
        if (isBlank(response.createdDate()) || isBlank(response.expirationTime())) {
            throw invalidResponse("sem created_date ou expiration_time");
        }
        try {
            return OffsetDateTime.parse(response.createdDate()).toInstant().plus(Duration.parse(response.expirationTime()));
        } catch (DateTimeParseException ex) {
            throw invalidResponse("created_date ou expiration_time fora do formato ISO-8601");
        }
    }

    private PaymentGatewayInvalidResponseException invalidResponse(String reason) {
        log.error("MERCADOPAGO_GATEWAY_INVALID_RESPONSE reason={}", reason);
        return new PaymentGatewayInvalidResponseException("Resposta inesperada do Mercado Pago");
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    /**
     * Único ponto onde um status HTTP do Mercado Pago vira exceção do gateway. Vale para criação, consulta e
     * cancelamento; o significado financeiro de cada tipo depende da operação (ver Javadoc de cada exceção):
     * <ul>
     *   <li>401/403: {@link PaymentGatewayAuthenticationException} (configuração do token).</li>
     *   <li>409: {@link PaymentGatewayConflictException}. Na criação, a chave de idempotência já foi usada e a
     *       order pode existir; no cancelamento, a order está em estado que não aceita cancelar.</li>
     *   <li>429: {@link PaymentGatewayRateLimitException}.</li>
     *   <li>400/404/422: {@link PaymentGatewayValidationException}, rejeição HTTP da requisição. Não é prova
     *       financeira de que nenhuma cobrança existe: a documentação do provedor registra erro transitório de
     *       idempotência até em 400.</li>
     *   <li>Qualquer outro 4xx (408, 423, 425, 402, 418...), 5xx, timeout e falha de rede:
     *       {@link PaymentGatewayUnavailableException}, resultado ambíguo. Um 4xx não listado acima nunca é
     *       tratado como rejeição: 408 e 425 indicam resposta que não chegou, 423 indica operação em andamento
     *       com a mesma chave de idempotência, e variantes da Orders API podem devolver 402 depois de a order
     *       existir.</li>
     * </ul>
     *
     * Nunca inclui o corpo da resposta do provider (poderia ecoar dados
     * sensíveis) nem o header Authorization em nenhuma exceção ou log —
     * só o status HTTP e uma mensagem fixa nossa.
     */
    private PaymentGatewayException translateHttpError(RestClientResponseException ex) {
        HttpStatusCode status = ex.getStatusCode();

        if (status.value() == 401 || status.value() == 403) {
            log.error("MERCADOPAGO_GATEWAY_AUTH_FAILURE status={}", status.value());
            return new PaymentGatewayAuthenticationException("Falha de autenticação com o Mercado Pago");
        }
        if (status.value() == 409) {
            log.warn("MERCADOPAGO_GATEWAY_IDEMPOTENCY_CONFLICT");
            return new PaymentGatewayConflictException("Conflito de idempotência com o Mercado Pago");
        }
        if (status.value() == 429) {
            log.warn("MERCADOPAGO_GATEWAY_RATE_LIMITED");
            return new PaymentGatewayRateLimitException("Limite de requisições do Mercado Pago atingido");
        }
        if (status.value() == 400 || status.value() == 404 || status.value() == 422) {
            log.warn("MERCADOPAGO_GATEWAY_REQUEST_REJECTED status={}", status.value());
            return new PaymentGatewayValidationException("Mercado Pago rejeitou a requisição");
        }
        if (status.is4xxClientError()) {
            // 4xx fora da lista acima não comprova rejeição: o resultado da operação é desconhecido.
            log.warn("MERCADOPAGO_GATEWAY_RESULT_UNKNOWN status={}", status.value());
            return new PaymentGatewayUnavailableException("Mercado Pago indisponível no momento");
        }
        log.warn("MERCADOPAGO_GATEWAY_SERVER_ERROR status={}", status.value());
        return new PaymentGatewayUnavailableException("Mercado Pago indisponível no momento");
    }
}
