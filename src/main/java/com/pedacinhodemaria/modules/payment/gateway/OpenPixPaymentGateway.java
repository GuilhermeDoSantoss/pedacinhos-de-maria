package com.pedacinhodemaria.modules.payment.gateway;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import com.pedacinhodemaria.modules.payment.domain.PaymentEventType;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Adapter de PaymentGateway para a OpenPix/Woovi: cobrança PIX cujo código Copia e Cola (brCode) é mostrado no
 * próprio site, sem redirecionamento e sem nenhum dado do comprador (customer é opcional na API e nunca é enviado).
 *
 * ATIVADO SOMENTE com app.payment.provider=openpix. Endereço e credencial vêm de app.openpix.base-url e
 * app.openpix.app-id (variáveis de ambiente APP_OPENPIX_BASE_URL e APP_OPENPIX_APP_ID), sem valor padrão: sem
 * eles, ou com endereço fora de https, o gateway sobe fechado e nenhuma chamada é feita.
 *
 * <p>Contrato usado (documentação pública):
 * <ul>
 *   <li>POST /api/v1/charge?return_existing=true com correlationID (o paymentId), value em centavos e expiresIn
 *       de 300 s, o mínimo aceito, igual ao prazo do cliente. return_existing torna a criação idempotente: a
 *       mesma referência devolve a cobrança que já existe em vez de criar outra.</li>
 *   <li>GET /api/v1/charge/{correlationID}: status ACTIVE (pendente), COMPLETED (paga) ou EXPIRED.</li>
 *   <li>DELETE /api/v1/charge/{correlationID}: pedido de cancelamento.</li>
 * </ul>
 *
 * <p>A referência da cobrança no provedor (providerTransactionId) é o próprio correlationID, isto é, o paymentId:
 * é o único identificador com consulta documentada, e é o que permite reencontrar a cobrança depois de um timeout
 * na criação. Toda resposta é conferida contra ele.
 *
 * <p>A API não informa moeda: o PIX só liquida em reais, então o estado devolvido declara BRL. O valor conferido é
 * sempre o valor original da cobrança (charge.value), nunca um valor líquido de tarifas.
 *
 * <p>DEPENDE DE SANDBOX (não documentado; tratado pelo lado seguro até a homologação): se return_existing devolve
 * cobrança vencida ou paga (aqui vira conflito, nunca um código para o cliente); o que a consulta devolve depois
 * de um DELETE e se o código de uma cobrança apagada ainda pode ser pago (aqui o estado fica desconhecido e a
 * cobrança continua sendo tratada como pagável); e status além dos três documentados (tratados como pendente).
 */
@Component
@ConditionalOnProperty(name = "app.payment.provider", havingValue = "openpix")
@Slf4j
public class OpenPixPaymentGateway implements PaymentGateway, ChargeCreationReadiness {

    private static final String CHARGE_PATH = "/api/v1/charge";
    /** Mínimo aceito pela API ("minimum is 5 minutes") e igual ao prazo mostrado ao cliente. */
    private static final int EXPIRES_IN_SECONDS = 300;
    private static final String CURRENCY = "BRL";
    private static final String STATUS_ACTIVE = "ACTIVE";
    private static final String STATUS_COMPLETED = "COMPLETED";
    private static final String STATUS_EXPIRED = "EXPIRED";
    /** Todo BR Code começa pelo indicador de formato do padrão EMV ("000201"). */
    private static final String BR_CODE_PREFIX = "000201";
    private static final int BR_CODE_MIN_LENGTH = 40;
    private static final int BR_CODE_MAX_LENGTH = 1024;
    private static final Set<String> LOOPBACK_HOSTS = Set.of("127.0.0.1", "localhost", "[::1]");

    private final RestClient restClient;
    private final String appId;
    private final boolean validBaseUrl;

    @Autowired
    public OpenPixPaymentGateway(RestClient.Builder restClientBuilder,
                                 @Value("${app.openpix.base-url:}") String baseUrl,
                                 @Value("${app.openpix.app-id:}") String appId,
                                 @Value("${app.openpix.connect-timeout-ms:5000}") long connectTimeoutMs,
                                 @Value("${app.openpix.read-timeout-ms:10000}") long readTimeoutMs) {
        this(restClientBuilder, baseUrl, appId, requestFactory(connectTimeoutMs, readTimeoutMs));
    }

