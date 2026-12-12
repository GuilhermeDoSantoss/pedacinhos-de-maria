package com.pedacinhodemaria.shared.exception;

import org.springframework.http.HttpStatus;

/** O envio por WhatsApp está desativado neste ambiente (app.whatsapp.enabled diferente de true). */
public class WhatsAppDisabledException extends BusinessException {

    public WhatsAppDisabledException() {
        super("O envio de avisos por WhatsApp está desativado neste ambiente.");
    }

    @Override
    public HttpStatus getHttpStatus() {
        return HttpStatus.SERVICE_UNAVAILABLE;
    }
}
