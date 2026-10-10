package com.pedacinhodemaria.modules.payment.gateway;

import com.pedacinhodemaria.modules.payment.gateway.mercadopago.MercadoPagoOrderRequest;
import com.pedacinhodemaria.modules.payment.gateway.mercadopago.MercadoPagoOrderResponse;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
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
 * NENHUMA chamada real foi feita nem testada contra a API do Mercado Pago
 * até agora — o mapeamento de request/response é construído a partir da
 * documentação oficial pesquisada no discovery, nunca de uma resposta real
 * capturada em sandbox. Os pontos de menor confiança estão marcados
 * explicitamente em MercadoPagoOrderResponse. CreatePaymentUseCase já
 * consome este gateway em produção quando app.payment.provider=mercadopago
 * está ativo — "ainda não chamado de verdade" descreve a falta de
 * credencial/validação em sandbox, não falta de integração no código.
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
     * Controlado por nós (não lido de nenhum campo de resposta) — ver
     * javadoc de MercadoPagoOrderResponse sobre por que expiresAt é
     * calculado a partir disto, não de um campo da resposta.
     */
    private static final Duration DEFAULT_EXPIRATION = Duration.ofDays(1);

    private final RestClient restClient;
    private final String accessToken;
    private final String payerEmail;
    private final String payerFirstName;

    /** Sem payer configurado: usado pelos testes de componente que não exercitam esse campo. */
    public MercadoPagoPaymentGateway(RestClient.Builder restClientBuilder, String baseUrl, String accessToken) {
        this(restClientBuilder, baseUrl, accessToken, null, null);
    }

    /**
     * Construtor usado pelo Spring. payerFirstName só existe para dirigir os
     * cenários de teste do sandbox (valor "APRO") — deve ficar vazio fora dele.
     */
    @Autowired
    public MercadoPagoPaymentGateway(RestClient.Builder restClientBuilder,
                                      @Value("${app.mercadopago.base-url}") String baseUrl,
                                      @Value("${app.mercadopago.access-token}") String accessToken,
                                      @Value("${app.mercadopago.payer-email:}") String payerEmail,
                                      @Value("${app.mercadopago.payer-first-name:}") String payerFirstName) {
        this.restClient = restClientBuilder.baseUrl(baseUrl).build();
        this.accessToken = accessToken;
        this.payerEmail = payerEmail;
        this.payerFirstName = payerFirstName;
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
        if (payerEmail == null || payerEmail.isBlank()) {
            log.warn("MERCADOPAGO_GATEWAY_WITHOUT_PAYER_EMAIL — app.mercadopago.payer-email está vazio; "
                    + "a API exige payer.email e rejeitará a criação da order.");
        }
    }

    @Override
    public PaymentGatewayResponse createPayment(PaymentGatewayRequest request) {
        MercadoPagoOrderRequest body = MercadoPagoOrderRequest.forPix(
                request.paymentId(), request.amount(), DEFAULT_EXPIRATION, payerEmail, payerFirstName);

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
        }
    }

    @Override
    public String providerName() {
        return "MERCADOPAGO";
    }

    private PaymentGatewayResponse toGatewayResponse(MercadoPagoOrderResponse response) {
        var payment = response.firstPayment();
        return new PaymentGatewayResponse(
                response.id(),
                payment.qrCode(),
                payment.qrCode(),
                Instant.now().plus(DEFAULT_EXPIRATION)
        );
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
