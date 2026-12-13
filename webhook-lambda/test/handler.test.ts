import { createSign, generateKeyPairSync, KeyObject } from "crypto";
import type { APIGatewayProxyEventV2 } from "aws-lambda";

jest.mock("../src/sqsPublisher", () => ({ publishPaymentEvent: jest.fn() }));

import { publishPaymentEvent } from "../src/sqsPublisher";
import { handler } from "../src/handler";

// Chaves fictícias, geradas só para estes testes.
const provider = generateKeyPairSync("rsa", { modulusLength: 2048 });
const attacker = generateKeyPairSync("rsa", { modulusLength: 2048 });
const base64Pem = (key: KeyObject) => Buffer.from(key.export({ type: "spki", format: "pem" }).toString()).toString("base64");
const sign = (body: Buffer, key: KeyObject = provider.privateKey) => createSign("sha256").update(body).end().sign(key, "base64");

const PUBLIC_KEY = base64Pem(provider.publicKey);
const QUEUE_URL = "https://sqs.us-east-1.amazonaws.com/123456789012/payment-events";
const PAYMENT_ID = "5c1e9e2a-6b3e-4b9b-9c3a-1a2b3c4d5e6f";
const SENSITIVE = ["Cliente Fictício", "11999990000", "12345678909", "br.gov.bcb.pix-FICTICIO", "cliente@exemplo.invalid"];

const payload = (event = "OPENPIX:CHARGE_COMPLETED", charge: Record<string, unknown> = {}) => ({
  event,
  charge: {
    customer: {
      name: "Cliente Fictício",
      email: "cliente@exemplo.invalid",
      phone: "+5511999990000",
      taxID: { taxID: "12345678909", type: "BR:CPF" },
      correlationID: "11111111-2222-3333-4444-555555555555",
    },
    value: 3090,
    status: "COMPLETED",
    correlationID: PAYMENT_ID,
    expiresDate: "2026-12-12T14:35:00.000Z",
    paidAt: "2026-12-12T14:31:14.824Z",
    brCode: "00020101021226950014br.gov.bcb.pix-FICTICIO",
    ...charge,
  },
  pix: { value: 3090, time: "2026-12-12T14:31:15.000Z" },
});

interface Options {
  signature?: string | null;
  signWith?: KeyObject;
  base64?: boolean;
  headerName?: string;
}

function buildEvent(body: string, options: Options = {}): APIGatewayProxyEventV2 {
  const bytes = Buffer.from(body, "utf8");
  const signature = options.signature === undefined ? sign(bytes, options.signWith) : options.signature;
  const headers: Record<string, string> = { "content-type": "application/json" };
  if (signature !== null) headers[options.headerName ?? "x-webhook-signature"] = signature;
  return {
    body: options.base64 ? bytes.toString("base64") : body,
    isBase64Encoded: options.base64 ?? false,
    headers,
    requestContext: { timeEpoch: Date.parse("2026-12-12T15:00:00.000Z") },
  } as unknown as APIGatewayProxyEventV2;
}

const send = (raw: unknown = payload(), options: Options = {}) => handler(buildEvent(JSON.stringify(raw), options));