    /** Para testes com MockRestServiceServer: mantém a fábrica de requisições que o builder já tem. */
    public OpenPixPaymentGateway(RestClient.Builder restClientBuilder, String baseUrl, String appId) {
        this(restClientBuilder, baseUrl, appId, null);
    }

    private OpenPixPaymentGateway(RestClient.Builder restClientBuilder, String baseUrl, String appId,
                                  ClientHttpRequestFactory requestFactory) {
        String url = baseUrl == null ? "" : baseUrl.strip();
        this.validBaseUrl = isAcceptableBaseUrl(url);
        this.appId = appId == null ? "" : appId.strip();
        if (requestFactory != null) {
            restClientBuilder.requestFactory(requestFactory);
        }
        this.restClient = validBaseUrl ? restClientBuilder.baseUrl(url).build() : null;
    }

    /** Sem timeouts explícitos, um provedor travado prenderia a thread e a posse da reserva. */
    private static ClientHttpRequestFactory requestFactory(long connectTimeoutMs, long readTimeoutMs) {
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofMillis(connectTimeoutMs)).build());
        factory.setReadTimeout(Duration.ofMillis(readTimeoutMs));
        return factory;
    }

    @PostConstruct
    void logActivation() {
        String problem = unavailableReason();
        if (problem == null) {
            log.info("OPENPIX_GATEWAY_ACTIVE — chamadas à OpenPix estão habilitadas.");
        } else {
            log.warn("OPENPIX_GATEWAY_NOT_READY reason={}", problem);
        }
    }

    @Override
    public PaymentGatewayResponse createPayment(PaymentGatewayRequest request) {
        ensureConfigured();
        String reference = requireReference(request == null ? null : request.paymentId());
        long cents = toCents(request.amount());

        ChargeEnvelope envelope = send(() -> restClient.post()
                .uri(CHARGE_PATH + "?return_existing=true")
                .header("Authorization", appId)
                .contentType(MediaType.APPLICATION_JSON)
                .body(new ChargeRequest(reference, cents, EXPIRES_IN_SECONDS))
                .retrieve()
                .body(ChargeEnvelope.class));

        Charge charge = verifiedCharge(envelope, reference);
        if (centsOf(charge) != cents) {
            throw invalidResponse("valor diferente do solicitado");
        }
        if (!STATUS_ACTIVE.equals(charge.status())) {
            // return_existing devolveu uma cobrança que não é nova: ela existe e pode até estar paga.
            log.warn("OPENPIX_GATEWAY_EXISTING_CHARGE_NOT_ACTIVE");
            throw new PaymentGatewayConflictException("Já existe na OpenPix uma cobrança encerrada para este pagamento");
        }
        if (!isUsableBrCode(charge.brCode())) {
            throw invalidResponse("brCode ausente ou inválido");
        }
        return new PaymentGatewayResponse(charge.correlationId(), null, charge.brCode(), expiration(charge));
    }

    @Override
    public PaymentGatewayStatus fetchPayment(String providerTransactionId) {
        ensureConfigured();
        return toStatus(fetchCharge(requireReference(providerTransactionId)));
    }

    /**
     * Consulta, pede o cancelamento só de cobrança ainda ativa e consulta de novo: o estado devolvido é sempre o
     * da consulta, nunca o "OK" do DELETE. Cobrança já paga ou vencida não é apagada (o registro no provedor é
     * preservado). Se o DELETE for recusado (400/404/409), a consulta seguinte diz o estado real; qualquer outra
     * falha propaga. Se a cobrança sumir da consulta depois do DELETE, o estado é desconhecido: lança exceção e
     * a cobrança continua sendo tratada como pagável.
     */
    @Override
    public PaymentGatewayStatus cancelPayment(String providerTransactionId) {
        ensureConfigured();
        String reference = requireReference(providerTransactionId);
        Charge current = fetchCharge(reference);
        if (!STATUS_ACTIVE.equals(current.status())) {
            return toStatus(current);
        }
        try {
            send(() -> restClient.delete()
                    .uri(CHARGE_PATH + "/{id}", reference)
                    .header("Authorization", appId)
                    .retrieve()
                    .toBodilessEntity());
        } catch (PaymentGatewayValidationException | PaymentGatewayConflictException ex) {
            log.info("OPENPIX_CANCEL_NOT_APPLICABLE — consultando o estado real da cobrança");
        }
        try {
            return toStatus(fetchCharge(reference));
        } catch (PaymentGatewayValidationException ex) {
            log.error("OPENPIX_CANCEL_STATE_UNKNOWN — a cobrança não foi encontrada depois do pedido de cancelamento");
            throw new PaymentGatewayUnavailableException("Estado da cobrança desconhecido após o cancelamento");
        }
    }

    @Override
    public String providerName() {
        return "OPENPIX";
    }

    @Override
    public boolean canCreateCharges() {
        return unavailableReason() == null;
    }

    @Override
    public String unavailableReason() {
        if (!validBaseUrl) {
            return "Endereço da OpenPix (app.openpix.base-url) ausente ou fora de https";
        }
        if (appId.isEmpty()) {
            return "AppID da OpenPix (app.openpix.app-id) não configurado";
        }
        return null;
    }

    /** Nenhuma chamada sai sem endereço https e sem credencial. */
    private void ensureConfigured() {
        if (!validBaseUrl) {
            throw new PaymentGatewayUnavailableException("OpenPix não configurada");
        }
        if (appId.isEmpty()) {
            throw new PaymentGatewayAuthenticationException("Credencial da OpenPix não configurada");
        }
    }

    /** https sempre; http só para a própria máquina (provedor simulado em teste local). */
    private static boolean isAcceptableBaseUrl(String url) {
        if (url.isEmpty()) {
            return false;
        }
        try {
            URI uri = URI.create(url);
            String host = uri.getHost();
            if (host == null || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null) {
                return false;
            }
            return "https".equalsIgnoreCase(uri.getScheme())
                    || ("http".equalsIgnoreCase(uri.getScheme()) && LOOPBACK_HOSTS.contains(host.toLowerCase()));
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private static String requireReference(String reference) {
        if (reference == null || reference.isBlank()) {
            throw new PaymentGatewayValidationException("Referência da cobrança ausente");
        }
        return reference;
    }

    /** Reais para centavos, sem ponto flutuante: só um número positivo e exato de centavos é enviado. */
    private static long toCents(BigDecimal amount) {
        if (amount == null || amount.signum() <= 0) {
            throw new PaymentGatewayValidationException("Valor da cobrança inválido");
        }
        try {
            return amount.movePointRight(2).longValueExact();
        } catch (ArithmeticException ex) {
            throw new PaymentGatewayValidationException("Valor da cobrança inválido");
        }
    }

    private Charge fetchCharge(String reference) {
        return verifiedCharge(send(() -> restClient.get()
                .uri(CHARGE_PATH + "/{id}", reference)
                .header("Authorization", appId)
                .retrieve()
                .body(ChargeEnvelope.class)), reference);
    }

    /** A cobrança devolvida precisa ser a pedida e trazer status e um valor positivo em centavos inteiros. */
    private Charge verifiedCharge(ChargeEnvelope envelope, String reference) {
        Charge charge = envelope == null ? null : envelope.charge();
        if (charge == null) {
            throw invalidResponse("resposta sem cobrança");
        }
        if (!reference.equals(charge.correlationId())) {
            throw invalidResponse("correlationID diferente do solicitado");
        }
        if (charge.status() == null || charge.status().isBlank()) {
            throw invalidResponse("cobrança sem status");
        }
        centsOf(charge);
        return charge;
    }

    private long centsOf(Charge charge) {
        try {
            long cents = charge.value().longValueExact();
            if (cents > 0) {
                return cents;
            }
        } catch (ArithmeticException | NullPointerException ex) {
            // cai na rejeição abaixo
        }
        throw invalidResponse("valor ausente ou fora de centavos inteiros positivos");
    }

    private PaymentGatewayStatus toStatus(Charge charge) {
        return new PaymentGatewayStatus(charge.correlationId(), charge.correlationId(),
                BigDecimal.valueOf(centsOf(charge), 2), CURRENCY, toState(charge.status()));
    }

    private static PaymentEventType toState(String status) {
        return switch (status) {
            case STATUS_COMPLETED -> PaymentEventType.PAYMENT_APPROVED;
            case STATUS_EXPIRED -> PaymentEventType.PAYMENT_EXPIRED;
            case STATUS_ACTIVE -> PaymentEventType.PROVIDER_ACCEPTED;
            default -> {
                // Status fora da documentação não prova pagamento nem encerramento: a cobrança segue pendente.
                log.warn("OPENPIX_GATEWAY_UNKNOWN_STATUS — tratado como pendente");
                yield PaymentEventType.PROVIDER_ACCEPTED;
            }
        };
    }

    private static boolean isUsableBrCode(String brCode) {
        return brCode != null
                && brCode.length() >= BR_CODE_MIN_LENGTH && brCode.length() <= BR_CODE_MAX_LENGTH
                && brCode.startsWith(BR_CODE_PREFIX)
                && brCode.chars().noneMatch(Character::isISOControl);
    }

    /** A validade vem do provedor; sem ela, ou ilegível, a resposta é rejeitada em vez de cair no relógio local. */
    private Instant expiration(Charge charge) {
        if (charge.expiresDate() == null || charge.expiresDate().isBlank()) {
            throw invalidResponse("sem expiresDate");
        }
        try {
            return OffsetDateTime.parse(charge.expiresDate()).toInstant();
        } catch (DateTimeParseException ex) {
            throw invalidResponse("expiresDate fora do formato ISO-8601");
        }
    }

    private <T> T send(Supplier<T> call) {
        try {
            return call.get();
        } catch (RestClientResponseException ex) {
            throw translateHttpError(ex.getStatusCode());
        } catch (ResourceAccessException ex) {
            // timeout, conexão recusada, DNS: o provedor pode ter processado a requisição
            log.warn("OPENPIX_GATEWAY_UNAVAILABLE reason={}", ex.getClass().getSimpleName());
            throw new PaymentGatewayUnavailableException("OpenPix indisponível no momento");
        } catch (RestClientException ex) {
            // 2xx com corpo que não pôde ser lido
            throw invalidResponse("corpo ilegível");
        }
    }

    /**
     * Mesma classificação dos demais adapters: 401/403 credencial; 409 conflito; 429 limite; 400/404/422 rejeição
     * da requisição (que não prova que a cobrança não existe); qualquer outro 4xx e todo 5xx são resultado
     * ambíguo. O corpo da resposta e a credencial nunca entram em exceção ou log.
     */
    private static PaymentGatewayException translateHttpError(HttpStatusCode status) {
        int code = status.value();
        if (code == 401 || code == 403) {
            log.error("OPENPIX_GATEWAY_AUTH_FAILURE status={}", code);
            return new PaymentGatewayAuthenticationException("Falha de autenticação com a OpenPix");
        }
        if (code == 409) {
            log.warn("OPENPIX_GATEWAY_CONFLICT");
            return new PaymentGatewayConflictException("Conflito com a OpenPix");
        }
        if (code == 429) {
            log.warn("OPENPIX_GATEWAY_RATE_LIMITED");
            return new PaymentGatewayRateLimitException("Limite de requisições da OpenPix atingido");
        }
        if (code == 400 || code == 404 || code == 422) {
            log.warn("OPENPIX_GATEWAY_REQUEST_REJECTED status={}", code);
            return new PaymentGatewayValidationException("A OpenPix rejeitou a requisição");
        }
        log.warn("OPENPIX_GATEWAY_RESULT_UNKNOWN status={}", code);
        return new PaymentGatewayUnavailableException("OpenPix indisponível no momento");
    }

    private static PaymentGatewayInvalidResponseException invalidResponse(String reason) {
        log.error("OPENPIX_GATEWAY_INVALID_RESPONSE reason={}", reason);
        return new PaymentGatewayInvalidResponseException("Resposta inesperada da OpenPix");
    }

    @JsonPropertyOrder({"correlationID", "value", "expiresIn"})
    record ChargeRequest(@JsonProperty("correlationID") String correlationId, long value, int expiresIn) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record ChargeEnvelope(Charge charge) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Charge(String status, BigDecimal value, @JsonProperty("correlationID") String correlationId,
                  String brCode, String expiresDate) {
    }
}
