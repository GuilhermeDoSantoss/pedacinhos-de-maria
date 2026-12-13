package com.pedacinhodemaria.shared.logging;

/**
 * Mascaramento de dados pessoais em logs. O e-mail vira "p***@***.tld": dá para distinguir eventos no log sem
 * registrar o endereço (o cadastro é público, então qualquer pessoa conseguiria gravar e-mails arbitrários no log).
 */
public final class LogMasking {

    private LogMasking() {
    }

    public static String maskEmail(String email) {
        if (email == null || !email.contains("@")) {
            return "***";
        }
        int at = email.indexOf('@');
        String local = email.substring(0, at);
        String domain = email.substring(at + 1);
        String firstChar = local.isEmpty() ? "*" : local.substring(0, 1);
        int lastDot = domain.lastIndexOf('.');
        String tld = lastDot >= 0 ? domain.substring(lastDot) : "";
        return firstChar + "***@***" + tld;
    }
}
