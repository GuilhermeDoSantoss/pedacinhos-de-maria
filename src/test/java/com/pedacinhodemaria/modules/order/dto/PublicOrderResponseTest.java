package com.pedacinhodemaria.modules.order.dto;

import org.junit.jupiter.api.Test;

import java.lang.reflect.RecordComponent;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class PublicOrderResponseTest {

    @Test
    void firstNameKeepsOnlyTheGivenName() {
        assertThat(PublicOrderResponse.firstName("Maria Silva Santos")).isEqualTo("Maria");
        assertThat(PublicOrderResponse.firstName("  Maria   Silva ")).isEqualTo("Maria");
        assertThat(PublicOrderResponse.firstName("Maria")).isEqualTo("Maria");
        assertThat(PublicOrderResponse.firstName("")).isEmpty();
        assertThat(PublicOrderResponse.firstName("   ")).isEmpty();
        assertThat(PublicOrderResponse.firstName(null)).isEmpty();
    }

    /**
     * Trava de contrato: o que a consulta sem login pode mostrar. Se este teste falhar porque um campo
     * foi acrescentado, decida conscientemente se ele pode ser visto por quem apenas conhece o código.
     */
    @Test
    void publicViewHasExactlyTheFieldsTheCustomerAppReads() {
        List<String> components = Arrays.stream(PublicOrderResponse.class.getRecordComponents())
                .map(RecordComponent::getName).toList();

        assertThat(components).containsExactlyInAnyOrder(
                "orderCode", "customerName", "mealName", "sideDishName", "extras", "drinks", "totalPrice",
                "pickupTime", "orderType", "needsDisposableCutlery", "paymentMethod", "paymentMode", "status");
    }

    @Test
    void publicViewNeverCarriesPersonalOrInternalData() {
        List<String> components = Arrays.stream(PublicOrderResponse.class.getRecordComponents())
                .map(RecordComponent::getName).toList();

        assertThat(components).doesNotContain("phoneNumber", "observation", "id", "createdAt", "updatedAt",
                "confirmedAt", "timerState", "mealPrice", "sideDishPrice", "mealPrepTimeMinutes", "readyNotification");
    }
}
