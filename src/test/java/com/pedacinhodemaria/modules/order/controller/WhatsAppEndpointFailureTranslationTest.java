package com.pedacinhodemaria.modules.order.controller;

import com.pedacinhodemaria.shared.exception.OrderNotFoundException;
import com.pedacinhodemaria.shared.exception.ReadyNotificationConflictException;
import com.pedacinhodemaria.shared.exception.WhatsAppMessageRejectedException;
import com.pedacinhodemaria.shared.exception.WhatsAppResultUnknownException;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.TypeMismatchException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.mock.http.MockHttpInputMessage;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.InsufficientAuthenticationException;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.server.ResponseStatusException;

import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Regra de conversão dos endpoints do WhatsApp (fail-closed): só falhas sem contrato HTTP próprio viram
 * WhatsAppEndpointFailureException; as que já têm tratamento deliberado voltam como a MESMA instância.
 */
class WhatsAppEndpointFailureTranslationTest {

    private static final String SENSITIVE = "E11000 dup key: { _id: \"11987654321\" } PM-K7R2M9QX cluster0.segredo";

    static Stream<RuntimeException> exceptionsWithTheirOwnHttpContract() {
        return Stream.of(
                new ReadyNotificationConflictException("PM-K7R2M9QX"),
                new OrderNotFoundException("PM-K7R2M9QX"),
                new WhatsAppMessageRejectedException("131026"),
                new WhatsAppResultUnknownException("TIMEOUT", true),
                new AccessDeniedException("negado"),
                new BadCredentialsException("credenciais"),
                new InsufficientAuthenticationException("sem autenticação"),
                new ResponseStatusException(HttpStatus.CONFLICT, "conflito deliberado"),
                new ErrorResponseException(HttpStatus.UNPROCESSABLE_ENTITY),
                new HttpMessageNotReadableException("corpo inválido", new MockHttpInputMessage(new byte[0])),
                new TypeMismatchException("abc", Integer.class),
                WhatsAppEndpointFailureException.of("READY_MESSAGE", new IllegalStateException(SENSITIVE)));
    }

    static Stream<RuntimeException> infrastructureFailures() {
        return Stream.of(
                new IllegalStateException(SENSITIVE, new RuntimeException(SENSITIVE)),
                new DataAccessResourceFailureException(SENSITIVE),
                new DuplicateKeyException(SENSITIVE),
                new NullPointerException(SENSITIVE),
                new UnsupportedOperationException(SENSITIVE));
    }

    @ParameterizedTest
    @MethodSource("exceptionsWithTheirOwnHttpContract")
    void exceptionsWithTheirOwnHttpContractAreReturnedUnchanged(RuntimeException failure) {
        assertThat(WhatsAppEndpointFailureException.translate("READY_MESSAGE", failure)).isSameAs(failure);
    }

    @ParameterizedTest
    @MethodSource("infrastructureFailures")
    void infrastructureFailuresBecomeTheTransportExceptionWithoutTheOriginal(RuntimeException failure) {
        RuntimeException translated = WhatsAppEndpointFailureException.translate("OPT_OUT", failure);

        assertThat(translated).isInstanceOf(WhatsAppEndpointFailureException.class).isNotSameAs(failure);
        WhatsAppEndpointFailureException transport = (WhatsAppEndpointFailureException) translated;
        assertThat(transport.endpoint()).isEqualTo("OPT_OUT");
        assertThat(transport.errorType()).startsWith(failure.getClass().getSimpleName() + "@");
        assertThat(transport.getCause()).isNull();
        assertThat(transport.toString() + transport.errorType()).doesNotContain("11987654321").doesNotContain("PM-K7R2M9QX")
                .doesNotContain("E11000").doesNotContain("cluster0");
    }
}
