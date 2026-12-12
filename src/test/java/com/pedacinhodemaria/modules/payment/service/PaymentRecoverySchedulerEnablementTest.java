package com.pedacinhodemaria.modules.payment.service;

import org.junit.jupiter.api.Test;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * A recuperação financeira é FAIL-CLOSED: só liga com app.payment.recovery.enabled=true. Contexto Spring mínimo
 * (ApplicationContextRunner): sem Mongo, sem rede, sem web e sem executar nenhuma tarefa agendada.
 */
class PaymentRecoverySchedulerEnablementTest {

    private ApplicationContextRunner runner() {
        return new ApplicationContextRunner()
                .withInitializer(context -> context.getBeanFactory()
                        .setConversionService(ApplicationConversionService.getSharedInstance()))
                .withUserConfiguration(PaymentRecoveryScheduler.class)
                .withBean(PaymentRecoveryService.class, () -> mock(PaymentRecoveryService.class));
    }

    @Test
    void staysDisabledWhenThePropertyIsAbsent() {
        runner().run(context -> assertThat(context).doesNotHaveBean(PaymentRecoveryScheduler.class));
    }

    @Test
    void staysDisabledWhenThePropertyIsFalse() {
        runner().withPropertyValues("app.payment.recovery.enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(PaymentRecoveryScheduler.class));
    }

    @Test
    void staysDisabledForAnyValueOtherThanTrue() {
        for (String value : new String[] {"", "yes", "1", "on", "enabled"}) {
            runner().withPropertyValues("app.payment.recovery.enabled=" + value)
                    .run(context -> assertThat(context).doesNotHaveBean(PaymentRecoveryScheduler.class));
        }
    }

    @Test
    void isEnabledOnlyWhenThePropertyIsExplicitlyTrue() {
        runner().withPropertyValues("app.payment.recovery.enabled=true")
                .run(context -> assertThat(context).hasSingleBean(PaymentRecoveryScheduler.class));
    }

    @Test
    void staysDisabledInTheMaintenanceProfileEvenWhenEnabled() {
        runner().withInitializer(context -> context.getEnvironment().setActiveProfiles("p4-ops"))
                .withPropertyValues("app.payment.recovery.enabled=true")
                .run(context -> assertThat(context).doesNotHaveBean(PaymentRecoveryScheduler.class));
    }
}
