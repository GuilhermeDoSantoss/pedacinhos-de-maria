package com.pedacinhodemaria.modules.payment.service;

import com.pedacinhodemaria.modules.payment.domain.ApplyEventResult;
import com.pedacinhodemaria.modules.payment.domain.Payment;
import com.pedacinhodemaria.modules.payment.domain.PaymentEvent;
import com.pedacinhodemaria.modules.payment.domain.PaymentStatus;
import com.pedacinhodemaria.modules.payment.repository.PaymentRepository;
import com.pedacinhodemaria.shared.exception.PaymentConcurrencyException;
import com.pedacinhodemaria.shared.exception.PaymentNotFoundException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

import java.util.Optional;

/**
 * Aplica um evento vindo do gateway/provider a um Payment existente.
 *
 * CONCORRÊNCIA — leia antes de alterar este arquivo:
 * Payment.apply(event) é puro em memória (lê o estado atual, decide,
 * muta). Um simples "buscar → aplicar → salvar" (repository.save()) é
 * vulnerável a lost update: duas chamadas concorrentes para o MESMO
 * paymentId (ex.: webhook duplicado processado por duas threads) podem
 * ambas ler o mesmo estado, aplicar em memória, e a segunda escrita
 * sobrescrever a primeira silenciosamente.
 *
 * Por isso a persistência aqui usa MongoTemplate.findAndReplace com uma
 * query que inclui o status ORIGINAL (antes de aplicar o evento) como
 * condição — o Mongo só substitui o documento se ele ainda estiver
 * exatamente naquele status. Se outra escrita concorrente já mudou o
 * status entre a leitura e a escrita, o replace não encontra o documento
 * (retorna vazio) e este método RETENTA do zero (nova leitura, já
 * refletindo a escrita concorrente) — no máximo MAX_ATTEMPTS vezes.
 *
 * Isso é a "menor solução segura de concorrência sem @Version" pedida na
 * revisão da Fase 1: não precisa de um campo de versão porque o próprio
 * status já serve como a condição de escrita otimista.
 *
 * RESSALVA DE COMPATIBILIDADE (não pude executar/compilar contra o
 * pom.xml real): uso a sobrecarga de 2 argumentos, findAndReplace(query,
 * replacement) — a collection é resolvida pela anotação
 * @Document("payments") em Payment, sem precisar informá-la aqui. Não
 * tenho 100% de certeza se, na versão do Spring Data MongoDB trazida pelo
 * spring-boot-starter-parent 3.3.4, o retorno é Optional<T> ou um T
 * anulável simples — escrevi para Optional<T>. Se o build falhar
 * exatamente nesta linha por incompatibilidade de tipo, troque
 * `Optional<Payment> replaced = ...` / `replaced.isPresent()` por
 * `Payment replaced = ...` / `replaced != null` — a lógica de retry
 * permanece idêntica, é só a forma de checar "encontrou ou não".
 *
 * NESTA FASE (sem integração com Order): só garante que o Payment reflete
 * o evento corretamente. A convergência "se PAID, confirmar o Order" fica
 * para a fase de integração — este use case só devolve o ApplyEventResult.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ProcessPaymentEventUseCase {

    private static final int MAX_ATTEMPTS = 3;

    private final PaymentRepository paymentRepository;
    private final MongoTemplate mongoTemplate;

    public ApplyEventResult execute(String paymentId, PaymentEvent event) {
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            Payment payment = paymentRepository.findByPaymentId(paymentId)
                    .orElseThrow(() -> new PaymentNotFoundException(paymentId));

            PaymentStatus statusBeforeApply = payment.getStatus();
            ApplyEventResult result = payment.apply(event);

            Query query = Query.query(Criteria.where("paymentId").is(paymentId)
                    .and("status").is(statusBeforeApply));

            Optional<Payment> replaced = mongoTemplate.findAndReplace(query, payment);

            if (replaced.isPresent()) {
                logResult(paymentId, event, result);
                return result;
            }

            log.debug("Corrida detectada ao processar evento {} do pagamento {} — tentativa {}/{}",
                    event.getProviderEventId(), paymentId, attempt, MAX_ATTEMPTS);
        }

        throw new PaymentConcurrencyException(paymentId);
    }

    private void logResult(String paymentId, PaymentEvent event, ApplyEventResult result) {
        if (result == ApplyEventResult.ANOMALY) {
            log.warn("ANOMALIA de pagamento: {} recebeu PAID após estado terminal — reviewRequired=true", paymentId);
        } else {
            log.info("Evento {} aplicado ao pagamento {} — resultado: {}", event.getProviderEventId(), paymentId, result);
        }
    }
}
