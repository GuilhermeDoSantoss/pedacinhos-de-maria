package com.pedacinhodemaria.modules.order.controller;

import com.pedacinhodemaria.shared.exception.BusinessException;
import com.pedacinhodemaria.shared.exception.OrderNotReadyForNotificationException;
import com.pedacinhodemaria.shared.exception.PhoneNumberNotAvailableException;
import com.pedacinhodemaria.shared.exception.ReadyNotificationConfirmationRequiredException;
import com.pedacinhodemaria.shared.exception.ReadyNotificationConflictException;
import com.pedacinhodemaria.shared.exception.ReadyNotificationNotRecordedException;
import com.pedacinhodemaria.shared.exception.WhatsAppConsentRequiredException;
import com.pedacinhodemaria.shared.exception.WhatsAppConsentRevokedException;
import org.junit.jupiter.api.Test;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.annotation.Order;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Contrato estrutural do advice restrito do WhatsApp e da exceção de transporte. Complementa (não substitui) os testes
 * MVC de WhatsAppErrorResponsesTest: escopo, precedência e tipos tratados por reflexão; a origem dos tipos de negócio,
 * por varredura do código-fonte como reforço.
 */
class WhatsAppExceptionOwnershipTest {

    private static final Set<Class<?>> HANDLED_BUSINESS = Set.of(OrderNotReadyForNotificationException.class,
            ReadyNotificationConflictException.class, ReadyNotificationConfirmationRequiredException.class,
            ReadyNotificationNotRecordedException.class, WhatsAppConsentRequiredException.class,
            WhatsAppConsentRevokedException.class, PhoneNumberNotAvailableException.class);

    private static final Set<String> ALLOWED_THROWERS = Set.of("SendOrderReadyWhatsAppMessageUseCase.java",
            "RevokeWhatsAppConsentUseCase.java");

    // ---------- escopo e precedência ----------

    @Test
    void theAdviceAppliesOnlyToTheTwoWhatsAppControllers() {
        RestControllerAdvice advice = AnnotatedElementUtils.findMergedAnnotation(WhatsAppErrorResponses.class,
                RestControllerAdvice.class);

        assertThat(advice).isNotNull();
        assertThat(advice.assignableTypes()).containsExactlyInAnyOrder(OrderController.class, WhatsAppConsentController.class);
        assertThat(advice.basePackages()).isEmpty();
        assertThat(advice.basePackageClasses()).isEmpty();
        assertThat(advice.annotations()).isEmpty();
    }

    @Test
    void itRunsOnlyOneStepAheadOfTheGlobalHandlerNeverWithMaximumPrecedence() {
        Order order = WhatsAppErrorResponses.class.getAnnotation(Order.class);

        assertThat(order).isNotNull();
        assertThat(order.value()).isEqualTo(Ordered.LOWEST_PRECEDENCE - 1).isNotEqualTo(Ordered.HIGHEST_PRECEDENCE);
        assertThat(com.pedacinhodemaria.shared.exception.GlobalExceptionHandler.class.getAnnotation(Order.class))
                .as("o global segue sem @Order, isto é, LOWEST_PRECEDENCE").isNull();
    }

    // ---------- tipos tratados ----------

    @Test
    void itHandlesExactlyTheSevenBusinessExceptionsAndTheTransportException() {
        Set<Class<?>> handled = new HashSet<>();
        for (Method method : WhatsAppErrorResponses.class.getDeclaredMethods()) {
            ExceptionHandler annotation = method.getAnnotation(ExceptionHandler.class);
            if (annotation != null) {
                handled.addAll(Arrays.asList(annotation.value()));
            }
        }
        Set<Class<?>> expected = new HashSet<>(HANDLED_BUSINESS);
        expected.add(WhatsAppEndpointFailureException.class);

        assertThat(handled).isEqualTo(expected);
        assertThat(handled).as("sem handler genérico").doesNotContain(Exception.class, RuntimeException.class,
                BusinessException.class, Throwable.class);
        assertThat(handled).allSatisfy(type -> assertThat(java.lang.reflect.Modifier.isAbstract(type.getModifiers())).isFalse());
    }

    // ---------- exceção de transporte ----------

    @Test
    void theTransportExceptionCarriesNoCauseNoStackAndNoDataFromTheOriginalFailure() {
        IllegalStateException original = new IllegalStateException("E11000 dup key: { _id: \"11987654321\" } PM-K7R2M9QX",
                new RuntimeException("cluster0.segredo.mongodb.net"));

        WhatsAppEndpointFailureException failure = WhatsAppEndpointFailureException.of("READY_MESSAGE", original);

        assertThat(failure.getCause()).isNull();
        assertThat(failure.getSuppressed()).isEmpty();
        assertThat(failure.getStackTrace()).isEmpty();
        assertThat(failure.getMessage()).isEqualTo(WhatsAppEndpointFailureException.MESSAGE);
        assertThat(failure.endpoint()).isEqualTo("READY_MESSAGE");
        assertThat(failure.errorType()).startsWith("IllegalStateException@WhatsAppExceptionOwnershipTest.");
        assertThat(failure.toString() + failure.errorType() + failure.endpoint()).doesNotContain("11987654321")
                .doesNotContain("PM-K7R2M9QX").doesNotContain("E11000").doesNotContain("cluster0");
        failure.addSuppressed(new RuntimeException("x"));
        assertThat(failure.getSuppressed()).as("supressão desligada").isEmpty();
    }

