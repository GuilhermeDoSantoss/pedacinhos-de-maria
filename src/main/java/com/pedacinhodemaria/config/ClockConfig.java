package com.pedacinhodemaria.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;

@Configuration
@Slf4j
public class ClockConfig {

    /** Relógio exclusivo da política de retirada. Tipo próprio: nenhum outro componente o recebe por engano. */
    public record PickupPolicyClock(Clock clock) {
    }

    @Bean
    public Clock clock() {
        return Clock.systemDefaultZone();
    }

    /**
     * Relógio usado SOMENTE pela validação do horário de retirada (11:00–15:30 em São Paulo). Por padrão é o relógio
     * do sistema. app.order.pickup-policy.start-at (ISO-8601 com fuso) o faz começar naquele instante e seguir andando,
     * para a suíte E2E local criar pedidos a qualquer hora. Fail-closed: no perfil prod ou no Render (variável RENDER)
     * a aplicação não sobe com a propriedade definida. Nenhum outro relógio (pagamento, prazos, JWT) é afetado: o bean Clock continua único.
     */
    @Bean
    public PickupPolicyClock pickupPolicyClock(Environment environment, @Value("${app.order.pickup-policy.start-at:}") String startAt) {
        return new PickupPolicyClock(shiftedOrSystem(environment, startAt, Clock.systemDefaultZone()));
    }

    static Clock shiftedOrSystem(Environment environment, String startAt, Clock system) {
        if (startAt == null || startAt.isBlank()) {
            return system;
        }
        if (environment.acceptsProfiles(Profiles.of("prod")) || environment.containsProperty("RENDER")) {
            throw new IllegalStateException("app.order.pickup-policy.start-at não é permitido no perfil prod nem no Render.");
        }
        Instant start;
        try {
            start = OffsetDateTime.parse(startAt.trim()).toInstant();
        } catch (DateTimeParseException ex) {
            throw new IllegalStateException(
                    "app.order.pickup-policy.start-at deve ser ISO-8601 com fuso, ex. 2026-12-14T12:00:00-03:00");
        }
        log.warn("PICKUP_POLICY_CLOCK_SHIFTED startAt={} (somente teste local)", start);
        return Clock.offset(system, Duration.between(system.instant(), start));
    }
}
