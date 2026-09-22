package com.pedacinhodemaria.modules.payment.domain;

import java.util.EnumSet;
import java.util.Set;

/**
 * Estados financeiros de uma tentativa de pagamento.
 *
 * Mesma técnica de OrderStatus: a máquina de estados vive no próprio enum,
 * não dispersa em ifs pelo service.
 *
 * Fluxo normal: CREATED → PENDING → PAID.
 * Estados finais "normais": FAILED, EXPIRED, CANCELLED, REFUNDED.
 *
 * IMPORTANTE: um estado final "normal" (FAILED/EXPIRED/CANCELLED) ainda
 * pode receber PAID depois — não porque a transição seja "válida" no
 * sentido de fluxo esperado, mas porque um pagamento real confirmado pelo
 * provider é um fato externo que não pode ser ignorado (ver Payment.apply(),
 * que trata esse caso como ANOMALY/reviewRequired, não como transição
 * comum da máquina de estados).
 */
public enum PaymentStatus {
    CREATED {
        @Override
        public Set<PaymentStatus> allowedNextStates() {
            return EnumSet.of(PENDING, FAILED, CANCELLED);
        }
    },
    PENDING {
        @Override
        public Set<PaymentStatus> allowedNextStates() {
            return EnumSet.of(PAID, FAILED, EXPIRED, CANCELLED);
        }
    },
    PAID {
        @Override
        public Set<PaymentStatus> allowedNextStates() {
            return EnumSet.of(REFUNDED);
        }
    },
    FAILED {
        @Override
        public Set<PaymentStatus> allowedNextStates() {
            return EnumSet.noneOf(PaymentStatus.class);
        }
    },
    EXPIRED {
        @Override
        public Set<PaymentStatus> allowedNextStates() {
            return EnumSet.noneOf(PaymentStatus.class);
        }
    },
    CANCELLED {
        @Override
        public Set<PaymentStatus> allowedNextStates() {
            return EnumSet.noneOf(PaymentStatus.class);
        }
    },
    REFUNDED {
        @Override
        public Set<PaymentStatus> allowedNextStates() {
            return EnumSet.noneOf(PaymentStatus.class);
        }
    };

    public abstract Set<PaymentStatus> allowedNextStates();

    public boolean canTransitionTo(PaymentStatus target) {
        return allowedNextStates().contains(target);
    }

    /**
     * Estados em que existe no máximo UMA tentativa ativa por pedido — usado
     * pelo índice único parcial no Mongo (ver MongoIndexInitializer) para
     * impedir dois pagamentos concorrentes para o mesmo Order, sem precisar
     * de um campo booleano `active` redundante com o próprio status.
     */
    public static Set<PaymentStatus> activeStates() {
        return EnumSet.of(CREATED, PENDING);
    }

    public boolean isActive() {
        return activeStates().contains(this);
    }

    public boolean isTerminal() {
        return allowedNextStates().isEmpty();
    }
}
