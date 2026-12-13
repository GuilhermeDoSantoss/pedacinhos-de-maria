package com.pedacinhodemaria.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.bson.Document;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import com.pedacinhodemaria.modules.order.domain.ReadyNotification;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.data.mongodb.core.index.IndexOperations;
import org.springframework.data.mongodb.core.index.PartialIndexFilter;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;

/**
 * Garante que os índices essenciais existam ao subir a aplicação, incluindo
 * o índice TTL que implementa a limpeza automática de pedidos antigos.
 *
 * Por que isso é código, não uma migration manual rodada uma vez: o período
 * de retenção (`app.order-retention-days`) é uma decisão de negócio que o
 * Owner deve poder ajustar (30/60/90 dias) — ver `updateRetentionDays`.
 * MongoDB permite alterar o `expireAfterSeconds` de um índice TTL já
 * existente via o comando `collMod`, sem recriar o índice nem dar downtime.
 * Esse método fica pronto para ser chamado por um futuro endpoint de admin
 * — não expomos endpoint nenhum agora porque ainda não existe tela de
 * admin que o justifique.
 */
@Profile("!p4-ops")
@Component
@RequiredArgsConstructor
@Slf4j
public class MongoIndexInitializer implements ApplicationRunner {

    private static final String ORDERS_COLLECTION = "orders";
    private static final String CREATED_AT_FIELD = "createdAt";

    // Confirmado em User.java: @Document(collection = "users").
    static final String ORDER_IDEMPOTENCY_INDEX = "idempotency_key_unique";
    private static final String USERS_COLLECTION = "users";
    private static final String EMAIL_FIELD = "email";

    // Confirmado em Payment.java: @Document(collection = "payments").
    private static final String PAYMENTS_COLLECTION = "payments";
    private static final String PAYMENT_ID_FIELD = "payment_id";

    private final MongoTemplate mongoTemplate;

    @Value("${app.order-retention-days}")
    private int orderRetentionDays;

    // Registros de aviso de "pedido pronto" (ready_notifications). Limpeza DESLIGADA por padrão.
    static final String READY_NOTIFICATIONS_TTL_INDEX = "claimedAt_ttl";
    private static final String CLAIMED_AT_FIELD = "claimedAt";

    @Value("${app.whatsapp.notification-retention.enabled:false}")
    private boolean readyNotificationRetentionEnabled;

    @Value("${app.whatsapp.notification-retention.extra-days:1}")
    private int readyNotificationRetentionExtraDays;

    /**
     * INSTRUMENTAÇÃO TEMPORÁRIA (investigação de cold start): mede a
     * duração total das operações abaixo.
     */
    @Override
    public void run(ApplicationArguments args) {
        long start = System.nanoTime();

        ensureOrderTtlIndex();
        ensureReadyNotificationRetention(orderRetentionDays);
        ensureOrderCodeUniqueIndex();
        ensureOrderIdempotencyKeyUniqueIndex();
        ensureMealDisplayOrderIndex();
        ensureSideDishDisplayOrderIndex();
        ensureExtraDisplayOrderIndex();
        ensureUserEmailUniqueIndex();
        ensurePaymentActiveUniqueIndex();
        ensurePaymentIdUniqueIndex();

        long durationMs = (System.nanoTime() - start) / 1_000_000;
        log.info("STARTUP_MONGO_INDEXES duration={}ms", durationMs);
    }

    /**
     * Cria o índice TTL na primeira execução, ou ajusta o valor de retenção
     * via collMod se o índice já existe com um valor diferente — permite
     * mudar a política de retenção sem recriar a coleção.
     */
    private void ensureOrderTtlIndex() {
        long expireAfterSeconds = Duration.ofDays(orderRetentionDays).toSeconds();
        IndexOperations indexOps = mongoTemplate.indexOps(ORDERS_COLLECTION);

        boolean indexExists = indexOps.getIndexInfo().stream()
                .anyMatch(info -> info.getName().equals(CREATED_AT_FIELD + "_ttl"));

        if (!indexExists) {
            indexOps.ensureIndex(new Index()
                    .named(CREATED_AT_FIELD + "_ttl")
                    .on(CREATED_AT_FIELD, org.springframework.data.domain.Sort.Direction.ASC)
                    .expire(expireAfterSeconds));
            log.info("Índice TTL criado em orders.createdAt — retenção de {} dias", orderRetentionDays);
        } else if (hasExpiration(indexOps, CREATED_AT_FIELD + "_ttl", expireAfterSeconds)) {
            // Sem collMod quando nada muda: o usuário da aplicação no Atlas não precisa de privilégio de dbAdmin
            // para subir. collMod só roda quando ORDER_RETENTION_DAYS realmente muda.
            log.info("Índice TTL de orders.createdAt já com {} dias — nada a alterar", orderRetentionDays);
        } else {
            applyOrderRetention(orderRetentionDays);
        }
    }

