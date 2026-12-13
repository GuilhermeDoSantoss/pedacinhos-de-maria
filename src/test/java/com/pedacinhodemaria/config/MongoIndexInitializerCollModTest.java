package com.pedacinhodemaria.config;

import com.mongodb.client.MongoDatabase;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.IndexInfo;
import org.springframework.data.mongodb.core.index.IndexOperations;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * collMod só quando o prazo do índice TTL muda. Antes, todo startup com o índice existente executava collMod, que o
 * papel readWrite do MongoDB não permite: com um usuário de aplicação com privilégio mínimo no Atlas, o backend não
 * subia a partir do segundo deploy (reproduzido com MongoDB 7 com autenticação: "not authorized ... collMod").
 */
class MongoIndexInitializerCollModTest {

    private final MongoTemplate template = mock(MongoTemplate.class);
    private final IndexOperations indexes = mock(IndexOperations.class);
    private final MongoDatabase database = mock(MongoDatabase.class);
    private final MongoIndexInitializer initializer = new MongoIndexInitializer(template);

    @BeforeEach
    void setUp() {
        when(template.indexOps(any(String.class))).thenReturn(indexes);
        when(template.getDb()).thenReturn(database);
        ReflectionTestUtils.setField(initializer, "orderRetentionDays", 30);
        ReflectionTestUtils.setField(initializer, "readyNotificationRetentionEnabled", true);
        ReflectionTestUtils.setField(initializer, "readyNotificationRetentionExtraDays", 1);
    }

    private static IndexInfo ttl(String name, long seconds) {
        return IndexInfo.indexInfoOf(new Document("name", name).append("key", new Document("x", 1))
                .append("expireAfterSeconds", seconds));
    }

    @Test
    void prazoIgualNaoExecutaCollMod() {
        when(indexes.getIndexInfo()).thenReturn(List.of(
                ttl("createdAt_ttl", Duration.ofDays(30).toSeconds()),
                ttl("claimedAt_ttl", MongoIndexInitializer.readyNotificationExpireSeconds(30, 1))));

        initializer.run(null);

        verify(database, never()).runCommand(any(Document.class));
    }

    @Test
    void prazoDiferenteAjustaComCollMod() {
        when(indexes.getIndexInfo()).thenReturn(List.of(
                ttl("createdAt_ttl", Duration.ofDays(7).toSeconds()),
                ttl("claimedAt_ttl", MongoIndexInitializer.readyNotificationExpireSeconds(30, 1))));

        initializer.run(null);

        verify(database).runCommand(any(Document.class));
    }

    @Test
    void prazoDesconhecidoContaComoDiferente() {
        IndexOperations ops = mock(IndexOperations.class);
        when(ops.getIndexInfo()).thenReturn(List.of(new IndexInfo(List.of(), "createdAt_ttl", false, false, null)));
        assertThat(MongoIndexInitializer.hasExpiration(ops, "createdAt_ttl", 60)).isFalse();
        when(ops.getIndexInfo()).thenReturn(List.of(ttl("createdAt_ttl", 60)));
        assertThat(MongoIndexInitializer.hasExpiration(ops, "createdAt_ttl", 60)).isTrue();
        assertThat(MongoIndexInitializer.hasExpiration(ops, "outro", 60)).isFalse();
    }
}
