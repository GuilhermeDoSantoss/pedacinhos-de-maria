package com.pedacinhodemaria.shared.exception;

import com.pedacinhodemaria.shared.dto.ApiError;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.List;
import java.util.Map;

/**
 * Centraliza a tradução de exceções para respostas HTTP.
 *
 * Por que isso existe como camada separada em vez de try/catch em cada
 * controller: garante que TODO endpoint da API devolve o mesmo formato de
 * erro (ApiError), inclusive para exceções que ninguém previu (Exception
 * genérica, no fim do arquivo) — sem isso, um erro não tratado vazaria
 * stack trace completo pro cliente, o que é tanto falta de profissionalismo
 * quanto risco de segurança (expõe detalhes internos da implementação a
 * um atacante).
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<ApiError> handleBusinessException(BusinessException ex, HttpServletRequest request) {
        log.warn("Erro de negócio: {}", ex.getMessage());
        ApiError error = ApiError.of(
                ex.getHttpStatus().value(),
                ex.getHttpStatus().getReasonPhrase(),
                ex.getMessage(),
                request.getRequestURI()
        );
        return ResponseEntity.status(ex.getHttpStatus()).body(error);
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiError> handleValidationException(MethodArgumentNotValidException ex,
                                                              HttpServletRequest request) {
        List<Map<String, String>> fieldErrors = ex.getBindingResult().getFieldErrors().stream()
                .map(fe -> Map.of("field", fe.getField(), "message", String.valueOf(fe.getDefaultMessage())))
                .toList();
        ApiError error = ApiError.ofValidation(HttpStatus.BAD_REQUEST.value(), request.getRequestURI(), fieldErrors);
        return ResponseEntity.badRequest().body(error);
    }

    /**
     * NOVO. Corpo sintaticamente válido como JSON, mas com um valor que o
     * Jackson não consegue desserializar para o tipo esperado do DTO —
     * exemplos reais: um "eventType" que não corresponde a nenhuma
     * constante do enum PaymentEventType, ou um "occurredAt" em formato que
     * não é um Instant válido.
     *
     * Sem este handler, esse cenário caía no handleUnexpected() genérico
     * abaixo e virava 500 — o que é objetivamente incorreto aqui: é sempre
     * um erro do formato da requisição (culpa de quem enviou o payload),
     * nunca um problema do nosso lado. A diferença importa na prática para
     * o endpoint de eventos de pagamento (InternalPaymentEventController):
     * a Consumer Lambda reentrega via SQS tanto 5xx quanto 400/404, até a
     * DLQ (ADR-0007). O 400 continua sendo o status correto: descreve um
     * problema do payload, não do servidor, e fica distinguível nos logs
     * (CONSUMER_EVENT_REJECTED) de uma falha transitória.
     *
     * Não logamos o corpo da requisição (pode conter dado de negócio) — só
     * a causa mais específica do Jackson, que descreve o problema de
     * formato sem reproduzir o payload inteiro.
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiError> handleMalformedRequestBody(HttpMessageNotReadableException ex,
                                                                HttpServletRequest request) {
        // Corpo acima do limite da rota detectado durante a leitura em streaming (sem Content-Length
        // ou com Content-Length mentiroso): o Jackson embrulha a IOException; aqui vira 413, não 400.
        if (hasCause(ex, RequestBodyTooLargeException.class)) {
            log.warn("Corpo da requisição acima do limite em {}", request.getRequestURI());
            ApiError tooLarge = ApiError.of(HttpStatus.PAYLOAD_TOO_LARGE.value(),
                    HttpStatus.PAYLOAD_TOO_LARGE.getReasonPhrase(),
                    "Corpo da requisição excede o limite permitido", request.getRequestURI());
            return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE).body(tooLarge);
        }
        // Nunca a mensagem do Jackson: ela ecoa o valor enviado pelo cliente (nome, telefone, observação do pedido).
        // Só o tipo do erro e o caminho dos campos, que vêm do DTO e não do cliente.
        log.warn("Corpo da requisição malformado em {}: erro={} campo={}", request.getRequestURI(),
                ex.getMostSpecificCause().getClass().getSimpleName(), jsonFieldPath(ex));
        ApiError error = ApiError.of(HttpStatus.BAD_REQUEST.value(), HttpStatus.BAD_REQUEST.getReasonPhrase(),
                "Corpo da requisição inválido", request.getRequestURI());
        return ResponseEntity.badRequest().body(error);
    }

    private static String jsonFieldPath(HttpMessageNotReadableException ex) {
        Throwable cause = ex.getCause();
        if (!(cause instanceof com.fasterxml.jackson.databind.JsonMappingException mapping) || mapping.getPath().isEmpty()) {
            return "-";
        }
        StringBuilder path = new StringBuilder();
        for (com.fasterxml.jackson.databind.JsonMappingException.Reference ref : mapping.getPath()) {
            if (ref.getFieldName() != null) {
                if (!path.isEmpty()) {
                    path.append('.');
                }
                path.append(ref.getFieldName());
            } else if (ref.getIndex() >= 0) {
                path.append('[').append(ref.getIndex()).append(']');
            }
        }
        return path.isEmpty() ? "-" : path.toString();
    }

    /**
     * Erros do próprio Spring MVC que NÃO são falha do servidor: método não permitido (405), tipo de
     * conteúdo não suportado (415), Accept incompatível (406), parâmetro obrigatório ausente (400) e
     * rota sem handler/recurso (404). Todas implementam ErrorResponse, que já traz o status correto e
     * os cabeçalhos exigidos pelo protocolo (Allow no 405, Accept no 415) — o handler genérico abaixo
     * as convertia em 500 com stack trace no log.
     *
     * Nenhuma mensagem reflete valores enviados pelo cliente (só nomes de parâmetros definidos pelo
     * servidor), e nada é logado além do tipo da exceção.
     */
    @ExceptionHandler({HttpRequestMethodNotSupportedException.class, HttpMediaTypeNotSupportedException.class,
            HttpMediaTypeNotAcceptableException.class, MissingServletRequestParameterException.class,
            NoResourceFoundException.class, NoHandlerFoundException.class})
    public ResponseEntity<ApiError> handleStandardWebException(Exception ex, HttpServletRequest request) {
        ErrorResponse errorResponse = (ErrorResponse) ex;
        HttpStatus status = HttpStatus.resolve(errorResponse.getStatusCode().value());
        if (status == null) {
            status = HttpStatus.INTERNAL_SERVER_ERROR;
        }
        HttpHeaders headers = new HttpHeaders();
        headers.putAll(errorResponse.getHeaders());
        log.warn("Requisição rejeitada em {}: {} ({})", request.getRequestURI(), status.value(),
                ex.getClass().getSimpleName());

        // Accept incompatível: não há como escrever um corpo JSON que o cliente aceite.
        if (status == HttpStatus.NOT_ACCEPTABLE) {
            return ResponseEntity.status(status).headers(headers).build();
        }
        String message = switch (status) {
            case METHOD_NOT_ALLOWED -> "Método HTTP não permitido para este recurso";
            case UNSUPPORTED_MEDIA_TYPE -> "Tipo de conteúdo não suportado";
            case NOT_FOUND -> "Recurso não encontrado";
            case BAD_REQUEST -> ex instanceof MissingServletRequestParameterException missing
                    ? "Parâmetro obrigatório ausente: " + missing.getParameterName()
                    : "Requisição inválida";
            default -> "Requisição não pôde ser processada";
        };
        ApiError error = ApiError.of(status.value(), status.getReasonPhrase(), message, request.getRequestURI());
        return ResponseEntity.status(status).headers(headers).body(error);
    }

    /**
     * Parâmetro de URL/consulta incompatível com o tipo esperado (ex.: ?status=XYZ para um enum).
     * É erro de quem chamou (400). Só o NOME do parâmetro volta na mensagem, nunca o valor enviado.
     */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiError> handleArgumentTypeMismatch(MethodArgumentTypeMismatchException ex,
                                                               HttpServletRequest request) {
        log.warn("Parâmetro inválido em {}: {}", request.getRequestURI(), ex.getName());
        ApiError error = ApiError.of(HttpStatus.BAD_REQUEST.value(), HttpStatus.BAD_REQUEST.getReasonPhrase(),
                "Valor inválido para o parâmetro '" + ex.getName() + "'", request.getRequestURI());
        return ResponseEntity.badRequest().body(error);
    }

    @ExceptionHandler({AuthenticationException.class, BadCredentialsException.class})
    public ResponseEntity<ApiError> handleAuthException(Exception ex, HttpServletRequest request) {
        // Mensagem genérica de propósito: não revela se o erro foi email inexistente
        // ou senha errada, o que evitaria enumeração de contas válidas por tentativa e erro.
        ApiError error = ApiError.of(HttpStatus.UNAUTHORIZED.value(), "Unauthorized",
                "Credenciais inválidas", request.getRequestURI());
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(error);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiError> handleUnexpected(Exception ex, HttpServletRequest request) {
        log.error("Erro não tratado em {}", request.getRequestURI(), ex);
        ApiError error = ApiError.of(HttpStatus.INTERNAL_SERVER_ERROR.value(), "Internal Server Error",
                "Ocorreu um erro inesperado. Tente novamente em instantes.", request.getRequestURI());
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(error);
    }

    private static boolean hasCause(Throwable throwable, Class<? extends Throwable> type) {
        Throwable current = throwable;
        for (int depth = 0; current != null && depth < 16; depth++) {
            if (type.isInstance(current)) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }
}