    /** true quando o índice existe e já expira exatamente nesse prazo (prazo desconhecido conta como diferente). */
    static boolean hasExpiration(IndexOperations indexOps, String indexName, long expireAfterSeconds) {
        return indexOps.getIndexInfo().stream()
                .filter(info -> indexName.equals(info.getName()))
                .findFirst()
                .flatMap(info -> info.getExpireAfter())
                .map(current -> current.getSeconds() == expireAfterSeconds)
                .orElse(false);
    }

    /**
     * Retenção de ready_notifications. O registro é o que impede um segundo aviso sem confirmação ENQUANTO o
     * pedido existe; depois que o pedido expira não há mais o que enviar (o envio exige o pedido em READY), e só
     * então o registro pode sair. Por isso o prazo nunca é configurado sozinho: é sempre a retenção do pedido
     * mais uma folga de dias inteiros, contada a partir de claimedAt, que é posterior à criação do pedido e é
     * renovado a cada nova tentativa. Registros sem claimedAt nunca expiram.
     *
     * Desligada (padrão): nenhum registro é apagado; se o índice de expiração existir, é removido e os registros
     * ficam. Ligada: cria o índice ou ajusta o prazo no lugar (collMod), sem recriar nada.
     */
    void ensureReadyNotificationRetention(int orderDays) {
        IndexOperations indexOps = mongoTemplate.indexOps(ReadyNotification.COLLECTION);
        boolean indexExists = indexOps.getIndexInfo().stream()
                .anyMatch(info -> READY_NOTIFICATIONS_TTL_INDEX.equals(info.getName()));

        if (!readyNotificationRetentionEnabled) {
            if (indexExists) {
                indexOps.dropIndex(READY_NOTIFICATIONS_TTL_INDEX);
                log.warn("READY_NOTIFICATION_RETENTION enabled=false action=EXPIRATION_REMOVED");
            }
            return;
        }

        long expireAfterSeconds = readyNotificationExpireSeconds(orderDays, readyNotificationRetentionExtraDays);
        if (!indexExists) {
            indexOps.ensureIndex(new Index()
                    .named(READY_NOTIFICATIONS_TTL_INDEX)
                    .on(CLAIMED_AT_FIELD, org.springframework.data.domain.Sort.Direction.ASC)
                    .expire(expireAfterSeconds));
        } else if (!hasExpiration(indexOps, READY_NOTIFICATIONS_TTL_INDEX, expireAfterSeconds)) {
            mongoTemplate.getDb().runCommand(new Document("collMod", ReadyNotification.COLLECTION)
                    .append("index", new Document("keyPattern", new Document(CLAIMED_AT_FIELD, 1))
                            .append("expireAfterSeconds", expireAfterSeconds)));
        }
        log.info("READY_NOTIFICATION_RETENTION enabled=true orderDays={} extraDays={}", orderDays,
                readyNotificationRetentionExtraDays);
    }

    /**
     * Prazo do registro: sempre maior que o do pedido. Valores abaixo dos mínimos de ReadyNotification impedem a
     * inicialização; é deles que sai a janela de primeiro envio do caso de uso (ReadyNotification.FIRST_SEND_WINDOW).
     */
    static long readyNotificationExpireSeconds(int orderDays, int extraDays) {
        if (orderDays < ReadyNotification.MIN_ORDER_RETENTION_DAYS) {
            throw new IllegalStateException("app.order-retention-days deve ser de pelo menos "
                    + ReadyNotification.MIN_ORDER_RETENTION_DAYS + " dia(s) para ligar a limpeza dos registros de aviso.");
        }
        if (extraDays < ReadyNotification.MIN_RETENTION_EXTRA_DAYS) {
            throw new IllegalStateException("app.whatsapp.notification-retention.extra-days deve ser de pelo menos "
                    + ReadyNotification.MIN_RETENTION_EXTRA_DAYS + " dia(s): o registro do aviso não pode expirar antes do pedido.");
        }
        return Duration.ofDays((long) orderDays + extraDays).toSeconds();
    }

    /**
     * Altera o período de retenção de um índice TTL já existente em runtime.
     * Ponto de extensão para o Admin Panel: quando o Owner escolher
     * "30/60/90 dias" na tela de configurações, este é o método a chamar.
     */
    public void updateRetentionDays(int days) {
        applyOrderRetention(days);
        // O registro do aviso acompanha o pedido: nunca fica com prazo menor que o dele.
        ensureReadyNotificationRetention(days);
    }

    private void applyOrderRetention(int days) {
        long expireAfterSeconds = Duration.ofDays(days).toSeconds();
        Document collMod = new Document("collMod", ORDERS_COLLECTION)
                .append("index", new Document("keyPattern", new Document(CREATED_AT_FIELD, 1))
                        .append("expireAfterSeconds", expireAfterSeconds));
        mongoTemplate.getDb().runCommand(collMod);
        log.info("Retenção de pedidos atualizada para {} dias via collMod", days);
    }

