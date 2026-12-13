package com.pedacinhodemaria.modules.order.service;

import com.pedacinhodemaria.modules.order.domain.Order;
import com.pedacinhodemaria.modules.order.domain.WhatsAppOptOutSource;
import com.pedacinhodemaria.modules.order.repository.OrderRepository;
import com.pedacinhodemaria.shared.exception.OrderNotFoundException;
import com.pedacinhodemaria.shared.exception.PhoneNumberNotAvailableException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Clock;

/**
 * Revogação do consentimento por um funcionário autenticado (KITCHEN ou OWNER), quando o cliente pede ao
 * restaurante, pessoalmente ou por telefone, para não receber mais avisos. Vale para o número do pedido: novos
 * envios a ele ficam bloqueados em qualquer pedido. A prova da legitimidade é o login do funcionário, que fica
 * registrado; não existe endpoint público, então ninguém revoga o consentimento de outra pessoa só por saber o número.
 * O pedido de parar enviado pelo próprio cliente no WhatsApp é tratado pelo webhook.
 */
@Service
public class RevokeWhatsAppConsentUseCase {

    private static final Logger log = LoggerFactory.getLogger(RevokeWhatsAppConsentUseCase.class);

    private final OrderRepository orderRepository;
    private final WhatsAppOptOutStore optOutStore;
    private final PhoneNumberNormalizer phoneNumberNormalizer;
    private final Clock clock;

    public RevokeWhatsAppConsentUseCase(OrderRepository orderRepository, WhatsAppOptOutStore optOutStore,
                                        PhoneNumberNormalizer phoneNumberNormalizer, Clock clock) {
        this.orderRepository = orderRepository;
        this.optOutStore = optOutStore;
        this.phoneNumberNormalizer = phoneNumberNormalizer;
        this.clock = clock;
    }

    /** @param requestedBy funcionário autenticado que registrou a revogação */
    public void execute(String orderCode, String requestedBy) {
        Order order = orderRepository.findByOrderCode(orderCode)
                .orElseThrow(() -> new OrderNotFoundException(orderCode));

        String key;
        try {
            key = WhatsAppPhoneKey.fromNational(phoneNumberNormalizer.normalizeAndValidate(order.getPhoneNumber(), true));
        } catch (IllegalArgumentException ex) {
            throw new PhoneNumberNotAvailableException(orderCode);
        }
        if (key == null) {
            throw new PhoneNumberNotAvailableException(orderCode);
        }

        optOutStore.optOut(key, clock.instant(), WhatsAppOptOutSource.STAFF, requestedBy, orderCode);
        // a gravação guarda os valores originais; o log, só o código mascarado e o usuário saneado
        log.warn("WHATSAPP_OPT_OUT_RECORDED order={} source=STAFF recordedBy={}", WhatsAppLogFields.order(orderCode),
                WhatsAppLogFields.safe(requestedBy));
    }
}
