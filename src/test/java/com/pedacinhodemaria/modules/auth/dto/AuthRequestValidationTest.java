package com.pedacinhodemaria.modules.auth.dto;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.constraints.Size;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * S38 P3 — limites de tamanho nos DTOs públicos de autenticação. Usa o Validator real do
 * Bean Validation; as regras de domínio (existência da conta, aprovação) não são tocadas.
 *
 * Decisão sobre a senha de LOGIN: NÃO se aplica @Size(max = 72). O BCrypt só considera os
 * primeiros 72 BYTES, e senhas já gravadas podem ter sido criadas por caminhos sem essa regra
 * (por exemplo a senha do dono vinda da configuração), então um teto de 72 poderia trancar
 * contas existentes. O limite escolhido (1024) só impede entradas absurdas e é coerente com o
 * limite de corpo da rota de login (8 KiB).
 */
class AuthRequestValidationTest {

    private static final Validator VALIDATOR = Validation.buildDefaultValidatorFactory().getValidator();

    /** E-mail sintaticamente válido (local 64, domínio com rótulos de até 63) com exatamente totalLength caracteres. */
    private static String emailWithLength(int totalLength) {
        String local = "a".repeat(64);
        int domainLength = totalLength - local.length() - 1;
        int lastLabel = domainLength - 63 - 1 - 63 - 1;
        return local + "@" + "b".repeat(63) + "." + "b".repeat(63) + "." + "b".repeat(lastLabel);
    }

    @Test
    void emailDeTeste254ESeuVizinhoTemOsTamanhosEsperados() {
        assertThat(emailWithLength(254)).hasSize(254);
        assertThat(emailWithLength(255)).hasSize(255);
    }

    @Test
    void loginValidoPassa() {
        assertThat(VALIDATOR.validate(new LoginRequest("staff@restaurante.com", "senha-segura-123"))).isEmpty();
    }

    @Test
    void loginComEmailDe254CaracteresNaoViolaOLimiteDeTamanho() {
        Set<ConstraintViolation<LoginRequest>> violations =
                VALIDATOR.validate(new LoginRequest(emailWithLength(254), "senha"));

        assertThat(sizeViolationsOn(violations, "email")).isEmpty();
    }

    @Test
    void loginComEmailDe255CaracteresViolaOLimiteDeTamanho() {
        Set<ConstraintViolation<LoginRequest>> violations =
                VALIDATOR.validate(new LoginRequest(emailWithLength(255), "senha"));

        assertThat(sizeViolationsOn(violations, "email")).hasSize(1);
    }

    @Test
    void loginComSenhaDe1024CaracteresPassaEDe1025Falha() {
        assertThat(VALIDATOR.validate(new LoginRequest("a@b.com", "x".repeat(1024)))).isEmpty();

        Set<ConstraintViolation<LoginRequest>> violations =
                VALIDATOR.validate(new LoginRequest("a@b.com", "x".repeat(1025)));
        assertThat(sizeViolationsOn(violations, "password")).hasSize(1);
    }

    @Test
    void loginAceitaSenhaAcimaDe72CaracteresParaNaoTrancarContasExistentes() {
        assertThat(VALIDATOR.validate(new LoginRequest("dono@restaurante.com", "p".repeat(100)))).isEmpty();
    }

    @Test
    void loginContinuaExigindoEmailESenha() {
        assertThat(VALIDATOR.validate(new LoginRequest("", ""))).hasSize(2); // e-mail em branco e senha em branco (@Email aceita vazio)
    }

    @Test
    void cadastroValidoPassaEMantemOLimiteAntigoDeSenhaDe72() {
        assertThat(VALIDATOR.validate(new RegisterRequest("Maria Silva", "maria@restaurante.com", "x".repeat(72)))).isEmpty();
        assertThat(VALIDATOR.validate(new RegisterRequest("Maria Silva", "maria@restaurante.com", "x".repeat(73)))).isNotEmpty();
    }

    @Test
    void cadastroComEmailDe255CaracteresViolaOLimiteDeTamanho() {
        Set<ConstraintViolation<RegisterRequest>> ok =
                VALIDATOR.validate(new RegisterRequest("Maria Silva", emailWithLength(254), "senha-segura-1"));
        Set<ConstraintViolation<RegisterRequest>> tooLong =
                VALIDATOR.validate(new RegisterRequest("Maria Silva", emailWithLength(255), "senha-segura-1"));

        assertThat(sizeViolationsOn(ok, "email")).isEmpty();
        assertThat(sizeViolationsOn(tooLong, "email")).hasSize(1);
    }

    private static <T> Set<ConstraintViolation<T>> sizeViolationsOn(Set<ConstraintViolation<T>> violations, String property) {
        return violations.stream()
                .filter(v -> v.getPropertyPath().toString().equals(property))
                .filter(v -> v.getConstraintDescriptor().getAnnotation().annotationType() == Size.class)
                .collect(java.util.stream.Collectors.toSet());
    }
}
