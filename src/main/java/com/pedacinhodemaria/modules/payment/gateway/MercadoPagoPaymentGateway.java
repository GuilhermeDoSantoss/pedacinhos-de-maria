package com.pedacinhodemaria.modules.payment.gateway;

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

import java.time.Duration;
import java.time.Instant;

/**
 * Adapter real de PaymentGateway para o Mercado Pago (Orders API).
 *
 * ATIVADO SOMENTE quando app.payment.provider=mercadopago (ver
 * @ConditionalOnProperty abaixo e FakePaymentGateway, que é o padrão
 * enquanto essa propriedade não for setada). Enquanto o bean não é criado,
 * nenhum @Value deste construtor é sequer avaliado — é isso que garante
 * que o projeto sobe normalmente sem Access Token nenhum configurado.
 *
 * NENHUMA chamada real foi feita contra a API do Mercado Pago até agora: o
 * mapeamento segue a documentação oficial, não uma resposta capturada em
 * sandbox (ver MercadoPagoSandboxSmokeIT).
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
public class MercadoPagoPaymentGateway implements PaymentGateway {

    private static final String ORDERS_PATH = "/v1/orders";

    /**
     * 24h — mesmo padrão default documentado pelo Mercado Pago para PIX.
     * Controlado por nós: a documentação não mostra campo de expiração na
     * resposta, então expiresAt é calculado a partir disto.
     */
    private static final Duration DEFAULT_EXPIRATION = Duration.ofDays(1);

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
                request.paymentId(), request.amount(), DEFAULT_EXPIRATION,
                payer == null ? null : payer.email(), payer == null ? null : payer.firstName());

        try {
            MercadoPagoOrderResponse response = restClient.post()
                    .uri(ORDERS_PATH)
                    .header("Authorization", "Bearer " + accessToken)
                    .header("X-Idempotency-Key", request.paymentId())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(MercadoPagoOrderResponse.class);

            return toGatewayResponse(response);
        } catch (RestClientResponseException ex) {
            throw translateHttpError(ex);
        } catch (ResourceAccessException ex) {
            // timeout, conexão recusada, DNS — nunca propaga a causa crua
            // (pode conter detalhes de rede/infra) na mensagem da exceção.
            log.warn("MERCADOPAGO_GATEWAY_UNAVAILABLE reason={}", ex.getClass().getSimpleName());
            throw new PaymentGatewayUnavailableException("Mercado Pago indisponível no momento");
        } catch (RestClientException ex) {
            // 2xx com corpo que não pôde ser lido (ex.: não-JSON). Sem a causa
            // na mensagem, que poderia reproduzir trechos do corpo.
            throw invalidResponse("corpo ilegível");
        }
    }

    @Override
    public String providerName() {
        return "MERCADOPAGO";
    }

    private PaymentGatewayResponse toGatewayResponse(MercadoPagoOrderResponse response) {
        if (response == null || isBlank(response.id())) {
            throw invalidResponse("order sem id");
        }
        String qrCode = response.firstPayment().map(MercadoPagoOrderResponse.PaymentItem::qrCode).orElse(null);
        if (isBlank(qrCode)) {
            throw invalidResponse("sem qr_code em transactions.payments[0].payment_method");
        }
        return new PaymentGatewayResponse(response.id(), qrCode, qrCode, Instant.now().plus(DEFAULT_EXPIRATION));
    }

    private PaymentGatewayInvalidResponseException invalidResponse(String reason) {
        log.error("MERCADOPAGO_GATEWAY_INVALID_RESPONSE reason={}", reason);
        return new PaymentGatewayInvalidResponseException("Resposta inesperada do Mercado Pago");
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    /**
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
        if (status.is4xxClientError()) {
            log.warn("MERCADOPAGO_GATEWAY_REQUEST_REJECTED status={}", status.value());
            return new PaymentGatewayValidationException("Mercado Pago rejeitou a requisição");
        }
        log.warn("MERCADOPAGO_GATEWAY_SERVER_ERROR status={}", status.value());
        return new PaymentGatewayUnavailableException("Mercado Pago indisponível no momento");
    }
}