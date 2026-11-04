package com.pedacinhodemaria.modules.auth.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Payload de login. Sem validação de tamanho de senha aqui — diferente de
 * RegisterRequest, não faz sentido rejeitar "senha curta" no login: a
 * senha já existe no banco com o formato que tinha quando foi cadastrada.
 */
public record LoginRequest(

        @NotBlank(message = "E-mail é obrigatório")
        @Email(message = "E-mail em formato inválido")
        @Size(max = 254, message = "E-mail deve ter no máximo 254 caracteres")
        String email,

        @NotBlank(message = "Senha é obrigatória")
        @Size(max = 1024, message = "Senha deve ter no máximo 1024 caracteres")
        String password
) {
}