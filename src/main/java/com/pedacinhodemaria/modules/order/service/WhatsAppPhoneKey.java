package com.pedacinhodemaria.modules.order.service;

/**
 * Chave estável para reconhecer o mesmo telefone brasileiro vindo de fontes diferentes: o número gravado no
 * pedido (DDD + número, 10 ou 11 dígitos) e o identificador que a Meta devolve no webhook (código do país + DDD +
 * número, que para celulares antigos pode vir sem o nono dígito). A chave é DDD + os 8 últimos dígitos, que não
 * muda com o nono dígito nem com o código do país.
 *
 * Números de outros países não geram chave: o restaurante só avisa telefones brasileiros.
 */
public final class WhatsAppPhoneKey {

    private WhatsAppPhoneKey() {
    }

    /** @param nationalDigits DDD + número, só dígitos (10 ou 11), como gravado no pedido */
    public static String fromNational(String nationalDigits) {
        String digits = digitsOnly(nationalDigits);
        if (digits.length() != 10 && digits.length() != 11) {
            return null;
        }
        return digits.substring(0, 2) + digits.substring(digits.length() - 8);
    }

    /** @param waId identificador do remetente no webhook da Meta (ex.: 5521999998888 ou 552199998888) */
    public static String fromWaId(String waId) {
        String digits = digitsOnly(waId);
        if ((digits.length() == 12 || digits.length() == 13) && digits.startsWith("55")) {
            return fromNational(digits.substring(2));
        }
        return null;
    }

    private static String digitsOnly(String value) {
        return value == null ? "" : value.replaceAll("\\D", "");
    }
}
