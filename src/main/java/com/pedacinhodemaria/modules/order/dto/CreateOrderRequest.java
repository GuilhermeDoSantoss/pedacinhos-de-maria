package com.pedacinhodemaria.modules.order.dto;

import com.pedacinhodemaria.modules.order.domain.OrderType;
import com.pedacinhodemaria.modules.order.domain.PaymentMethod;
import com.pedacinhodemaria.modules.order.domain.PaymentMode;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.LocalTime;
import java.util.List;

/**
 * Payload de criação de pedido enviado pelo Customer App.
 *
 * Todas as validações de formato (tamanho, obrigatoriedade) ficam em Bean
 * Validation, executadas antes do request chegar ao use case — assim o
 * CreateOrderUseCase só trata regras de NEGÓCIO (prato existe? horário é
 * viável dentro do expediente?), nunca validação de formato de campo.
 *
 * "Horário no passado" fica aqui e não em Bean Validation porque depende de
 * comparar com `LocalTime.now()` no momento da validação — regra dinâmica,
 * não uma restrição estática do formato do campo.
 *
 * `needsDisposableCutlery` é opcional (Boolean, não boolean) porque só se
 * aplica quando orderType é TAKEAWAY — enviar null para DINE_IN é esperado,
 * não um erro. O use case normaliza essa relação (ver
 * CreateOrderUseCase.validateAndNormalizeCutlery).
 */
public record CreateOrderRequest(

        @NotBlank(message = "Nome é obrigatório")
        @Size(min = 2, max = 60, message = "Nome deve ter entre 2 e 60 caracteres")
        String customerName,

        @NotBlank(message = "Selecione um prato")
        @Size(max = 64, message = "Identificador do prato inválido")
        String mealId,

        @Size(max = 64, message = "Identificador do acompanhamento inválido")
        String sideDishId,

        /**
         * Lista de ids de extras — opcional de verdade (cliente pode não
         * querer nenhum), então não leva @NotNull. CreateOrderUseCase trata
         * null como lista vazia, nunca como erro de validação.
         */
        @Size(max = 20, message = "Selecione no máximo 20 extras")
        List<@Size(max = 64, message = "Identificador de extra inválido") String> extraIds,

        /** Mesmo tratamento de extraIds: opcional, null vira lista vazia no use case. */
        @Size(max = 20, message = "Selecione no máximo 20 bebidas")
        List<@Size(max = 64, message = "Identificador de bebida inválido") String> drinkIds,

        @NotNull(message = "Horário de retirada é obrigatório")
        LocalTime pickupTime,

        @NotNull(message = "Escolha se o pedido é para consumir no local ou para viagem")
        OrderType orderType,

        Boolean needsDisposableCutlery,

        @NotNull(message = "Forma de pagamento é obrigatória")
        PaymentMethod paymentMethod,

        @Size(max = 140, message = "Observação deve ter no máximo 140 caracteres")
        String observation,

        @Schema(description = "Telefone do cliente para pedidos para viagem; aceito no formato (21) 99999-9999 ou 21999999999", example = "21999999999")
        @Size(max = 20, message = "Telefone deve ter no máximo 20 caracteres")
        String phoneNumber,

        @Schema(description = "Onde o cliente paga; ausente equivale a AT_COUNTER. ONLINE exige paymentMethod PIX.", example = "AT_COUNTER")
        PaymentMode paymentMode,

        @Schema(description = "O cliente marcou, de forma explícita, que quer um aviso por WhatsApp quando o pedido estiver pronto. "
                + "Só o literal true autoriza; ausente, false ou qualquer outro valor significa que não autorizou. "
                + "Só vale em pedido para viagem com telefone.", example = "true")
        @JsonDeserialize(using = StrictBooleanDeserializer.class)
        Boolean whatsappOptIn,

        @Schema(description = "Versão do texto de autorização exibido ao cliente (ex.: v1). Versão desconhecida, ausente ou "
                + "malformada significa que não há autorização válida; nunca impede o pedido.", example = "v1")
        @JsonDeserialize(using = ConsentTextVersionDeserializer.class)
        String whatsappConsentTextVersion
) {

    /** Compatível com chamadores anteriores ao consentimento: sem autorização de WhatsApp. */
    public CreateOrderRequest(String customerName, String mealId, String sideDishId, List<String> extraIds,
                              List<String> drinkIds, LocalTime pickupTime, OrderType orderType,
                              Boolean needsDisposableCutlery, PaymentMethod paymentMethod, String observation,
                              String phoneNumber, PaymentMode paymentMode) {
        this(customerName, mealId, sideDishId, extraIds, drinkIds, pickupTime, orderType,
                needsDisposableCutlery, paymentMethod, observation, phoneNumber, paymentMode, null, null);
    }

    /** Compatível com chamadores anteriores ao paymentMode: ausente equivale a AT_COUNTER. */
    public CreateOrderRequest(String customerName, String mealId, String sideDishId, List<String> extraIds,
                              List<String> drinkIds, LocalTime pickupTime, OrderType orderType,
                              Boolean needsDisposableCutlery, PaymentMethod paymentMethod, String observation,
                              String phoneNumber) {
        this(customerName, mealId, sideDishId, extraIds, drinkIds, pickupTime, orderType,
                needsDisposableCutlery, paymentMethod, observation, phoneNumber, null);
    }
}
