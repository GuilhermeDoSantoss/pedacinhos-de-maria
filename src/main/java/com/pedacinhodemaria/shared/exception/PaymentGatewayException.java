package com.pedacinhodemaria.modules.payment.gateway;

import com.pedacinhodemaria.shared.exception.BusinessException;

/**
 * Base para falhas de comunicação com um PaymentGateway real — nunca
 * lançada pelo FakePaymentGateway, que não fala com nenhum serviço
 * externo.
 *
 * Estende BusinessException (não uma hierarquia paralela) para reaproveitar
 * o GlobalExceptionHandler já existente — mesmo formato de ApiError que
 * qualquer outra exceção de negócio do sistema, sem precisar de um
 * caminho de tratamento de exceção novo em nenhum controller.
 *
 * CreatePaymentUseCase não captura nenhuma subclasse desta exceção
 * explicitamente — a propagação automática até o GlobalExceptionHandler é
 * suficiente nesta fase; introduzir retry/fallback fica para quando isso
 * for realmente necessário, não especulativamente agora.
 */
public abstract class PaymentGatewayException extends BusinessException {
    protected PaymentGatewayException(String message) {
        super(message);
    }
}