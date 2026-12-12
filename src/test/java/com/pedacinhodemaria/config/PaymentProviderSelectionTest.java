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

    private static PaymentProviderSelection select(MockEnvironment env, String provider, boolean simulationAllowed,
                                                   boolean creationEnabled) {
        return new PaymentProviderSelection(env, provider, simulationAllowed, creationEnabled);
    }

    @Test
    void withoutAProviderNoProviderIsSelectedInAnyEnvironment() {
        for (String value : new String[]{null, "", "   ", "none", "NONE"}) {
            assertThat(select(environment(), value, false, false).provider())
                    .as(String.valueOf(value)).isEqualTo(PaymentProviderSelection.Provider.NONE);
            assertThat(select(environment("prod"), value, false, false).provider())
                    .isEqualTo(PaymentProviderSelection.Provider.NONE);
        }
    }

    @Test
    void theLegacyCheckoutProProviderOnlyQueriesAndNeverCreatesCharges() {
        PaymentProviderSelection legacy = select(environment("prod"), "mercadopago", false, false);
        assertThat(legacy.provider()).isEqualTo(PaymentProviderSelection.Provider.MERCADO_PAGO);
        assertThat(legacy.creationAuthorized()).isFalse();

        assertThatThrownBy(() -> select(environment("prod"), "mercadopago", false, true))
                .as("criação autorizada com o provedor legado").isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("openpix");
        assertThatThrownBy(() -> select(environment("dev"), "mercadopago", true, false))
                .as("legado com simulação").isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> select(environment("prod"), "mercadopago-qr", false, false))
                .as("o QR dinâmico não existe mais").isInstanceOf(IllegalStateException.class);
    }

    @Test
    void aRealProviderCombinedWithSimulationAuthorizationIsAmbiguousAndRejected() {
        assertThatThrownBy(() -> select(environment("dev"), "openpix", true, false))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void simulationRequiresExplicitAuthorization() {
        assertThatThrownBy(() -> select(environment("dev"), "fake", false, false))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("simulation.allowed");
        assertThatThrownBy(() -> select(environment("test"), "fake", false, false))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void simulationIsAcceptedOnlyWithADevelopmentOrTestProfile() {
        assertThat(select(environment("dev"), "fake", true, false).provider())
                .isEqualTo(PaymentProviderSelection.Provider.SIMULATED);
        assertThat(select(environment("test"), "FAKE", true, false).provider())
                .isEqualTo(PaymentProviderSelection.Provider.SIMULATED);
    }

    @Test
    void theAbsenceOfProdOrRenderDoesNotAuthorizeSimulation() {
        assertThatThrownBy(() -> select(environment(), "fake", true, false))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("perfil dev ou test");
        assertThatThrownBy(() -> select(environment("staging"), "fake", true, false))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void simulationIsNeverAcceptedInAnOperationalEnvironmentEvenWhenAuthorized() {
        assertThatThrownBy(() -> select(environment("dev", "prod"), "fake", true, false))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("operacional");
        MockEnvironment render = environment("dev");
        render.setProperty("RENDER", "true");
        assertThatThrownBy(() -> select(render, "fake", true, false))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("operacional");
    }

    @Test
    void anUnknownProviderIsRejected() {
        for (String value : new String[]{"mercadpago", "sandbox", "stripe", "true"}) {
            assertThatThrownBy(() -> select(environment("dev"), value, false, false))
                    .as(value).isInstanceOf(IllegalStateException.class);
        }
    }

    @Test
    void creationOfNewChargesIsNeverAuthorizedByDefault() {
        assertThat(select(environment(), "", false, false).creationAuthorized()).isFalse();
        assertThat(select(environment("prod"), "openpix", false, false).creationAuthorized()).isFalse();
    }

    @Test
    void aRealProviderCreatesChargesOnlyWithTheExplicitAuthorization() {
        assertThat(select(environment("prod"), "openpix", false, true).creationAuthorized()).isTrue();
    }

    @Test
    void theAuthorizedSimulationIsItselfTheAuthorizationToCreate() {
        assertThat(select(environment("dev"), "fake", true, false).creationAuthorized()).isTrue();
    }

    @Test
    void theCreationAuthorizationWithoutARealProviderIsAmbiguousAndRejected() {
        assertThatThrownBy(() -> select(environment("prod"), "", false, true)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> select(environment("dev"), "fake", true, true)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void choosingARealProviderKeepsItSelectedEvenWithCreationClosed() {
        PaymentProviderSelection selection = select(environment("prod"), "openpix", false, false);
        assertThat(selection.provider()).isEqualTo(PaymentProviderSelection.Provider.OPENPIX);
        assertThat(selection.creationAuthorized()).isFalse();
    }

    @Test
    void openPixIsARealProviderWithCreationClosedByDefault() {
        for (String value : new String[]{"openpix", "OpenPix", " OPENPIX "}) {
            PaymentProviderSelection selection = select(environment("prod"), value, false, false);
            assertThat(selection.provider()).as(value).isEqualTo(PaymentProviderSelection.Provider.OPENPIX);
            assertThat(selection.creationAuthorized()).isFalse();
        }
        assertThat(select(environment("prod"), "openpix", false, true).creationAuthorized()).isTrue();
    }

    @Test
    void openPixCombinedWithSimulationAuthorizationIsAmbiguousAndRejected() {
        assertThatThrownBy(() -> select(environment("dev"), "openpix", true, false))
                .isInstanceOf(IllegalStateException.class);
    }
}
