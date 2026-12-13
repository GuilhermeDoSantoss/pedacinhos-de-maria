# Plano — HMAC v2 entre Consumer Lambda e backend (deploy coordenado, NÃO executado)

## Problema

Hoje a Consumer Lambda assina `HMAC-SHA256(segredo, "{X-Timestamp}.{corpo}")` (`consumer-lambda/src/hmacSigner.ts`) e o
backend confere o mesmo formato (`HmacSignatureVerifier`). O `paymentId` vai só no caminho
`/internal/payments/{paymentId}/events` e o método não entra na assinatura.

Quem capturasse uma requisição assinada poderia reenviá-la, dentro da janela de ±60 s, para outro `paymentId`.

**Severidade baixa.** A captura exige estar dentro do TLS entre a AWS e o Render. Além disso, o backend:
- deduplica eventos por `providerEventId`;
- consulta a OpenPix e confere o `correlationID` antes de mudar qualquer estado.

## Por que não foi corrigido na Fase 1

A mudança altera o contrato das duas pontas. Se o backend passar a exigir o formato novo antes da Lambda, todos os
eventos de pagamento são recusados (401), vão para retentativa e terminam na DLQ. Exige deploy coordenado em produção.

## Formato proposto (v2)

```
X-Signature-Version: 2
X-Timestamp: <epoch s>
X-Signature: hex(HMAC-SHA256(segredo, "v2\n" + METHOD + "\n" + PATH + "\n" + timestamp + "\n" + corpo))
```

`PATH` é o caminho decodificado da requisição, igual ao que o filtro já usa (`RequestPaths.of`), sem query string.

## Migração em 3 etapas (cada uma é um deploy separado)

| Etapa | Mudança | Deploy | Validação | Rollback |
|---|---|---|---|---|
| 1 | Backend aceita **v1 e v2**: com `X-Signature-Version: 2` confere o formato v2; sem o cabeçalho, confere o v1. Log `HMAC_VERSION v=1/2`. | Render | Testes unitários das duas versões; em produção, logs só com `v=1` (a Lambda ainda é v1) | Reimplantar o deploy anterior do Render |
| 2 | Lambda passa a enviar v2 | `sam deploy` | Logs do backend só com `v=2`; alarme `ConsumerHmacRejectedAlarm` sem disparo; um pagamento de homologação ponta a ponta | `sam deploy` da versão anterior (o backend ainda aceita v1) |
| 3 | Backend recusa v1 (propriedade `app.internal.hmac-accept-v1=false`, padrão `true` até aqui) | Render (só a variável) | 24 h sem `v=1` antes de desligar; alarme sem disparo | Voltar a variável para `true` |

## Testes necessários

- **Backend:**
  - v2 válida → 200;
  - v2 com caminho trocado → 401;
  - v2 com método trocado → 401;
  - v1 aceito só com a flag ligada;
  - cabeçalho de versão desconhecido → 401;
  - os testes de transporte e de limite de corpo existentes, com as duas versões.
- **Lambda:**
  - vetor de teste fixo compartilhado com o Java (mesma entrada → mesma assinatura), para impedir divergência
    de canonicalização.

## Opcional na mesma janela

Cache curto (60 s, limitado em tamanho) das assinaturas já vistas, para recusar o reenvio exato dentro da janela. Hoje o
reenvio exato já termina em `DUPLICATE`; o cache só evita a consulta extra à OpenPix.
