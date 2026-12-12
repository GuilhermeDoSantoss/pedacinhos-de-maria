package com.pedacinhodemaria;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

// S35: sobe o contexto completo (inicializadores de Mongo). Só roda no CI, contra MongoDB descartável.
@Tag("mongo-integration")
@SpringBootTest
@ActiveProfiles("test")
class PedacinhoBackendApplicationTests {

	@Test
	void contextLoads() {
	}

}
