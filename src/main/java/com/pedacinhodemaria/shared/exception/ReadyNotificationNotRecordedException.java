package com.pedacinhodemaria.shared.exception;

import org.springframework.http.HttpStatus;

/**
 * O WhatsApp aceitou a mensagem, mas o resultado não pôde ser gravado. Não é sucesso silencioso:
 * a inconsistência é reportada. O registro permanece como "em envio" e bloqueia novos envios
 * automáticos; qualquer reenvio posterior exige confirmação explícita.
 */
public class ReadyNotificationNotRecordedException extends BusinessException {

    public ReadyNotificationNotRecordedException(String orderCode) {
        super("A mensagem do pedido " + orderCode + " foi aceita pelo WhatsApp, mas o registro do envio falhou. "
                + "Não reenvie sem conferir com o cliente e avise a equipe técnica.");
    }

    @Override
    public HttpStatus getHttpStatus() {
        return HttpStatus.INTERNAL_SERVER_ERROR;
    }
}
