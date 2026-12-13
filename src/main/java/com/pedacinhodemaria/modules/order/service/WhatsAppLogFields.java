package com.pedacinhodemaria.modules.order.service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Valores seguros para os logs do fluxo de WhatsApp.
 *
 * Política: um log do WhatsApp só carrega o nome do evento, códigos (reason, código da Meta), etapa, estado,
 * contadores e os campos produzidos aqui. NUNCA telefone, wa_id, chave de revogação, token, segredo, payload, código
 * de pedido completo, wamid, mensagem de exceção ou a própria exceção (stack trace).
 *
 * <ul>
 *   <li>{@link #order(String)}: o código do pedido é um token de acesso (consulta pública sem login); só o prefixo e
 *       os 3 últimos símbolos aparecem, e apenas em códigos com 8 ou mais símbolos.</li>
 *   <li>{@link #messageRef(String)}: referência opaca do id da mensagem na Meta (wamid), que pode conter dado do
 *       destinatário. HMAC-SHA256 com subchave derivada do app secret: sem o segredo não dá para recalcular nem testar
 *       candidatos; com o mesmo segredo, envio e webhook produzem a mesma referência, em qualquer instância ou
 *       reinício. Sem segredo utilizável não há correlação: a referência é a constante {@link #UNAVAILABLE}.</li>
 *   <li>{@link #errorType(Throwable)}: tipo da exceção e o primeiro ponto do projeto onde ela passou; nunca a
 *       mensagem nem a causa, que podem trazer chave duplicada, host do banco ou filtro.</li>
 *   <li>{@link #trace(String)}: fbtrace_id da Meta, só se for um token curto de caracteres seguros.</li>
 *   <li>{@link #safe(String)}: neutraliza caracteres que forjam linhas de log e limita o tamanho. NÃO é anonimização:
 *       nunca passe um valor sensível por aqui.</li>
 * </ul>
 */
public final class WhatsAppLogFields {

    /** Valor ausente (nulo ou vazio). */
    public static final String ABSENT = "-";
    /** Valor presente, mas fora do formato aceito: nada dele é registrado. */
    public static final String INVALID = "invalid";
    /** Referência pedida sem segredo utilizável: não há correlação possível. */
    public static final String UNAVAILABLE = "unavailable";
    /** keyId quando não há segredo utilizável. */
    public static final String NO_KEY = "none";

    public static final int MAX_FIELD_CHARS = 64;
    public static final int MAX_IDENTIFIER_CHARS = 1024;
    static final int MIN_SECRET_CHARS = 16;

    static final String KEY_DERIVATION_LABEL = "pedacinho/whatsapp/log-ref/v1";
    private static final String KEY_ID_LABEL = "pedacinho/whatsapp/log-ref/v1/key-id";
    private static final String MESSAGE_LABEL = "pedacinho/whatsapp/log-ref/v1/wamid:";
    private static final String REF_VERSION = "v1";
    private static final int REF_BYTES = 12;   // 96 bits
    private static final int KEY_ID_BYTES = 4; // 32 bits, só identifica a geração da chave
    private static final String HMAC = "HmacSHA256";

    private static final String PROJECT_PACKAGE = "com.pedacinhodemaria.";
    private static final String ORDER_PREFIX = "PM-";
    private static final String MASKED_ORDER = ORDER_PREFIX + "*****";
    private static final String UNKNOWN_FORMAT = "***";
    private static final Pattern REVEALABLE_ORDER = Pattern.compile("PM-[A-Z0-9]{5,26}([A-Z0-9]{3})");
    private static final Pattern TRACE = Pattern.compile("[A-Za-z0-9_-]{1," + MAX_FIELD_CHARS + "}");

    private final SecretKeySpec referenceKey; // subchave derivada; o app secret não é guardado
    private final String keyId;

    private WhatsAppLogFields(SecretKeySpec referenceKey, String keyId) {
        this.referenceKey = referenceKey;
        this.keyId = keyId;
    }

    /**
     * @param appSecret o mesmo app secret da Meta que valida o webhook. Nulo, curto (menos de 16 caracteres) ou com
     *                  espaço/controle é tratado como ausente: o resultado não correlaciona nada.
     */
    public static WhatsAppLogFields fromAppSecret(String appSecret) {
        if (!usableSecret(appSecret)) {
            return new WhatsAppLogFields(null, NO_KEY);
        }
        byte[] secret = appSecret.getBytes(StandardCharsets.UTF_8);
        byte[] derived = hmac(new SecretKeySpec(secret, HMAC), KEY_DERIVATION_LABEL);
        try {
            SecretKeySpec key = new SecretKeySpec(derived, HMAC);
            String id = HexFormat.of().formatHex(hmac(key, KEY_ID_LABEL), 0, KEY_ID_BYTES);
            return new WhatsAppLogFields(key, id);
        } finally {
            Arrays.fill(secret, (byte) 0);
            Arrays.fill(derived, (byte) 0);
        }
    }

    public boolean correlationAvailable() {
        return referenceKey != null;
    }

    /** Identificador público da geração da chave (muda quando o app secret é rotacionado). Não revela a chave. */
    public String keyId() {
        return keyId;
    }

    /**
     * Referência opaca e estável do wamid: {@code v1.<keyId>.<24 hex>}. Nulo ou vazio vira {@link #ABSENT}; sem
     * segredo, {@link #UNAVAILABLE}; acima de {@link #MAX_IDENTIFIER_CHARS}, {@link #INVALID}.
     */
    public String messageRef(String providerMessageId) {
        if (providerMessageId == null || providerMessageId.isBlank()) {
            return ABSENT;
        }
        if (referenceKey == null) {
            return UNAVAILABLE;
        }
        if (providerMessageId.length() > MAX_IDENTIFIER_CHARS) {
            return INVALID;
        }
        byte[] digest = hmac(referenceKey, MESSAGE_LABEL + providerMessageId);
        return REF_VERSION + "." + keyId + "." + HexFormat.of().formatHex(digest, 0, REF_BYTES);
    }

    /** Código do pedido mascarado: {@code PM-*****9QX}; curto ou antigo: {@code PM-*****}; outro formato: {@code ***}. */
    public static String order(String orderCode) {
        if (orderCode == null || orderCode.isBlank()) {
            return ABSENT;
        }
        Matcher matcher = REVEALABLE_ORDER.matcher(orderCode);
        if (matcher.matches()) {
            return MASKED_ORDER + matcher.group(1);
        }
        return orderCode.startsWith(ORDER_PREFIX) ? MASKED_ORDER : UNKNOWN_FORMAT;
    }

    /**
     * Texto livre e não sensível (por exemplo, o usuário que pediu o envio): troca controles, quebras de linha, ESC,
     * separadores e caracteres invisíveis por '?', espaços por '_', e corta em {@link #MAX_FIELD_CHARS} caracteres
     * (com '…'). Só neutraliza injeção em log: não torna seguro um dado sensível.
     */
    public static String safe(String value) {
        if (value == null || value.isEmpty()) {
            return ABSENT;
        }
        StringBuilder out = new StringBuilder(Math.min(value.length(), MAX_FIELD_CHARS + 1));
        int kept = 0;
        for (int i = 0; i < value.length(); ) {
            int codePoint = value.codePointAt(i);
            i += Character.charCount(codePoint);
            if (kept == MAX_FIELD_CHARS) {
                out.append('…');
                break;
            }
            if (isDangerous(codePoint)) {
                out.append('?');
            } else if (Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint)) {
                out.append('_');
            } else {
                out.appendCodePoint(codePoint);
            }
            kept++;
        }
        return out.toString();
    }

    /** {@code TipoDaExcecao@ClasseDoProjeto.metodo:linha}, sem mensagem e sem causa. */
    public static String errorType(Throwable error) {
        if (error == null) {
            return ABSENT;
        }
        String type = error.getClass().getSimpleName();
        if (type.isEmpty()) {
            type = afterLastDot(error.getClass().getName());
        }
        for (StackTraceElement frame : error.getStackTrace()) {
            String className = frame.getClassName();
            if (className.startsWith(PROJECT_PACKAGE) && !className.equals(WhatsAppLogFields.class.getName())) {
                String where = afterLastDot(className) + "." + frame.getMethodName();
                return type + "@" + (frame.getLineNumber() >= 0 ? where + ":" + frame.getLineNumber() : where);
            }
        }
        return type;
    }

    /** fbtrace_id da Meta: mantido só se tiver até 64 caracteres de [A-Za-z0-9_-]. */
    public static String trace(String fbtraceId) {
        if (fbtraceId == null || fbtraceId.isEmpty()) {
            return ABSENT;
        }
        return TRACE.matcher(fbtraceId).matches() ? fbtraceId : INVALID;
    }

    @Override
    public String toString() {
        return "WhatsAppLogFields[correlation=" + (correlationAvailable() ? "available" : UNAVAILABLE)
                + ", keyId=" + keyId + "]";
    }

    private static boolean usableSecret(String secret) {
        if (secret == null || secret.length() < MIN_SECRET_CHARS) {
            return false;
        }
        return secret.codePoints().noneMatch(c -> isDangerous(c) || Character.isWhitespace(c) || Character.isSpaceChar(c));
    }

    private static boolean isDangerous(int codePoint) {
        return switch (Character.getType(codePoint)) {
            case Character.CONTROL, Character.FORMAT, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR,
                 Character.SURROGATE, Character.UNASSIGNED -> true;
            default -> false;
        };
    }

    private static String afterLastDot(String name) {
        return name.substring(name.lastIndexOf('.') + 1);
    }

    private static byte[] hmac(SecretKeySpec key, String data) {
        try {
            Mac mac = Mac.getInstance(HMAC);
            mac.init(key);
            return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException ex) {
            // não repassa a causa: a mensagem do provedor criptográfico não deve chegar a log algum
            throw new IllegalStateException("HmacSHA256 indisponível");
        }
    }
}
