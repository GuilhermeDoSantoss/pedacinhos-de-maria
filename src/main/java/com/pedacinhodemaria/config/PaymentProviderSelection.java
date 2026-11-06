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
 *   <li>mercadopago: provedor real. Combiná-lo com app.payment.simulation.allowed=true é ambíguo e rejeitado.</li>
 *   <li>fake: simulação. Exige autorização explícita (app.payment.simulation.allowed=true) E perfil dev ou test
 *       ativo. Nunca é aceita com o perfil prod nem na variável RENDER, mesmo com a autorização.</li>
 *   <li>Qualquer outro valor é rejeitado.</li>
 * </ul>
 *
 * A autorização é positiva: a ausência de prod ou RENDER não autoriza simulação.
 */
@Component
@Slf4j
public class PaymentProviderSelection {

    public enum Provider { NONE, SIMULATED, MERCADO_PAGO }

    private static final Set<String> SIMULATION_PROFILES = Set.of("dev", "test");

    private final Provider provider;

    public PaymentProviderSelection(Environment environment,
                                    @Value("${app.payment.provider:}") String configuredProvider,
                                    @Value("${app.payment.simulation.allowed:false}") boolean simulationAllowed) {
        String value = configuredProvider == null ? "" : configuredProvider.strip().toLowerCase();
        this.provider = switch (value) {
            case "", "none" -> Provider.NONE;
            case "mercadopago" -> realProvider(simulationAllowed);
            case "fake" -> simulatedProvider(environment, simulationAllowed);
            default -> throw new IllegalStateException(
                    "app.payment.provider inválido: use mercadopago, fake ou deixe vazio.");
        };
        log.warn("PAYMENT_PROVIDER_SELECTION provider={}", provider);
    }

    private static Provider realProvider(boolean simulationAllowed) {
        if (simulationAllowed) {
            throw new IllegalStateException("app.payment.provider=mercadopago não pode ser combinado com "
                    + "app.payment.simulation.allowed=true.");
        }
        return Provider.MERCADO_PAGO;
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
}
