package com.pedacinhodemaria.modules.order.domain;

import com.pedacinhodemaria.modules.order.domain.ReadyNotification.Eligibility;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class ReadyNotificationTest {

    private static final Instant NOW = Instant.parse("2026-11-06T12:00:00Z");
    private static final Duration LEASE = Duration.ofSeconds(60);

    private static ReadyNotification in(ReadyNotificationState state, Instant claimedAt) {
        return new ReadyNotification("PM-ABCDE", state, "claim-1", claimedAt, null, null, null, 1, null, null);
    }

    @Test
    void neverNotifiedIsAllowedWithoutConfirmation() {
        assertThat(ReadyNotification.eligibility(null, NOW, LEASE, false)).isEqualTo(Eligibility.ALLOWED);
    }

    @Test
    void aProviderRejectionIsSafeToRetryWithoutConfirmationBecauseNothingWasSent() {
        ReadyNotification rejected = in(ReadyNotificationState.REJECTED, NOW.minusSeconds(1));

        assertThat(ReadyNotification.eligibility(rejected, NOW, LEASE, false)).isEqualTo(Eligibility.ALLOWED);
        assertThat(ReadyNotification.mayHavePreviousSend(rejected)).isFalse();
    }

    @Test
    void anUnconfirmedResultNeverAllowsAnAutomaticResendNoMatterHowMuchTimePassed() {
        for (Duration age : new Duration[]{Duration.ofSeconds(1), Duration.ofMinutes(5), Duration.ofDays(30)}) {
            ReadyNotification unknown = in(ReadyNotificationState.UNKNOWN, NOW.minus(age));

            assertThat(ReadyNotification.eligibility(unknown, NOW, LEASE, false))
                    .as("idade " + age).isEqualTo(Eligibility.CONFIRMATION_REQUIRED);
            assertThat(ReadyNotification.mayHavePreviousSend(unknown)).isTrue();
        }
    }

    @Test
    void anAcceptedMessageNeedsExplicitConfirmationToBeRepeated() {
        ReadyNotification accepted = in(ReadyNotificationState.ACCEPTED, NOW.minusSeconds(3600));

        assertThat(ReadyNotification.eligibility(accepted, NOW, LEASE, false)).isEqualTo(Eligibility.CONFIRMATION_REQUIRED);
        assertThat(ReadyNotification.eligibility(accepted, NOW, LEASE, true)).isEqualTo(Eligibility.ALLOWED);
    }

    @Test
    void explicitConfirmationAllowsRepeatingAnUnconfirmedResult() {
        assertThat(ReadyNotification.eligibility(in(ReadyNotificationState.UNKNOWN, NOW.minusSeconds(5)), NOW, LEASE, true))
                .isEqualTo(Eligibility.ALLOWED);
    }

    @Test
    void aFreshSendingReservationBlocksEvenWithConfirmation() {
        ReadyNotification sending = in(ReadyNotificationState.SENDING, NOW.minusSeconds(10));

        assertThat(ReadyNotification.eligibility(sending, NOW, LEASE, false)).isEqualTo(Eligibility.IN_PROGRESS);
        assertThat(ReadyNotification.eligibility(sending, NOW, LEASE, true)).isEqualTo(Eligibility.IN_PROGRESS);
    }

    @Test
    void anAbandonedSendingReservationMayHaveSentSoItNeedsConfirmation() {
        ReadyNotification abandoned = in(ReadyNotificationState.SENDING, NOW.minusSeconds(60));

        assertThat(ReadyNotification.eligibility(abandoned, NOW, LEASE, false)).isEqualTo(Eligibility.CONFIRMATION_REQUIRED);
        assertThat(ReadyNotification.eligibility(abandoned, NOW, LEASE, true)).isEqualTo(Eligibility.ALLOWED);
        assertThat(ReadyNotification.mayHavePreviousSend(abandoned)).isTrue();
    }

    @Test
    void reservationExactlyAtTheLeaseBoundaryIsConsideredAbandoned() {
        assertThat(ReadyNotification.eligibility(in(ReadyNotificationState.SENDING, NOW.minus(LEASE)), NOW, LEASE, false))
                .isEqualTo(Eligibility.CONFIRMATION_REQUIRED);
        assertThat(ReadyNotification.eligibility(in(ReadyNotificationState.SENDING, NOW.minus(LEASE).plusMillis(1)), NOW, LEASE, false))
                .isEqualTo(Eligibility.IN_PROGRESS);
    }

    @Test
    void noRecordMeansNoPreviousSend() {
        assertThat(ReadyNotification.mayHavePreviousSend(null)).isFalse();
    }

    @Test
    void theDeliveryTrackingFieldsAreEmptyForTheLegacyConstructorAndCarriedByTheFullOne() {
        ReadyNotification legacy = new ReadyNotification("PM-ABCDE", ReadyNotificationState.ACCEPTED, "claim-1",
                java.time.Instant.parse("2026-11-09T12:00:00Z"), null, "wamid.A1", null, 1, null, null);
        ReadyNotification tracked = new ReadyNotification("PM-ABCDE", ReadyNotificationState.ACCEPTED, "claim-1",
                java.time.Instant.parse("2026-11-09T12:00:00Z"), null, "wamid.A1", null, 1, null, null,
                WhatsAppDeliveryStatus.DELIVERED, 3, java.time.Instant.parse("2026-11-09T12:00:05Z"),
                java.time.Instant.parse("2026-11-09T12:00:06Z"), null);

        assertThat(legacy.getDeliveryStatus()).isNull();
        assertThat(legacy.getDeliveryRank()).isNull();
        assertThat(legacy.getDeliveryEventAt()).isNull();
        assertThat(legacy.getDeliveryUpdatedAt()).isNull();
        assertThat(legacy.getDeliveryErrorCode()).isNull();
        assertThat(tracked.getDeliveryStatus()).isEqualTo(WhatsAppDeliveryStatus.DELIVERED);
        assertThat(tracked.getDeliveryRank()).isEqualTo(3);
        assertThat(tracked.getDeliveryEventAt()).isEqualTo(java.time.Instant.parse("2026-11-09T12:00:05Z"));
        assertThat(tracked.getState()).as("o acompanhamento não altera o estado do envio").isEqualTo(ReadyNotificationState.ACCEPTED);
    }
}
