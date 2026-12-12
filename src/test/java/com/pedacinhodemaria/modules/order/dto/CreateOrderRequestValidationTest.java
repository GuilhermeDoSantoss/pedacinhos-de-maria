package com.pedacinhodemaria.modules.order.dto;

import com.pedacinhodemaria.modules.order.domain.OrderType;
import com.pedacinhodemaria.modules.order.domain.PaymentMethod;
import com.pedacinhodemaria.modules.order.domain.PaymentMode;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;

import java.time.LocalTime;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * S38 P3 — limites de entrada de CreateOrderRequest. Os tetos limitam o TRABALHO por requisição
 * (cada id vira consulta ao cardápio) e não representam regra de negócio: ficam bem acima de
 * qualquer pedido real (um prato, um acompanhamento, poucos extras e bebidas). Regras de domínio
 * (prato existe, horário viável, telefone válido) continuam no CreateOrderUseCase.
 */
class CreateOrderRequestValidationTest {

    private static final Validator VALIDATOR = Validation.buildDefaultValidatorFactory().getValidator();

    private static List<String> ids(int count) {
        return IntStream.range(0, count).mapToObj(i -> "id-" + i).toList();
    }

    private static CreateOrderRequest order(String mealId, String sideDishId, List<String> extras,
                                            List<String> drinks, String phone) {
        return new CreateOrderRequest("Maria Silva", mealId, sideDishId, extras, drinks,
                LocalTime.of(12, 30), OrderType.DINE_IN, null, PaymentMethod.PIX, "sem cebola", phone,
                PaymentMode.AT_COUNTER);
    }

    private static boolean hasViolationOn(Set<ConstraintViolation<CreateOrderRequest>> violations, String property) {
        return violations.stream().anyMatch(v -> v.getPropertyPath().toString().startsWith(property));
    }

    @Test
    void pedidoRealisticoPassa() {
        assertThat(VALIDATOR.validate(order("meal-1", "side-1", ids(3), ids(2), "(21) 99999-9999"))).isEmpty();
    }

    @Test
    void pedidoSemListasOuTelefoneContinuaValido() {
        assertThat(VALIDATOR.validate(order("meal-1", null, null, null, null))).isEmpty();
        assertThat(VALIDATOR.validate(order("meal-1", null, Collections.emptyList(), Collections.emptyList(), null))).isEmpty();
    }

    @Test
    void identificadoresDeUmMongoObjectIdEDeUmUuidCabem() {
        assertThat(VALIDATOR.validate(order("507f1f77bcf86cd799439011", "123e4567-e89b-12d3-a456-426614174000", null, null, null))).isEmpty();
    }

    @Test
    void listasDeAte20ItensPassamEAcimaDisso21Falha() {
        assertThat(VALIDATOR.validate(order("meal-1", null, ids(20), ids(20), null))).isEmpty();

        Set<ConstraintViolation<CreateOrderRequest>> extras = VALIDATOR.validate(order("meal-1", null, ids(21), null, null));
        Set<ConstraintViolation<CreateOrderRequest>> drinks = VALIDATOR.validate(order("meal-1", null, null, ids(21), null));

        assertThat(hasViolationOn(extras, "extraIds")).isTrue();
        assertThat(hasViolationOn(drinks, "drinkIds")).isTrue();
    }

    @Test
    void identificadorDeItemDe64CaracteresPassaEDe65Falha() {
        assertThat(VALIDATOR.validate(order("m".repeat(64), "s".repeat(64), List.of("e".repeat(64)), List.of("d".repeat(64)), null))).isEmpty();

        assertThat(hasViolationOn(VALIDATOR.validate(order("m".repeat(65), null, null, null, null)), "mealId")).isTrue();
        assertThat(hasViolationOn(VALIDATOR.validate(order("meal-1", "s".repeat(65), null, null, null)), "sideDishId")).isTrue();
        assertThat(hasViolationOn(VALIDATOR.validate(order("meal-1", null, List.of("e".repeat(65)), null, null)), "extraIds")).isTrue();
        assertThat(hasViolationOn(VALIDATOR.validate(order("meal-1", null, null, List.of("d".repeat(65)), null)), "drinkIds")).isTrue();
    }

    @Test
    void telefoneDe20CaracteresPassaEDe21Falha() {
        assertThat(VALIDATOR.validate(order("meal-1", null, null, null, "1".repeat(20)))).isEmpty();
        assertThat(hasViolationOn(VALIDATOR.validate(order("meal-1", null, null, null, "1".repeat(21))), "phoneNumber")).isTrue();
    }

    @Test
    void ambosOsFormatosDeTelefoneAceitosPeloDominioCabemNoLimite() {
        assertThat(VALIDATOR.validate(order("meal-1", null, null, null, "(21) 99999-9999"))).isEmpty();
        assertThat(VALIDATOR.validate(order("meal-1", null, null, null, "21999999999"))).isEmpty();
    }

    @Test
    void limitesAntigosContinuamValendo() {
        CreateOrderRequest longName = new CreateOrderRequest("n".repeat(61), "meal-1", null, null, null,
                LocalTime.of(12, 30), OrderType.DINE_IN, null, PaymentMethod.PIX, null, null, PaymentMode.AT_COUNTER);
        CreateOrderRequest longObservation = new CreateOrderRequest("Maria Silva", "meal-1", null, null, null,
                LocalTime.of(12, 30), OrderType.DINE_IN, null, PaymentMethod.PIX, "o".repeat(141), null, PaymentMode.AT_COUNTER);

        assertThat(hasViolationOn(VALIDATOR.validate(longName), "customerName")).isTrue();
        assertThat(hasViolationOn(VALIDATOR.validate(longObservation), "observation")).isTrue();
        assertThat(hasViolationOn(VALIDATOR.validate(order("", null, null, null, null)), "mealId")).isTrue();
    }
}
