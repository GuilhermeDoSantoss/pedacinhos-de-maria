package com.pedacinhodemaria.config;

import com.pedacinhodemaria.modules.menu.domain.Meal;
import com.pedacinhodemaria.modules.menu.repository.MealRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * O cardápio inicial (banco vazio, ex. um ambiente de homologação novo) só pode apontar para imagens que o Customer
 * App publica de fato; sem foto, a URL fica vazia e o app mostra o placeholder, sem gerar 404.
 */
class MealDataInitializerImagesTest {

    private static final Path CUSTOMER_APP = Path.of("pedacinho-frontend", "customer-app");

    @Test
    @SuppressWarnings("unchecked")
    void todaImagemDoCardapioInicialExisteNoCustomerApp() {
        MealRepository repository = mock(MealRepository.class);
        when(repository.count()).thenReturn(0L);

        new MealDataInitializer(repository).run(null);

        ArgumentCaptor<List<Meal>> saved = ArgumentCaptor.forClass(List.class);
        verify(repository).saveAll(saved.capture());
        assertThat(saved.getValue()).isNotEmpty();
        for (Meal meal : saved.getValue()) {
            String url = meal.getImageUrl();
            if (url == null) {
                continue;
            }
            assertThat(url).as("URL relativa ao Customer App: " + meal.getName()).doesNotStartWith("/").doesNotContain("://");
            assertThat(Files.isRegularFile(CUSTOMER_APP.resolve(url))).as("arquivo de " + meal.getName() + ": " + url).isTrue();
        }
    }
}
