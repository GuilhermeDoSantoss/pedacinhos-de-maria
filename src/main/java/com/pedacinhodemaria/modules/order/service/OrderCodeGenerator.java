package com.pedacinhodemaria.modules.order.service;

import org.springframework.stereotype.Component;

import java.security.SecureRandom;
import java.util.regex.Pattern;

/**
 * Gera o código público do pedido (ex.: "PM-K7R2M9QX").
 *
 * O código é um capability token: quem o conhece consulta o status do pedido sem login.
 * Por isso usa SecureRandom (sem contador, sem padrão) e entropia suficiente para tornar
 * a descoberta por tentativa e erro inviável mesmo sem limite de requisições:
 * 8 símbolos de um alfabeto de 31 caracteres dão 31^8 ≈ 8,5 × 10^11 combinações (~39,6 bits),
 * contra 36^5 ≈ 6 × 10^7 (~25,9 bits) do formato anterior de 5 caracteres.
 *
 * O alfabeto não tem 0/O nem 1/I/L: o código é ditado e digitado à mão no balcão.
 *
 * Códigos antigos (5 caracteres) continuam válidos: nada no sistema exige um tamanho fixo,
 * e {@link #isWellFormedLookupCode(String)} aceita qualquer código de até 32 caracteres,
 * o mesmo limite que o canal STOMP aplica ao tópico do pedido.
 */
@Component
public class OrderCodeGenerator {

    static final String PREFIX = "PM-";
    static final String ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789";
    static final int CODE_LENGTH = 8;

    private static final Pattern LOOKUP_FORMAT = Pattern.compile("[A-Za-z0-9_-]{1,32}");

    private final SecureRandom random = new SecureRandom();

    public String generate() {
        StringBuilder sb = new StringBuilder(PREFIX);
        for (int i = 0; i < CODE_LENGTH; i++) {
            sb.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
        }
        return sb.toString();
    }

    /**
     * Formato aceito nas consultas públicas. Serve só para descartar entradas absurdas sem ir ao
     * banco; não distingue código novo de antigo e não diz se o pedido existe.
     */
    public static boolean isWellFormedLookupCode(String code) {
        return code != null && LOOKUP_FORMAT.matcher(code).matches();
    }
}