    private void ensureOrderCodeUniqueIndex() {
        mongoTemplate.indexOps(ORDERS_COLLECTION).ensureIndex(
                new Index().named("order_code_unique").on("order_code", org.springframework.data.domain.Sort.Direction.ASC).unique());
    }

    /**
     * Uma chave de idempotência identifica no máximo um pedido. Esparso: pedidos sem a chave (os antigos e os
     * criados sem o cabeçalho Idempotency-Key) não entram no índice e continuam sem restrição entre si.
     */
    void ensureOrderIdempotencyKeyUniqueIndex() {
        mongoTemplate.indexOps(ORDERS_COLLECTION).ensureIndex(
                new Index().named(ORDER_IDEMPOTENCY_INDEX)
                        .on("idempotency_key", org.springframework.data.domain.Sort.Direction.ASC).unique().sparse());
    }

    private void ensureMealDisplayOrderIndex() {
        mongoTemplate.indexOps("meals").ensureIndex(
                new Index().named("active_display_order").on("active", org.springframework.data.domain.Sort.Direction.ASC)
                        .on("displayOrder", org.springframework.data.domain.Sort.Direction.ASC));
    }

    private void ensureSideDishDisplayOrderIndex() {
        mongoTemplate.indexOps("side_dishes").ensureIndex(
                new Index().named("active_display_order").on("active", org.springframework.data.domain.Sort.Direction.ASC)
                        .on("displayOrder", org.springframework.data.domain.Sort.Direction.ASC));
    }

    private void ensureExtraDisplayOrderIndex() {
        mongoTemplate.indexOps("extras").ensureIndex(
                new Index().named("active_display_order").on("active", org.springframework.data.domain.Sort.Direction.ASC)
                        .on("displayOrder", org.springframework.data.domain.Sort.Direction.ASC));
    }

    /**
     * Garante unicidade de e-mail no banco — a última linha
     * de defesa contra cadastro duplicado, além do existsByEmail() feito em
     * RegisterUserUseCase. O check em memória sozinho tem uma janela de
     * corrida (duas requisições concorrentes com o mesmo e-mail podem passar
     * pelo existsByEmail() antes de qualquer uma delas salvar); o índice
     * único no Mongo é o que de fato impede o dado duplicado de existir.
     * Mesmo padrão exato dos demais índices desta classe — nenhum mecanismo
     * paralelo foi criado.
     */
    private void ensureUserEmailUniqueIndex() {
        mongoTemplate.indexOps(USERS_COLLECTION).ensureIndex(
                new Index().named("email_unique").on(EMAIL_FIELD, org.springframework.data.domain.Sort.Direction.ASC).unique());
    }

    /**
     * Índice único PARCIAL: garante no máximo um Payment com status ativo
     * (CREATED ou PENDING) por order_code. Documentos com status terminal
     * (PAID, FAILED, EXPIRED, CANCELLED, REFUNDED) ficam fora do escopo do
     * índice — múltiplos pagamentos terminais para o mesmo pedido são
     * esperados e válidos (histórico de tentativas).
     *
     * Sem campo `active` redundante — o filtro do índice referencia
     * diretamente os valores de PaymentStatus.activeStates(), evitando uma
     * segunda fonte de verdade para sincronizar com o status real.
     */
    private void ensurePaymentActiveUniqueIndex() {
        mongoTemplate.indexOps(PAYMENTS_COLLECTION).ensureIndex(
                new Index()
                        .named("order_code_active_unique")
                        .on("order_code", org.springframework.data.domain.Sort.Direction.ASC)
                        .unique()
                        .partial(PartialIndexFilter.of(
                                Criteria.where("status").in(List.of("CREATED", "PENDING")))));
    }

    /**
     * Índice único TOTAL (não parcial) sobre payment_id — diferente do
     * índice acima, que é parcial e sobre order_code. paymentId é um UUID
     * gerado uma vez por tentativa (CreatePaymentUseCase); a unicidade já é
     * garantida na prática pela aleatoriedade do UUID, então este índice é
     * defesa em profundidade (mesmo raciocínio de order_code_unique e
     * email_unique acima), não uma regra de negócio nova.
     *
     * Justificativa de performance para introduzir isso agora: até a Fase 1,
     * PaymentRepository.findByPaymentId() era exercitado quase só em teste —
     * a partir da Fase 2, é o caminho de consulta usado por TODO evento de
     * pagamento recebido via /internal/payments/{paymentId}/events, passando
     * a ser uma consulta de alta frequência. Sem este índice, cada chamada
     * faria collection scan.
     */
    private void ensurePaymentIdUniqueIndex() {
        mongoTemplate.indexOps(PAYMENTS_COLLECTION).ensureIndex(
                new Index().named("payment_id_unique").on(PAYMENT_ID_FIELD, org.springframework.data.domain.Sort.Direction.ASC).unique());
    }
}