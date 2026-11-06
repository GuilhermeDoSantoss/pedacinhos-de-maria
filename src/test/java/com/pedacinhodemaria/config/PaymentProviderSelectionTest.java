package com.pedacinhodemaria.config;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PaymentProviderSelectionTest {

    private static MockEnvironment environment(String... profiles) {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles(profiles);
        return environment;
    }

    @Test
    void withoutAProviderNoProviderIsSelectedInAnyEnvironment() {
        for (String value : new String[]{null, "", "   ", "none", "NONE"}) {
            assertThat(new PaymentProviderSelection(environment(), value, false).provider())
                    .as(String.valueOf(value)).isEqualTo(PaymentProviderSelection.Provider.NONE);
            assertThat(new PaymentProviderSelection(environment("prod"), value, false).provider())
                    .isEqualTo(PaymentProviderSelection.Provider.NONE);
        }
    }

    @Test
    void theRealProviderIsAcceptedWithoutSimulationAuthorization() {
        assertThat(new PaymentProviderSelection(environment("prod"), "mercadopago", false).provider())
                .isEqualTo(PaymentProviderSelection.Provider.MERCADO_PAGO);
    }

    @Test
    void theRealProviderCombinedWithSimulationAuthorizationIsAmbiguousAndRejected() {
        assertThatThrownBy(() -> new PaymentProviderSelection(environment("dev"), "mercadopago", true))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void simulationRequiresExplicitAuthorization() {
        assertThatThrownBy(() -> new PaymentProviderSelection(environment("dev"), "fake", false))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("simulation.allowed");
        assertThatThrownBy(() -> new PaymentProviderSelection(environment("test"), "fake", false))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void simulationIsAcceptedOnlyWithADevelopmentOrTestProfile() {
        assertThat(new PaymentProviderSelection(environment("dev"), "fake", true).provider())
                .isEqualTo(PaymentProviderSelection.Provider.SIMULATED);
        assertThat(new PaymentProviderSelection(environment("test"), "FAKE", true).provider())
                .isEqualTo(PaymentProviderSelection.Provider.SIMULATED);
    }

    @Test
    void theAbsenceOfProdOrRenderDoesNotAuthorizeSimulation() {
        assertThatThrownBy(() -> new PaymentProviderSelection(environment(), "fake", true))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("perfil dev ou test");
        assertThatThrownBy(() -> new PaymentProviderSelection(environment("staging"), "fake", true))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void simulationIsNeverAcceptedInAnOperationalEnvironmentEvenWhenAuthorized() {
        assertThatThrownBy(() -> new PaymentProviderSelection(environment("dev", "prod"), "fake", true))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("operacional");
        MockEnvironment render = environment("dev");
        render.setProperty("RENDER", "true");
        assertThatThrownBy(() -> new PaymentProviderSelection(render, "fake", true))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("operacional");
    }

    @Test
    void anUnknownProviderIsRejected() {
        for (String value : new String[]{"mercadpago", "sandbox", "stripe", "true"}) {
            assertThatThrownBy(() -> new PaymentProviderSelection(environment("dev"), value, false))
                    .as(value).isInstanceOf(IllegalStateException.class);
        }
    }
}
