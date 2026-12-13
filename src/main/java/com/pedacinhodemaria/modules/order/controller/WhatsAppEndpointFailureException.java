package com.pedacinhodemaria.modules.order.controller;

import com.pedacinhodemaria.modules.order.service.WhatsAppLogFields;
import com.pedacinhodemaria.shared.exception.BusinessException;
import org.springframework.beans.TypeMismatchException;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.ErrorResponse;

import java.util.regex.Pattern;

/**
 * Falha de infraestrutura num endpoint do WhatsApp, já reduzida a campos seguros para log. Tratada por
 * WhatsAppErrorResponses com a mesma resposta 500 genérica do handler global.
 *
 * Não guarda a exceção original (nem como causa, nem como suprimida) e não tem stack trace: a mensagem e a cadeia de
 * causas de uma falha de banco ou de rede podem conter telefone, chave de busca, host ou payload, e nada disso pode
 * chegar a um logger por este caminho. O diagnóstico usa o endpoint e o tipo do erro com o ponto do projeto onde ele
 * passou (WhatsAppLogFields.errorType), além dos logs do próprio fluxo.
 *
 * Só é criada a partir de uma falha (of/translate): o tipo do erro é sempre extraído por WhatsAppLogFields.errorType,
 * nunca recebido como texto, para que nenhum chamador consiga pôr dado sensível no log por aqui.
 */
public final class WhatsAppEndpointFailureException extends RuntimeException {

    static final String MESSAGE = "Falha em endpoint do WhatsApp";
    static final String UNKNOWN_ENDPOINT = "UNKNOWN";
    private static final Pattern ENDPOINT = Pattern.compile("[A-Z][A-Z_]{0,31}");

    private final String endpoint;
    private final String errorType;

    private WhatsAppEndpointFailureException(String endpoint, Throwable failure) {
        super(MESSAGE, null, false, false);
        this.endpoint = endpoint != null && ENDPOINT.matcher(endpoint).matches() ? endpoint : UNKNOWN_ENDPOINT;
        this.errorType = WhatsAppLogFields.errorType(failure);
    }

    /**
     * Reduz a falha ao tipo e ao ponto do projeto e a descarta: a instância criada não a referencia.
     *
     * @param endpoint nome fixo do endpoint (por exemplo READY_MESSAGE); fora do formato vira UNKNOWN
     */
    public static WhatsAppEndpointFailureException of(String endpoint, Throwable failure) {
        return new WhatsAppEndpointFailureException(endpoint, failure);
    }

    /**
     * Regra dos endpoints do WhatsApp para uma RuntimeException vinda do use case. Devolve a MESMA instância quando a
     * exceção já tem contrato HTTP deliberado: negócio, segurança, ErrorResponse (inclui ResponseStatusException),
     * corpo ou parâmetro inválido, ou já é esta exceção. Qualquer outra é falha de infraestrutura sem tradução e vira
     * esta exceção, sem a original.
     */
    static RuntimeException translate(String endpoint, RuntimeException failure) {
        if (failure instanceof BusinessException
                || failure instanceof AccessDeniedException
                || failure instanceof AuthenticationException
                || failure instanceof ErrorResponse
                || failure instanceof HttpMessageNotReadableException
                || failure instanceof TypeMismatchException
                || failure instanceof WhatsAppEndpointFailureException) {
            return failure;
        }
        return of(endpoint, failure);
    }

    public String endpoint() {
        return endpoint;
    }

    public String errorType() {
        return errorType;
    }
}