    @Test
    void theTransportExceptionCanOnlyBeCreatedFromAThrowableNeverFromArbitraryText() {
        assertThat(WhatsAppEndpointFailureException.class.getConstructors()).as("nenhum construtor público").isEmpty();
        for (java.lang.reflect.Constructor<?> constructor : WhatsAppEndpointFailureException.class.getDeclaredConstructors()) {
            assertThat(java.lang.reflect.Modifier.isPrivate(constructor.getModifiers())).as(constructor.toString()).isTrue();
        }
        for (Method method : WhatsAppEndpointFailureException.class.getDeclaredMethods()) {
            if (java.lang.reflect.Modifier.isStatic(method.getModifiers())
                    && method.getReturnType().isAssignableFrom(WhatsAppEndpointFailureException.class)
                    && !java.lang.reflect.Modifier.isPrivate(method.getModifiers())) {
                assertThat(method.getParameterTypes()).as("fábricas aceitam o nome do endpoint e uma falha, nunca texto livre")
                        .containsAnyOf(Throwable.class, RuntimeException.class);
                assertThat(Arrays.stream(method.getParameterTypes()).filter(String.class::equals).count()).isLessThanOrEqualTo(1);
            }
        }
    }

    @Test
    void anEndpointNameOutsideTheFixedFormatBecomesUnknownAndAMissingFailureIsAbsent() {
        assertThat(WhatsAppEndpointFailureException.of("ready-message\r\nFAKE", null).endpoint())
                .isEqualTo(WhatsAppEndpointFailureException.UNKNOWN_ENDPOINT);
        assertThat(WhatsAppEndpointFailureException.of("READY_MESSAGE 11987654321", null).endpoint())
                .isEqualTo(WhatsAppEndpointFailureException.UNKNOWN_ENDPOINT);
        assertThat(WhatsAppEndpointFailureException.of(null, null).endpoint())
                .isEqualTo(WhatsAppEndpointFailureException.UNKNOWN_ENDPOINT);
        assertThat(WhatsAppEndpointFailureException.of("OPT_OUT", null).errorType()).isEqualTo("-");
    }

    @Test
    void sensitiveTextInTheMessageAndInTheWholeCauseChainNeverReachesTheTransportException() {
        String phone = "11987654321";
        String waId = "5511987654321";
        String wamid = "wamid.HBgNNTUxMTk4NzY1NDMyMRUCABIYFDNBRkFLRUZBS0VGQUtFRkFLRQA=";
        String token = "TOKEN-FICTICIO-0123456789";
        RuntimeException deepest = new RuntimeException("Bearer " + token + " {\"body\":\"PARAR\"} " + waId);
        IllegalStateException original = new IllegalStateException("E11000 dup key: { _id: \"" + phone + "\" } PM-K7R2M9QX\r\nFAKE",
                new IllegalArgumentException("cluster0.segredo.mongodb.net " + wamid, deepest));
        original.addSuppressed(new RuntimeException("suprimida " + phone));

        WhatsAppEndpointFailureException failure = WhatsAppEndpointFailureException.of("READY_MESSAGE", original);

        String everything = failure.getMessage() + failure + failure.endpoint() + failure.errorType()
                + Arrays.toString(failure.getStackTrace()) + Arrays.toString(failure.getSuppressed());
        for (String sensitive : new String[]{phone, waId, wamid, token, "PARAR", "PM-K7R2M9QX", "E11000", "cluster0",
                "segredo", "Bearer", "\r", "\n", "IllegalArgumentException", "suprimida"}) {
            assertThat(everything).as("sentinela %d caracteres", sensitive.length()).doesNotContain(sensitive);
        }
        assertThat(failure.getCause()).isNull();
        assertThat(failure.errorType()).matches("IllegalStateException@[A-Za-z0-9_$]+\\.[A-Za-z0-9_$]+:\\d+");
    }

    // ---------- reforço: quem constrói os tipos tratados ----------

    @Test
    void theHandledBusinessExceptionsAreOnlyCreatedByTheWhatsAppUseCases() throws IOException {
        Set<String> offenders = new TreeSet<>();
        List<Path> sources;
        try (Stream<Path> files = Files.walk(Path.of("src", "main", "java"))) {
            sources = files.filter(path -> path.toString().endsWith(".java")).toList();
        }
        assertThat(sources).as("código-fonte disponível para a varredura").isNotEmpty();
        for (Path source : sources) {
            String text = Files.readString(source);
            for (Class<?> type : HANDLED_BUSINESS) {
                if (text.contains("new " + type.getSimpleName() + "(")
                        && !ALLOWED_THROWERS.contains(source.getFileName().toString())) {
                    offenders.add(source.getFileName() + " -> " + type.getSimpleName());
                }
            }
        }
        assertThat(offenders).isEmpty();
    }
}