describe("webhook handler (OpenPix)", () => {
  const originalEnv = process.env;
  let logs: jest.SpyInstance[];
  const logged = () => logs.flatMap((spy) => spy.mock.calls).map((args) => args.map(String).join(" ")).join("\n");

  beforeEach(() => {
    jest.clearAllMocks();
    process.env = { ...originalEnv, PAYMENT_EVENTS_QUEUE_URL: QUEUE_URL, OPENPIX_WEBHOOK_PUBLIC_KEY: PUBLIC_KEY };
    logs = (["info", "warn", "error", "log"] as const).map((level) => jest.spyOn(console, level).mockImplementation(() => undefined));
  });
  afterEach(() => logs.forEach((spy) => spy.mockRestore()));
  afterAll(() => { process.env = originalEnv; });

  it("cobrança paga com assinatura válida é publicada na SQS e só então respondida com 200", async () => {
    const result = await send();

    expect(result.statusCode).toBe(200);
    expect(publishPaymentEvent).toHaveBeenCalledTimes(1);
    expect(publishPaymentEvent).toHaveBeenCalledWith(QUEUE_URL, {
      schemaVersion: 1,
      providerEventId: `${PAYMENT_ID}:PAYMENT_APPROVED`,
      paymentId: PAYMENT_ID,
      eventType: "PAYMENT_APPROVED",
      occurredAt: "2026-12-12T14:31:14.824Z",
      provider: "OPENPIX",
      payload: { event: "OPENPIX:CHARGE_COMPLETED", chargeStatus: "COMPLETED" },
    });
  });

  it("cobrança expirada é publicada como PAYMENT_EXPIRED", async () => {
    const result = await send(payload("OPENPIX:CHARGE_EXPIRED", { status: "EXPIRED", paidAt: undefined }));

    expect(result.statusCode).toBe(200);
    expect(publishPaymentEvent).toHaveBeenCalledWith(QUEUE_URL, expect.objectContaining({
      providerEventId: `${PAYMENT_ID}:PAYMENT_EXPIRED`, paymentId: PAYMENT_ID, eventType: "PAYMENT_EXPIRED",
    }));
  });

  it.each(["OPENPIX:CHARGE_CREATED", "OPENPIX:TRANSACTION_RECEIVED", "OPENPIX:EVENTO_DESCONHECIDO"])(
    "evento %s autêntico é respondido com 200 sem publicar nada", async (event) => {
      const result = await send(payload(event));

      expect(result.statusCode).toBe(200);
      expect(publishPaymentEvent).not.toHaveBeenCalled();
    });

  it("corpo autêntico sem campo event (teste de cadastro) é respondido com 200 sem publicar", async () => {
    expect((await send({ evento: "teste_webhook" })).statusCode).toBe(200);
    expect(publishPaymentEvent).not.toHaveBeenCalled();
  });

  it("aceita corpo em Base64 do API Gateway e nome do header em maiúsculas, verificando os bytes originais", async () => {
    const body = JSON.stringify(payload("OPENPIX:CHARGE_COMPLETED", { comment: "Açaí" }));
    const result = await handler(buildEvent(body, { base64: true, headerName: "X-Webhook-Signature" }));

    expect(result.statusCode).toBe(200);
    expect(publishPaymentEvent).toHaveBeenCalledTimes(1);
  });

  it("corpo marcado como Base64 mas inválido é rejeitado com 400", async () => {
    const event = buildEvent(JSON.stringify(payload()));
    event.isBase64Encoded = true;
    event.body = "%%% isto não é base64 %%%";

    expect((await handler(event)).statusCode).toBe(400);
    expect(publishPaymentEvent).not.toHaveBeenCalled();
  });

  it.each([
    ["ausente", null],
    ["vazia", ""],
    ["malformada", "@@@nao-base64@@@"],
    ["de bytes aleatórios", Buffer.alloc(256, 9).toString("base64")],
  ])("assinatura %s é rejeitada com 401 sem publicar", async (_name, signature) => {
    const result = await send(payload(), { signature });

    expect(result.statusCode).toBe(401);
    expect(publishPaymentEvent).not.toHaveBeenCalled();
  });

  it("assinatura de outra chave é rejeitada, mesmo com a chave pública do remetente dentro do corpo e de headers", async () => {
    const raw = { ...payload(), publicKey: base64Pem(attacker.publicKey) };
    const event = buildEvent(JSON.stringify(raw), { signWith: attacker.privateKey });
    event.headers["x-webhook-public-key"] = base64Pem(attacker.publicKey);
    event.headers["x-public-key"] = base64Pem(attacker.publicKey);

    expect((await handler(event)).statusCode).toBe(401);
    expect(publishPaymentEvent).not.toHaveBeenCalled();
  });

  it("corpo alterado depois da assinatura é rejeitado com 401", async () => {
    const original = JSON.stringify(payload());
    const event = buildEvent(original);
    event.body = original.replace(PAYMENT_ID, "0f0f0f0f-aaaa-bbbb-cccc-121212121212");

    expect((await handler(event)).statusCode).toBe(401);
    expect(publishPaymentEvent).not.toHaveBeenCalled();
  });

  it("o JSON nunca é reserializado antes da verificação: o mesmo conteúdo com outro espaçamento não confere", async () => {
    const compact = JSON.stringify(payload());
    const event = buildEvent(compact);
    event.body = JSON.stringify(payload(), null, 2);

    expect((await handler(event)).statusCode).toBe(401);
    expect(publishPaymentEvent).not.toHaveBeenCalled();
  });

  it("corpo assinado que não é JSON é rejeitado com 400", async () => {
    expect((await handler(buildEvent("{ isto não é json"))).statusCode).toBe(400);
    expect((await handler(buildEvent("null"))).statusCode).toBe(400);
    expect(publishPaymentEvent).not.toHaveBeenCalled();
  });

  it("corpo acima do limite é rejeitado com 413 antes de qualquer verificação", async () => {
    const huge = JSON.stringify({ ...payload(), filler: "x".repeat(300 * 1024) });

    expect((await handler(buildEvent(huge))).statusCode).toBe(413);
    expect((await handler(buildEvent(huge, { base64: true }))).statusCode).toBe(413);
    expect(publishPaymentEvent).not.toHaveBeenCalled();
  });

  it.each([
    ["ausente", undefined],
    ["inseguro para URL", "../internal"],
    ["longo demais", "a".repeat(65)],
  ])("evento acionável com correlationID %s é rejeitado com 400", async (_name, correlationID) => {
    const result = await send(payload("OPENPIX:CHARGE_COMPLETED", { correlationID }));

    expect(result.statusCode).toBe(400);
    expect(publishPaymentEvent).not.toHaveBeenCalled();
  });

  it("o correlationID do customer nunca substitui o da cobrança", async () => {
    const raw = payload("OPENPIX:CHARGE_COMPLETED", { correlationID: undefined });
    (raw.charge.customer as Record<string, unknown>).correlationID = PAYMENT_ID;

    expect((await send(raw)).statusCode).toBe(400);
    expect(publishPaymentEvent).not.toHaveBeenCalled();
  });

  it("entregas repetidas e atrasadas publicam sempre o mesmo identificador lógico", async () => {
    await send();
    await send(payload("OPENPIX:CHARGE_COMPLETED", { updatedAt: "2026-12-13T09:00:00.000Z" }));

    const ids = (publishPaymentEvent as jest.Mock).mock.calls.map(([, event]) => event.providerEventId);
    expect(ids).toEqual([`${PAYMENT_ID}:PAYMENT_APPROVED`, `${PAYMENT_ID}:PAYMENT_APPROVED`]);
  });

  it("falha ao publicar na SQS responde 500, nunca sucesso, para a OpenPix reenviar", async () => {
    (publishPaymentEvent as jest.Mock).mockRejectedValueOnce(new Error("SQS fora do ar: detalhe interno"));

    const result = await send();

    expect(result.statusCode).toBe(500);
    expect(result.body).not.toContain("detalhe interno");
    expect(publishPaymentEvent).toHaveBeenCalledTimes(1);
  });

  it.each([
    ["sem a URL da fila", { PAYMENT_EVENTS_QUEUE_URL: "" }],
    ["sem a chave pública", { OPENPIX_WEBHOOK_PUBLIC_KEY: "" }],
    ["com chave pública inválida", { OPENPIX_WEBHOOK_PUBLIC_KEY: "nao-e-uma-chave" }],
    ["com o segredo antigo do Mercado Pago no lugar da chave", { OPENPIX_WEBHOOK_PUBLIC_KEY: undefined, PROVIDER_WEBHOOK_SECRET: "segredo-antigo-ficticio" }],
  ])("%s responde 500 e não aceita nenhum evento", async (_name, env) => {
    process.env = { ...process.env, ...env } as NodeJS.ProcessEnv;

    expect((await send()).statusCode).toBe(500);
    expect(publishPaymentEvent).not.toHaveBeenCalled();
  });

  it("os corpos de resposta são genéricos", async () => {
    const bodies = [
      (await send()).body,
      (await send(payload(), { signature: null })).body,
      (await handler(buildEvent("{ nada"))).body,
      (await send(payload("OPENPIX:CHARGE_COMPLETED", { correlationID: undefined }))).body,
    ];
    expect(bodies).toEqual(["OK", "Assinatura inválida", "Payload inválido", "Payload não suportado"]);
  });

  it("nenhum log contém corpo, assinatura, código PIX, chave ou dados do comprador", async () => {
    const good = buildEvent(JSON.stringify(payload()));
    const signature = good.headers["x-webhook-signature"] as string;
    (publishPaymentEvent as jest.Mock).mockRejectedValueOnce(new Error("falha com Cliente Fictício 12345678909"));

    await handler(good);
    await send();
    await send(payload("OPENPIX:CHARGE_CREATED"));
    await send(payload("OPENPIX:CHARGE_COMPLETED", { correlationID: "Cliente Fictício" }));
    await send(payload("Cliente Fictício\nWEBHOOK_ACCEPTED forjado"));
    await send(payload(), { signature: "Cliente Fictício" });
    await handler(buildEvent("Cliente Fictício 12345678909"));

    const output = logged();
    expect(output).toContain("WEBHOOK_ACCEPTED");
    expect(output).toContain("WEBHOOK_PUBLISH_FAILURE");
    for (const forbidden of [...SENSITIVE, signature, PUBLIC_KEY, "forjado"]) {
      expect(output).not.toContain(forbidden);
    }
  });
});
