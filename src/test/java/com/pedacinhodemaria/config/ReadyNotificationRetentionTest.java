package com.pedacinhodemaria.config;

import com.mongodb.client.MongoDatabase;
import com.pedacinhodemaria.modules.order.domain.ReadyNotification;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.IndexDefinition;
import org.springframework.data.mongodb.core.index.IndexInfo;
import org.springframework.data.mongodb.core.index.IndexOperations;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Retenção dos registros de aviso de "pedido pronto" (ready_notifications). A regra de segurança: o registro
 * nunca pode expirar antes do pedido, porque enquanto o pedido existe o registro é o que impede um segundo aviso
 * sem confirmação. Por isso o prazo é sempre a retenção do pedido MAIS uma folga, e a limpeza é desligada por padrão.
 *
 * Aqui o banco é um dublê: só a decisão (criar, ajustar, remover, recusar) é verificada. O índice real é exercitado
 * no CI por ReadyNotificationRetentionMongoIntegrationTest.
 */
class ReadyNotificationRetentionTest {

    private static final String COLLECTION = "ready_notifications";
    private static final String INDEX = "claimedAt_ttl";

    private final MongoTemplate template = mock(MongoTemplate.class);
    private final IndexOperations indexes = mock(IndexOperations.class);
    private final MongoDatabase database = mock(MongoDatabase.class);
    private final MongoIndexInitializer initializer = new MongoIndexInitializer(template);

    @BeforeEach
    void setUp() {
        when(template.indexOps(COLLECTION)).thenReturn(indexes);
        when(template.getDb()).thenReturn(database);
        when(indexes.getIndexInfo()).thenReturn(List.of());
        configure(false, 1);
    }

    private void configure(boolean enabled, int extraDays) {
        ReflectionTestUtils.setField(initializer, "readyNotificationRetentionEnabled", enabled);
        ReflectionTestUtils.setField(initializer, "readyNotificationRetentionExtraDays", extraDays);
    }

    private void givenExistingTtlIndex() {
        when(indexes.getIndexInfo()).thenReturn(List.of(new IndexInfo(List.of(), INDEX, false, false, null)));
    }

    @Test
    void byDefaultNothingIsEverDeletedAutomatically() {
        initializer.ensureReadyNotificationRetention(30);

        verify(indexes, never()).ensureIndex(any());
        verify(indexes, never()).dropIndex(any());
        verify(database, never()).runCommand(any(Document.class));
    }

    @Test
    void whenEnabledTheRecordExpiresOnlyAfterTheOrderRetentionPlusTheMargin() {
        configure(true, 1);

        initializer.ensureReadyNotificationRetention(30);

        ArgumentCaptor<IndexDefinition> index = ArgumentCaptor.forClass(IndexDefinition.class);
        verify(indexes).ensureIndex(index.capture());
        assertThat(index.getValue().getIndexKeys()).isEqualTo(new Document("claimedAt", 1));
        assertThat(index.getValue().getIndexOptions().getString("name")).isEqualTo(INDEX);
        assertThat(index.getValue().getIndexOptions().get("expireAfterSeconds"))
                .isEqualTo(Duration.ofDays(31).toSeconds());
        assertThat(index.getValue().getIndexOptions().containsKey("unique")).isFalse();
    }

    @Test
    void anExistingIndexIsAdjustedInPlaceWhenTheOrderRetentionChanges() {
        configure(true, 2);
        givenExistingTtlIndex();

        initializer.ensureReadyNotificationRetention(90);

        verify(indexes, never()).ensureIndex(any());
        verify(indexes, never()).dropIndex(any());
        ArgumentCaptor<Document> command = ArgumentCaptor.forClass(Document.class);
        verify(database).runCommand(command.capture());
        assertThat(command.getValue().getString("collMod")).isEqualTo(COLLECTION);
        Document index = command.getValue().get("index", Document.class);
        assertThat(index.get("keyPattern")).isEqualTo(new Document("claimedAt", 1));
        assertThat(index.get("expireAfterSeconds")).isEqualTo(Duration.ofDays(92).toSeconds());
    }

    @Test
    void turningTheRetentionOffRemovesTheExpirationAndKeepsTheRecords() {
        givenExistingTtlIndex();

        initializer.ensureReadyNotificationRetention(30);

        verify(indexes).dropIndex(INDEX);
        verify(indexes, never()).ensureIndex(any());
        verify(template, never()).remove(any(), any(String.class));
        verify(template, never()).dropCollection(any(String.class));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1, -30})
    void aMarginThatCouldExpireTheRecordTogetherWithOrBeforeTheOrderStopsTheApplication(int extraDays) {
        configure(true, extraDays);

        assertThatThrownBy(() -> initializer.ensureReadyNotificationRetention(30))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("extra-days");

        verify(indexes, never()).ensureIndex(any());
        verify(database, never()).runCommand(any(Document.class));
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 7, 30, 60, 90, 365})
    void theRecordAlwaysOutlivesTheOrderForAnyOrderRetention(int orderDays) {
        assertThat(MongoIndexInitializer.readyNotificationExpireSeconds(orderDays, 1))
                .isGreaterThan(Duration.ofDays(orderDays).toSeconds());
    }

    /**
     * A janela de primeiro envio do caso de uso só é segura se nenhuma configuração aceita conseguir apagar um
     * registro dentro dela. Para qualquer retenção e folga aceitas, o registro dura a janela mais, no mínimo, a
     * folga mínima (a margem para diferença de relógio entre a aplicação e o banco).
     */
    @ParameterizedTest
    @ValueSource(ints = {1, 2, 7, 30, 90, 365})
    void noAcceptedConfigurationCanExpireARecordInsideTheFirstSendWindow(int orderDays) {
        long margin = Duration.ofDays(ReadyNotification.MIN_RETENTION_EXTRA_DAYS).toSeconds();

        for (int extraDays = ReadyNotification.MIN_RETENTION_EXTRA_DAYS; extraDays <= 3; extraDays++) {
            assertThat(MongoIndexInitializer.readyNotificationExpireSeconds(orderDays, extraDays))
                    .isGreaterThanOrEqualTo(ReadyNotification.FIRST_SEND_WINDOW.toSeconds() + margin);
        }
    }

    @Test
    void theFirstSendWindowComesFromTheSmallestAcceptedRetentionAndSmallerValuesAreRefused() {
        assertThat(ReadyNotification.FIRST_SEND_WINDOW).isEqualTo(Duration.ofDays(ReadyNotification.MIN_ORDER_RETENTION_DAYS));
        assertThat(ReadyNotification.MIN_RETENTION_EXTRA_DAYS).isPositive();

        assertThatThrownBy(() -> MongoIndexInitializer.readyNotificationExpireSeconds(
                ReadyNotification.MIN_ORDER_RETENTION_DAYS - 1, ReadyNotification.MIN_RETENTION_EXTRA_DAYS))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> MongoIndexInitializer.readyNotificationExpireSeconds(
                ReadyNotification.MIN_ORDER_RETENTION_DAYS, ReadyNotification.MIN_RETENTION_EXTRA_DAYS - 1))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void anInvalidOrderRetentionIsNeverTurnedIntoAnExpiration() {
        assertThatThrownBy(() -> MongoIndexInitializer.readyNotificationExpireSeconds(0, 1))
                .isInstanceOf(IllegalStateException.class);
    }
}
