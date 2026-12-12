package com.pedacinhodemaria.shared.exception;

import org.springframework.http.HttpStatus;

/**
 * Lançada quando uma cobrança extra no provedor NÃO pôde ser gravada de forma durável depois de repetidas
 * tentativas. Nunca é engolida: o chamador falha em vez de seguir como se nada existisse. O estado já gravado
 * continua fechando o caminho a uma nova cobrança (ver Payment.needsHumanReview) e o identificador da cobrança
 * fica no log PAYMENT_ORPHAN_EVIDENCE_UNPERSISTED para reconstrução manual. Mensagem genérica: o cliente não
 * recebe identificadores internos.
 */
public class PaymentEvidencePersistenceException extends BusinessException {

    public PaymentEvidencePersistenceException() {
        super("Não foi possível concluir a verificação do seu pagamento agora. Tente novamente em instantes.");
    }

    @Override
    public HttpStatus getHttpStatus() {
        return HttpStatus.SERVICE_UNAVAILABLE;
    }
}
