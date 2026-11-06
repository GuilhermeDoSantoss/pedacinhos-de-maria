package com.pedacinhodemaria.modules.payment.gateway;

import com.pedacinhodemaria.modules.payment.domain.PaymentEventType;
import com.pedacinhodemaria.modules.payment.gateway.mercadopago.MercadoPagoOrderRequest;
import com.pedacinhodemaria.modules.payment.gateway.mercadopago.MercadoPagoOrderResponse;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.function.Supplier;

/**
 * Adapter real de PaymentGateway para o Mercado Pago (Orders API).
 *
 * ATIVADO SOMENTE quando app.payment.provider=mercadopago (ver
 * @ConditionalOnProperty abaixo; sem a propriedade o gateway ativo é
 * UnavailablePaymentGateway). Enquanto o bean não é criado,
 * nenhum @Value deste construtor é sequer avaliado — é isso que garante
 * que o projeto sobe normalmente sem Access Token nenhum configurado.
 *
 * Criação de order PIX e idempotência validadas contra o SANDBOX real pelo
 * MercadoPagoSandboxSmokeIT (execução explícita). Produção não foi validada
 * nem ativada. O sandbox valida que repetir a mesma chave devolve a mesma order, mas NÃO prova por quanto
 * tempo o provedor retém a chave; por isso a aplicação não repete createPayment por padrão (ver
 * PaymentCreationPolicy).
 *
 * payer.email é obrigatório na API para PIX online, e o sistema não coleta
 * e-mail do cliente (decisão de produto). Por isso o payer só é enviado se o
 * PaymentGatewayRequest o trouxer — hoje nenhum fluxo de produção o traz, e a
 * API rejeitará a criação (PaymentGatewayValidationException). Isso é
 * deliberado: nenhum e-mail fixo ou fictício é inventado aqui.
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

    private final RestClient restClient;
    private final String accessToken;

    public MercadoPagoPaymentGateway(RestClient.Builder restClientBuilder,
                                      @Value("${app.mercadopago.base-url}") String baseUrl,
                                      @Value("${app.mercadopago.access-token}") String accessToken) {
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
        PaymentGatewayRequest.Payer payer = request.payer();
        MercadoPagoOrderRequest body = MercadoPagoOrderRequest.forPix(
                request.paymentId(), request.amount(), REQUESTED_EXPIRATION,
                payer == null ? null : payer.email(), payer == null ? null : payer.firstName());

        return toGatewayResponse(send(() -> restClient.post()
                .uri(ORDERS_PATH)
                .header("Authorization", "Bearer " + accessToken)
                .header("X-Idempotency-Key", request.paymentId())
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .body(MercadoPagoOrderResponse.class)));
    }

    @Override
    public PaymentGatewayStatus fetchPayment(String providerTransactionId) {
        return toGatewayStatus(send(() -> restClient.get()
                .uri(ORDERS_PATH + "/{id}", providerTransactionId)
                .header("Authorization", "Bearer " + accessToken)
                .retrieve()
                .body(MercadoPagoOrderResponse.class)));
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
     * A criação de order PIX online exige payer.email, e o fluxo do restaurante não coleta nem obtém esse dado
     * do cliente. Sem ele o provedor rejeita a criação com a reserva já gravada. Enquanto não houver uma
     * forma legítima de identificar o pagador, o gateway não declara capacidade de criar cobranças.
     */
    @Override
    public boolean canCreateCharges() {
        return false;
    }

    @Override
    public String unavailableReason() {
        return "A criação de PIX exige payer.email e o fluxo de pedido não informa o pagador";
    }

    /**
     * Executa a chamada HTTP traduzindo as falhas para exceções do gateway, sem nunca propagar a causa
     * crua (pode conter detalhes de rede/infra) nem trechos do corpo na mensagem.
     */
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
    private PaymentGatewayStatus toGatewayStatus(MercadoPagoOrderResponse response) {
        if (response == null || isBlank(response.id()) || isBlank(response.externalReference())
                || isBlank(response.totalAmount())) {
            throw invalidResponse("order sem id, external_reference ou total_amount");
        }
        BigDecimal amount;
        try {
            amount = new BigDecimal(response.totalAmount());
        } catch (NumberFormatException ex) {
            throw invalidResponse("total_amount ilegível");
        }
        return new PaymentGatewayStatus(response.id(), response.externalReference(), amount, response.currency(),
                toState(response.status(), response.statusDetail()));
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
     * Mapeamento para o contrato do port: copyPaste recebe o texto (qr_code) e
     * qrCode recebe a imagem (qr_code_base64, opcional). A expiração é a do
     * provider; sem ela (ou ilegível) a resposta é rejeitada, em vez de cair em
     * um relógio local que seria uma segunda fonte de verdade.
     */
    private PaymentGatewayResponse toGatewayResponse(MercadoPagoOrderResponse response) {
        if (response == null || isBlank(response.id())) {
            throw invalidResponse("order sem id");
        }
        MercadoPagoOrderResponse.PaymentItem payment = response.firstPayment()
                .orElseThrow(() -> invalidResponse("order sem transactions.payments[0]"));
        if (isBlank(payment.qrCode())) {
            throw invalidResponse("sem qr_code em transactions.payments[0].payment_method");
        }
        return new PaymentGatewayResponse(
                response.id(),
                isBlank(payment.qrCodeBase64()) ? null : payment.qrCodeBase64(),
                payment.qrCode(),
                parseExpiration(payment.dateOfExpiration()));
    }

    private Instant parseExpiration(String dateOfExpiration) {
        if (isBlank(dateOfExpiration)) {
            throw invalidResponse("sem date_of_expiration em transactions.payments[0]");
        }
        try {
            return OffsetDateTime.parse(dateOfExpiration).toInstant();
        } catch (DateTimeParseException ex) {
            throw invalidResponse("date_of_expiration fora do formato ISO-8601 com offset");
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
