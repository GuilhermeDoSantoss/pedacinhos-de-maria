package com.pedacinhodemaria.modules.order.controller;

import com.pedacinhodemaria.modules.order.service.WhatsAppLogFields;
import com.pedacinhodemaria.shared.dto.ApiError;
import com.pedacinhodemaria.shared.exception.BusinessException;
import com.pedacinhodemaria.shared.exception.OrderNotReadyForNotificationException;
import com.pedacinhodemaria.shared.exception.PhoneNumberNotAvailableException;
import com.pedacinhodemaria.shared.exception.ReadyNotificationConfirmationRequiredException;
import com.pedacinhodemaria.shared.exception.ReadyNotificationConflictException;
import com.pedacinhodemaria.shared.exception.ReadyNotificationNotRecordedException;
import com.pedacinhodemaria.shared.exception.WhatsAppConsentRequiredException;
import com.pedacinhodemaria.shared.exception.WhatsAppConsentRevokedException;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.HandlerMapping;

import java.util.Map;

/**
 * Respostas de erro dos endpoints do WhatsApp com log seguro. A resposta é a MESMA que o GlobalExceptionHandler daria
 * (status, error, message e path); só o log muda: sem a mensagem da exceção (que traz o código completo do pedido),
 * sem a URI (idem) e sem exceção anexada.
 *
 * Isolamento, nas duas dimensões:
 *  - controllers: só OrderController e WhatsAppConsentController (assignableTypes);
 *  - exceções: só os sete tipos de negócio exclusivos do envio e da revogação pelo WhatsApp, cuja mensagem contém o
 *    código do pedido, e a WhatsAppEndpointFailureException. Não há handler genérico: o Spring só escolhe este advice
 *    quando ele tem um método para a exceção; qualquer outra (OrderNotFoundException, validação, falhas sem tradução,
 *    os demais endpoints e controllers) continua no GlobalExceptionHandler, exatamente como antes.
 * A ordem fica um passo à frente do global (que não declara @Order), e não na precedência máxima.
 */
@RestControllerAdvice(assignableTypes = {OrderController.class, WhatsAppConsentController.class})
@Order(Ordered.LOWEST_PRECEDENCE - 1)
public class WhatsAppErrorResponses {

    private static final Logger log = LoggerFactory.getLogger(WhatsAppErrorResponses.class);

    /** Igual ao do GlobalExceptionHandler.handleUnexpected. */
    static final String GENERIC_ERROR = "Internal Server Error";
    static final String GENERIC_MESSAGE = "Ocorreu um erro inesperado. Tente novamente em instantes.";

    @ExceptionHandler({OrderNotReadyForNotificationException.class, ReadyNotificationConflictException.class,
            ReadyNotificationConfirmationRequiredException.class, ReadyNotificationNotRecordedException.class,
            WhatsAppConsentRequiredException.class, WhatsAppConsentRevokedException.class,
            PhoneNumberNotAvailableException.class})
    public ResponseEntity<ApiError> handleBusiness(BusinessException ex, HttpServletRequest request) {
        HttpStatus status = ex.getHttpStatus();
        log.warn("WHATSAPP_HTTP_ERROR route={} order={} status={} type={}", route(request), order(request), status.value(),
                ex.getClass().getSimpleName());
        ApiError error = ApiError.of(status.value(), status.getReasonPhrase(), ex.getMessage(), request.getRequestURI());
        return ResponseEntity.status(status).body(error);
    }

    @ExceptionHandler(WhatsAppEndpointFailureException.class)
    public ResponseEntity<ApiError> handleFailure(WhatsAppEndpointFailureException ex, HttpServletRequest request) {
        log.error("WHATSAPP_HTTP_FAILURE route={} order={} status=500 endpoint={} errorType={}", route(request),
                order(request), ex.endpoint(), ex.errorType());
        ApiError error = ApiError.of(HttpStatus.INTERNAL_SERVER_ERROR.value(), GENERIC_ERROR, GENERIC_MESSAGE,
                request.getRequestURI());
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(error);
    }

    /** Padrão da rota definido no servidor (por exemplo /api/v1/orders/{orderCode}/whatsapp-opt-out), sem valores. */
    private static String route(HttpServletRequest request) {
        Object pattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        return pattern instanceof String value ? WhatsAppLogFields.safe(value) : WhatsAppLogFields.ABSENT;
    }

    private static String order(HttpServletRequest request) {
        Object variables = request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
        if (variables instanceof Map<?, ?> map && map.get("orderCode") instanceof String code) {
            return WhatsAppLogFields.order(code);
        }
        return WhatsAppLogFields.ABSENT;
    }
}
