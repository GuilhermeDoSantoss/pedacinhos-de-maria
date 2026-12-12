package com.pedacinhodemaria.modules.payment.repository;

import org.springframework.data.mongodb.core.query.Criteria;

/**
 * Condição de versão para escritas que substituem o documento Payment inteiro. Documentos anteriores ao
 * campo `revision` não o têm e contam como versão 0.
 */
public final class PaymentVersionGuard {

    private PaymentVersionGuard() {
    }

    public static Criteria revisionIs(long revision) {
        if (revision == 0L) {
            return new Criteria().orOperator(
                    Criteria.where("revision").is(0L),
                    Criteria.where("revision").exists(false));
        }
        return Criteria.where("revision").is(revision);
    }
}
