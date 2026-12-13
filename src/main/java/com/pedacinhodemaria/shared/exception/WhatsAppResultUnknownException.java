package com.pedacinhodemaria.shared.exception;

import org.springframework.http.HttpStatus;

/**
 * Não foi possível confirmar se a API do WhatsApp aceitou a mensagem (timeout, falha de rede,
 * erro 5xx ou resposta ilegível). A mensagem pode ter sido enviada: não há nova tentativa
 * automática, para não duplicar o aviso. 504 em timeout, 502 nos demais casos.
 */
public class WhatsAppResultUnknownException extends BusinessException {

    private final String reason;
    private final boolean timeout;

    public WhatsAppResultUnknownException(String reason, boolean timeout) {
        super("Não foi possível confirmar o envio da mensagem. Ela pode ter sido enviada; "
                + "confira com o cliente antes de tentar novamente.");
        this.reason = reason;
        this.timeout = timeout;
    }

    public String getReason() {
        return reason;
    }

    @Override
    public HttpStatus getHttpStatus() {
        return timeout ? HttpStatus.GATEWAY_TIMEOUT : HttpStatus.BAD_GATEWAY;
    }
}
