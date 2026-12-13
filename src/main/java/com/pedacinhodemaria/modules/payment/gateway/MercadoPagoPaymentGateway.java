package com.pedacinhodemaria.modules.payment.gateway;

import com.pedacinhodemaria.modules.payment.domain.PaymentEventType;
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
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;
import java.util.function.Supplier;

/**
 * Adapter LEGADO do Mercado Pago (Orders API), mantido somente para CONSULTAR e CANCELAR cobranças antigas.
 *
 * Este adapter não cria cobranças. O pagamento online do produto é o PIX Copia e Cola da OpenPix, mostrado no
 * próprio site (ADR-0010); a criação por Checkout Pro, com redirecionamento do cliente, foi removida do código.
 * {@link #createPayment} recusa sempre, sem nenhuma chamada HTTP, e {@link #canCreateCharges} é sempre falso:
 * a garantia vale no próprio adapter, além da seleção de provedor (PaymentProviderSelection), que já impede
 * autorizar a criação com este provedor.
 *
 * ATIVADO SOMENTE quando app.payment.provider=mercadopago (ver @ConditionalOnProperty abaixo; sem a propriedade
 * o gateway ativo é UnavailablePaymentGateway). Serve para conciliar cobranças do Mercado Pago que ainda
 * existam no banco: a aprovação continua exigindo order processada, transação creditada por PIX, valor exato e
 * BRL. Enquanto o bean não é criado, nenhum @Value deste construtor é sequer avaliado.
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

    private static final String CREATION_REMOVED =
            "O Mercado Pago não cria cobranças: disponível somente para consulta de cobranças antigas";
    private static final String EXPECTED_CURRENCY = "BRL";
    private static final String PIX_METHOD_ID = "pix";
    private static final String PIX_METHOD_TYPE = "bank_transfer";
    private final RestClient restClient;
    private final String accessToken;

    public MercadoPagoPaymentGateway(RestClient.Builder restClientBuilder, String baseUrl, String accessToken) {
        this(restClientBuilder, baseUrl, accessToken, null);
    }

    @Autowired
    public MercadoPagoPaymentGateway(RestClient.Builder restClientBuilder,
                                      @Value("${app.mercadopago.base-url}") String baseUrl,
                                      @Value("${app.mercadopago.access-token}") String accessToken,
                                      @Qualifier("mercadoPagoRequestFactory") ObjectProvider<ClientHttpRequestFactory> requestFactory) {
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

    /**
     * Sempre recusa, sem falar com o provedor: cobranças novas são criadas somente pela OpenPix. A recusa é uma
     * rejeição definitiva (nenhuma cobrança pode ter sido criada), não um resultado ambíguo.
     */
    @Override
    public PaymentGatewayResponse createPayment(PaymentGatewayRequest request) {
        throw new PaymentGatewayValidationException(CREATION_REMOVED);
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
     * Nunca está pronto para criar cobranças: este adapter só consulta e cancela cobranças antigas.
     */
    @Override
    public boolean canCreateCharges() {
        return false;
    }

    @Override
    public String unavailableReason() {
        return CREATION_REMOVED;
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
