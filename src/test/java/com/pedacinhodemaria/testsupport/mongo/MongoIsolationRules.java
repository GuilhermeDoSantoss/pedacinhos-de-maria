package com.pedacinhodemaria.testsupport.mongo;

import java.util.List;
import java.util.regex.Pattern;

/**
 * Regras de isolamento do MongoDB para testes (S35). Java puro: sem Spring, sem driver, sem rede.
 *
 * Política: um teste só pode falar com um MongoDB LOCAL e DESCARTÁVEL: host exatamente 127.0.0.1,
 * sem credenciais e com banco "pt_test_*". Tudo que não casa exatamente com isso é rejeitado
 * (lista de permitidos, nunca lista de proibidos): nenhuma comparação por domínio.
 *
 * As mensagens de {@link Violation} nunca repetem host, URI, usuário ou senha recebidos.
 */
public final class MongoIsolationRules {

    public static final String LOOPBACK_HOST = "127.0.0.1";
    public static final String DATABASE_PREFIX = "pt_test_";

    private static final Pattern AUTHORITY =
            Pattern.compile("127\\.0\\.0\\.1(:[0-9]{1,5})?(,127\\.0\\.0\\.1(:[0-9]{1,5})?)*");
    private static final Pattern DATABASE = Pattern.compile("pt_test_[A-Za-z0-9_]{1,40}");

    private MongoIsolationRules() {
    }

    /** Violação da política de isolamento. Interrompe o teste antes de qualquer conexão. */
    public static final class Violation extends IllegalStateException {
        private static final long serialVersionUID = 1L;

        Violation(String reason) {
            super("S35: isolamento de MongoDB violado (" + reason + "). Testes só podem usar 127.0.0.1 e "
                    + "bancos " + DATABASE_PREFIX + "*. Execute por scripts/test-isolated.sh ou pelo CI.");
        }
    }

    /** URI no formato mongodb://127.0.0.1[:porta][,127.0.0.1[:porta]]/pt_test_xxx[?opções]. */
    public static void requireDisposableUri(String uri) {
        if (uri == null || uri.isBlank()) {
            throw new Violation("URI ausente ou vazia");
        }
        String scheme = "mongodb://";
        if (!uri.startsWith(scheme)) {
            throw new Violation("esquema diferente de mongodb:// (inclui mongodb+srv)");
        }
        String rest = uri.substring(scheme.length());
        int authorityEnd = indexOfAny(rest, '/', '?', '#');
        String authority = authorityEnd < 0 ? rest : rest.substring(0, authorityEnd);
        if (!AUTHORITY.matcher(authority).matches()) {
            throw new Violation("host da URI fora de 127.0.0.1 ou credenciais embutidas");
        }
        if (authorityEnd < 0 || rest.charAt(authorityEnd) != '/') {
            throw new Violation("URI sem nome de banco");
        }
        String afterSlash = rest.substring(authorityEnd + 1);
        int query = afterSlash.indexOf('?');
        requireDisposableDatabase(query < 0 ? afterSlash : afterSlash.substring(0, query));
    }

    public static void requireDisposableDatabase(String name) {
        if (name == null || !DATABASE.matcher(name).matches()) {
            throw new Violation("nome do banco fora do padrão " + DATABASE_PREFIX + "*");
        }
    }

    /** Estado FINAL do cliente (já com todos os customizadores aplicados). */
    public static void requireLoopbackCluster(List<String> hosts, String srvHost, boolean hasCredential) {
        if (srvHost != null) {
            throw new Violation("cliente configurado com SRV");
        }
        if (hasCredential) {
            throw new Violation("cliente com credenciais (o banco descartável local não usa autenticação)");
        }
        if (hosts == null || hosts.isEmpty()) {
            throw new Violation("cliente sem host explícito");
        }
        for (String host : hosts) {
            if (!LOOPBACK_HOST.equals(host)) {
                throw new Violation("host do cliente fora de 127.0.0.1");
            }
        }
    }

    /** Propriedades spring.data.mongodb.* alternativas à URI. Valores nulos ou em branco são ignorados. */
    public static void requireLocalOnlyConnectionProperties(
            String host, String username, String password, String replicaSetName, String authenticationDatabase) {
        if (!isBlank(host) && !LOOPBACK_HOST.equals(host)) {
            throw new Violation("spring.data.mongodb.host fora de 127.0.0.1");
        }
        if (!isBlank(username) || !isBlank(password) || !isBlank(authenticationDatabase)) {
            throw new Violation("credenciais em spring.data.mongodb.*");
        }
        if (!isBlank(replicaSetName)) {
            throw new Violation("replica set em spring.data.mongodb.*");
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static int indexOfAny(String text, char... chars) {
        int best = -1;
        for (char c : chars) {
            int i = text.indexOf(c);
            if (i >= 0 && (best < 0 || i < best)) {
                best = i;
            }
        }
        return best;
    }
}
