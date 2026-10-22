import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * EXPERIMENTO ISOLADO — Fase 4 — Checkout Pro via Orders API, SEM payer.
 *
 * Fora do Maven e da suite de testes (nao esta em src/). Nao toca no gateway PIX,
 * nos DTOs, no dominio nem no frontend. Cria no maximo UMA order de teste.
 *
 * Execucao (Java 21, sem dependencias):
 *   export MP_TEST_ACCESS_TOKEN='<access token de uma CONTA DE TESTE>'
 *   export MP_SANDBOX_CONFIRM='SIM_CREDENCIAL_DE_TESTE'
 *   java tools/sandbox/CheckoutProSandboxSmoke.java
 *
 * Autoteste local do parser (sem rede, sem token):
 *   java tools/sandbox/CheckoutProSandboxSmoke.java --selftest
 *
 * Nunca imprime o Access Token e oculta o client_token da resposta.
 */
public class CheckoutProSandboxSmoke {

    private static final String BASE_URL = "https://api.mercadopago.com";
    private static final String CONFIRM_VALUE = "SIM_CREDENCIAL_DE_TESTE";

    public static void main(String[] args) throws Exception {
        if (args.length > 0 && args[0].equals("--selftest")) {
            selfTest();
            return;
        }

        String token = System.getenv("MP_TEST_ACCESS_TOKEN");
        if (token == null || token.isBlank()) {
            abort("Defina MP_TEST_ACCESS_TOKEN com o Access Token de uma conta de TESTE.");
        }
        if (!CONFIRM_VALUE.equals(System.getenv("MP_SANDBOX_CONFIRM"))) {
            abort("Autorizacao explicita ausente. Defina MP_SANDBOX_CONFIRM=" + CONFIRM_VALUE
                    + " somente depois de confirmar que o token e de conta de teste.");
        }

        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

        // 1) Verificacao de identidade: a conta dona do token precisa ser de teste.
        HttpResponse<String> me = client.send(
                HttpRequest.newBuilder(URI.create(BASE_URL + "/users/me"))
                        .timeout(Duration.ofSeconds(20))
                        .header("Authorization", "Bearer " + token)
                        .GET().build(),
                HttpResponse.BodyHandlers.ofString());
        if (me.statusCode() != 200) {
            abort("GET /users/me retornou HTTP " + me.statusCode() + ". Token invalido ou sem permissao. Nada foi criado.");
        }
        String nickname = strField(me.body(), "nickname");
        System.out.println("Conta do token -> id=" + numField(me.body(), "id")
                + " nickname=" + nickname + " site_id=" + strField(me.body(), "site_id"));
        boolean looksLikeTestUser = nickname != null && nickname.startsWith("TESTUSER");
        if (!looksLikeTestUser && !"YES".equals(System.getenv("MP_SKIP_IDENTITY_CHECK"))) {
            abort("O nickname nao comeca com TESTUSER, entao nao consigo confirmar que e conta de teste. "
                    + "Confira no painel do Mercado Pago. Se for conta de teste, rode com MP_SKIP_IDENTITY_CHECK=YES.");
        }

        // 2) Cria a order do Checkout Pro SEM o objeto payer.
        String externalRef = "smoke-checkoutpro-" + UUID.randomUUID();
        String body = "{"
                + "\"type\":\"online\","
                + "\"processing_mode\":\"manual\","
                + "\"total_amount\":\"10.00\","
                + "\"external_reference\":\"" + externalRef + "\","
                + "\"items\":[{\"title\":\"Teste Checkout Pro (sandbox)\",\"unit_price\":\"10.00\",\"quantity\":1}]"
                + "}";

        HttpResponse<String> res = client.send(
                HttpRequest.newBuilder(URI.create(BASE_URL + "/v1/orders"))
                        .timeout(Duration.ofSeconds(30))
                        .header("Authorization", "Bearer " + token)
                        .header("Content-Type", "application/json")
                        .header("accept", "application/json")
                        .header("X-Idempotency-Key", UUID.randomUUID().toString())
                        .POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());

        String id = strField(res.body(), "id");
        String status = strField(res.body(), "status");
        String checkoutUrl = strField(res.body(), "checkout_url");
        boolean ok = (res.statusCode() == 200 || res.statusCode() == 201) && id != null && checkoutUrl != null;

        System.out.println();
        System.out.println("=== RESULTADO ===");
        System.out.println("Requisicao enviada SEM payer: sim (payer ausente do JSON)");
        System.out.println("HTTP status ........ " + res.statusCode());
        System.out.println("Order ID ........... " + id);
        System.out.println("Order status ....... " + status);
        System.out.println("checkout_url ....... " + checkoutUrl);
        System.out.println("Resposta ecoa payer? " + res.body().contains("\"payer\""));
        System.out.println();
        System.out.println("Corpo (client_token ocultado):");
        System.out.println(redact(res.body()));
        System.out.println();
        if (ok) {
            System.out.println("PASSO 1 OK: a API aceitou criar o checkout sem payer.email.");
            System.out.println("PASSO 2 PENDENTE (manual): abra a checkout_url no navegador e anote o que o comprador precisa informar.");
            System.out.println("Isto NAO prova que o checkout hospedado dispensa dados pessoais.");
        } else {
            System.out.println("NAO COMPROVADO: a API nao devolveu Order + checkout_url. Veja o corpo acima.");
        }
    }

    // ---- utilitarios (sem dependencias) ----

    static String strField(String json, String name) {
        Matcher m = Pattern.compile("\"" + Pattern.quote(name) + "\"\\s*:\\s*\"([^\"]*)\"").matcher(json);
        return m.find() ? m.group(1) : null;
    }

    static String numField(String json, String name) {
        Matcher m = Pattern.compile("\"" + Pattern.quote(name) + "\"\\s*:\\s*(\\d+)").matcher(json);
        return m.find() ? m.group(1) : null;
    }

    static String redact(String json) {
        return json.replaceAll("\"client_token\"\\s*:\\s*\"[^\"]*\"", "\"client_token\":\"<oculto>\"");
    }

    private static void abort(String msg) {
        System.err.println("ABORTADO: " + msg);
        System.exit(2);
    }

    private static void selfTest() {
        String sample = "{\"id\":\"ORDTST01KS5AJ6HTK2HRQ3XJ3C2JCKP9\",\"type\":\"online\",\"status\":\"created\","
                + "\"checkout_url\":\"https://www.mercadopago.com.br/checkout/v1/redirect?order_id=ORDTST01KS5AJ6HTK2HRQ3XJ3C2JCKP9\","
                + "\"client_token\":\"eyJhbGciOiJSUzI1NiIs\",\"items\":[{\"title\":\"x\"}]}";
        boolean ok = "ORDTST01KS5AJ6HTK2HRQ3XJ3C2JCKP9".equals(strField(sample, "id"))
                && "created".equals(strField(sample, "status"))
                && strField(sample, "checkout_url").startsWith("https://www.mercadopago.com.br/checkout/v1/redirect")
                && !redact(sample).contains("eyJhbGci")
                && "123456".equals(numField("{\"id\":123456,\"nickname\":\"TESTUSER1\"}", "id"))
                && "TESTUSER1".equals(strField("{\"id\":123456,\"nickname\":\"TESTUSER1\"}", "nickname"))
                && strField("{\"message\":\"erro\"}", "checkout_url") == null;
        System.out.println(ok ? "SELFTEST OK" : "SELFTEST FALHOU");
        if (!ok) System.exit(1);
    }
}