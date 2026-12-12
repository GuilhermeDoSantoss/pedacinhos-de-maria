package com.pedacinhodemaria.modules.order.domain;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class WhatsAppDeliveryStatusTest {

    @Test
    void theRankOrdersSentFailedDeliveredRead() {
        assertThat(WhatsAppDeliveryStatus.SENT.rank()).isLessThan(WhatsAppDeliveryStatus.FAILED.rank());
        assertThat(WhatsAppDeliveryStatus.FAILED.rank()).isLessThan(WhatsAppDeliveryStatus.DELIVERED.rank());
        assertThat(WhatsAppDeliveryStatus.DELIVERED.rank()).isLessThan(WhatsAppDeliveryStatus.READ.rank());
    }

    @Test
    void anEventOnlySupersedesAnEqualOrLowerRankNeverTheOtherWayAround() {
        assertThat(WhatsAppDeliveryStatus.SENT.supersedes(null)).isTrue();
        assertThat(WhatsAppDeliveryStatus.DELIVERED.supersedes(WhatsAppDeliveryStatus.SENT.rank())).isTrue();
        assertThat(WhatsAppDeliveryStatus.READ.supersedes(WhatsAppDeliveryStatus.DELIVERED.rank())).isTrue();
        assertThat(WhatsAppDeliveryStatus.SENT.supersedes(WhatsAppDeliveryStatus.DELIVERED.rank())).as("não volta para enviado").isFalse();
        assertThat(WhatsAppDeliveryStatus.DELIVERED.supersedes(WhatsAppDeliveryStatus.DELIVERED.rank())).as("repetido").isFalse();
        assertThat(WhatsAppDeliveryStatus.FAILED.supersedes(WhatsAppDeliveryStatus.DELIVERED.rank())).as("falha tardia não apaga a entrega").isFalse();
        assertThat(WhatsAppDeliveryStatus.FAILED.supersedes(WhatsAppDeliveryStatus.READ.rank())).isFalse();
        assertThat(WhatsAppDeliveryStatus.FAILED.supersedes(WhatsAppDeliveryStatus.SENT.rank())).as("falha confirmada vale mais que enviado").isTrue();
        assertThat(WhatsAppDeliveryStatus.DELIVERED.supersedes(WhatsAppDeliveryStatus.FAILED.rank())).as("comprovante de entrega vale mais que falha").isTrue();
    }

    @Test
    void onlyTheFourDeliveryStatusesAreRecognised() {
        assertThat(WhatsAppDeliveryStatus.fromProvider("sent")).contains(WhatsAppDeliveryStatus.SENT);
        assertThat(WhatsAppDeliveryStatus.fromProvider("delivered")).contains(WhatsAppDeliveryStatus.DELIVERED);
        assertThat(WhatsAppDeliveryStatus.fromProvider("read")).contains(WhatsAppDeliveryStatus.READ);
        assertThat(WhatsAppDeliveryStatus.fromProvider("failed")).contains(WhatsAppDeliveryStatus.FAILED);
        assertThat(WhatsAppDeliveryStatus.fromProvider("READ")).contains(WhatsAppDeliveryStatus.READ);
        for (String other : new String[]{null, "", "deleted", "warning", "accepted", "queued", " sent"}) {
            assertThat(WhatsAppDeliveryStatus.fromProvider(other)).as(String.valueOf(other)).isEmpty();
        }
    }
}
