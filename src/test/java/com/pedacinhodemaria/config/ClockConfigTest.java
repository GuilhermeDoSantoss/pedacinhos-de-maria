package com.pedacinhodemaria.config;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** O relógio deslocado da política de retirada existe só para o E2E local e nunca sobe em produção. */
class ClockConfigTest {

    private final Clock system = Clock.fixed(Instant.parse("2026-12-14T23:00:00Z"), ZoneOffset.UTC);

    @Test
    void semPropriedadeUsaORelogioDoSistema() {
        assertThat(ClockConfig.shiftedOrSystem(new MockEnvironment(), "", system)).isSameAs(system);
        assertThat(ClockConfig.shiftedOrSystem(new MockEnvironment(), null, system)).isSameAs(system);
    }

    @Test
    void comPropriedadeComecaNoInstanteInformado() {
        Clock shifted = ClockConfig.shiftedOrSystem(new MockEnvironment(), "2026-12-14T12:00:00-03:00", system);
        assertThat(shifted.instant()).isEqualTo(Instant.parse("2026-12-14T15:00:00Z"));
    }

    @Test
    void recusaNoPerfilProd() {
        MockEnvironment prod = new MockEnvironment();
        prod.setActiveProfiles("prod");
        assertThatThrownBy(() -> ClockConfig.shiftedOrSystem(prod, "2026-12-14T12:00:00-03:00", system))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("prod");
    }

    @Test
    void recusaNoRender() {
        MockEnvironment render = new MockEnvironment().withProperty("RENDER", "true");
        assertThatThrownBy(() -> ClockConfig.shiftedOrSystem(render, "2026-12-14T12:00:00-03:00", system))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void recusaFormatoSemFuso() {
        assertThatThrownBy(() -> ClockConfig.shiftedOrSystem(new MockEnvironment(), "2026-12-14T12:00:00", system))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("ISO-8601");
    }

    @Test
    void oRelogioDeslocadoContinuaAndando() {
        Clock base = Clock.offset(system, Duration.ZERO);
        Clock shifted = ClockConfig.shiftedOrSystem(new MockEnvironment(), "2026-12-14T12:00:00-03:00", base);
        assertThat(Duration.between(shifted.instant(), Clock.offset(shifted, Duration.ofMinutes(5)).instant()))
                .isEqualTo(Duration.ofMinutes(5));
    }
}
