package com.pedacinhodemaria.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.Set;

/**
 * Validação central e fail-fast da escolha do provedor de pagamento.
 *
 * <ul>
 *   <li>Sem app.payment.provider (ou "none"): nenhum provedor; o pagamento online fica indisponível.</li>
 *   <li>openpix: o único provedor real (PIX Copia e Cola no próprio site). Combiná-lo com
 *       app.payment.simulation.allowed=true é ambíguo e rejeitado.</li>
 *   <li>fake: simulação. Exige autorização explícita (app.payment.simulation.allowed=true) E perfil dev ou test
 *       ativo. Nunca é aceita com o perfil prod nem na variável RENDER, mesmo com a autorização.</li>
 *   <li>mercadopago: provedor LEGADO (Checkout Pro), mantido apenas para consultar, cancelar e reconciliar
 *       cobranças antigas. Nunca cria cobrança nova: combiná-lo com app.payment.online.creation-enabled=true
 *       impede a inicialização.</li>
 *   <li>Qualquer outro valor é rejeitado.</li>
 * </ul>
 *
 * A autorização é positiva: a ausência de prod ou RENDER não autoriza simulação.
 *
 * <p>Escolher um provedor real mantém a consulta, o cancelamento e a reconciliação de cobranças já existentes.
 * Criar cobranças novas é uma autorização separada (app.payment.online.creation-enabled, fechada por padrão),
 * que só faz sentido com um provedor real: com nenhum provedor ou com o simulado a combinação é rejeitada.
 * Para encerrar a venda de PIX sem perder a reconciliação, mantenha o provedor e desligue essa autorização.
 */
@Component
@Slf4j
public class PaymentProviderSelection {

    public enum Provider { NONE, SIMULATED, MERCADO_PAGO, OPENPIX }

    private static final Set<String> SIMULATION_PROFILES = Set.of("dev", "test");

    private final Provider provider;
    private final boolean creationEnabled;

    public PaymentProviderSelection(Environment environment,
                                    @Value("${app.payment.provider:}") String configuredProvider,
                                    @Value("${app.payment.simulation.allowed:false}") boolean simulationAllowed,
                                    @Value("${app.payment.online.creation-enabled:false}") boolean creationEnabled) {
        String value = configuredProvider == null ? "" : configuredProvider.strip().toLowerCase();
        this.provider = switch (value) {
            case "", "none" -> Provider.NONE;
            case "mercadopago" -> realProvider(Provider.MERCADO_PAGO, simulationAllowed);
            case "openpix" -> realProvider(Provider.OPENPIX, simulationAllowed);
            case "fake" -> simulatedProvider(environment, simulationAllowed);
            default -> throw new IllegalStateException(
                    "app.payment.provider inválido: use openpix, fake ou deixe vazio.");
        };
        if (creationEnabled && provider != Provider.OPENPIX) {
            throw new IllegalStateException(
                    "app.payment.online.creation-enabled=true exige o provedor openpix; "
                            + "mercadopago só consulta e cancela cobranças antigas.");
        }
        this.creationEnabled = creationEnabled;
        log.warn("PAYMENT_PROVIDER_SELECTION provider={} creationAuthorized={}", provider, creationAuthorized());
    }

    private static Provider realProvider(Provider provider, boolean simulationAllowed) {
        if (simulationAllowed) {
            throw new IllegalStateException("O provedor real não pode ser combinado com "
                    + "app.payment.simulation.allowed=true.");
        }
        return provider;
    }

    private static Provider simulatedProvider(Environment environment, boolean simulationAllowed) {
        if (!simulationAllowed) {
            throw new IllegalStateException("app.payment.provider=fake exige app.payment.simulation.allowed=true.");
        }
        boolean operational = environment.acceptsProfiles(Profiles.of("prod")) || environment.containsProperty("RENDER");
        if (operational) {
            throw new IllegalStateException("O gateway simulado não pode ser usado em ambiente operacional.");
        }
        boolean developmentOrTest = Arrays.stream(environment.getActiveProfiles()).anyMatch(SIMULATION_PROFILES::contains);
        if (!developmentOrTest) {
            throw new IllegalStateException("O gateway simulado só é aceito com o perfil dev ou test ativo.");
        }
        return Provider.SIMULATED;
    }

    public Provider provider() {
        return provider;
    }

    /**
     * Se o operador autorizou a criação de cobranças novas. A simulação autorizada em desenvolvimento ou teste
     * já é, por si, essa autorização; provedores reais exigem a propriedade explícita. Não afeta consulta,
     * cancelamento nem reconciliação de cobranças existentes.
     */
    public boolean creationAuthorized() {
        return switch (provider) {
            case SIMULATED -> true;
            case OPENPIX -> creationEnabled;
            case NONE, MERCADO_PAGO -> false;
        };
    }
}
