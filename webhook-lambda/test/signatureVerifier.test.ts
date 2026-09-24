import { createHmac } from "crypto";
import { verifyProviderSignature } from "../src/signatureVerifier";

const SECRET = "test-provider-secret";

function sign(body: string, timestamp: number, secret: string = SECRET): string {
  return createHmac("sha256", secret).update(`${timestamp}.${body}`).digest("hex");
}

describe("verifyProviderSignature", () => {
  it("aceita assinatura válida dentro da tolerância", () => {
    const body = JSON.stringify({ event_id: "evt-1" });
    const timestamp = Math.floor(Date.now() / 1000);

    const result = verifyProviderSignature({
      rawBody: body,
      timestampHeader: String(timestamp),
      signatureHeader: sign(body, timestamp),
      secret: SECRET,
    });

    expect(result).toBe(true);
  });

  it("rejeita quando o header de assinatura está ausente", () => {
    const body = "{}";
    const timestamp = Math.floor(Date.now() / 1000);

    const result = verifyProviderSignature({
      rawBody: body,
      timestampHeader: String(timestamp),
      signatureHeader: undefined,
      secret: SECRET,
    });

    expect(result).toBe(false);
  });

  it("rejeita quando o header de timestamp está ausente", () => {
    const body = "{}";

    const result = verifyProviderSignature({
      rawBody: body,
      timestampHeader: undefined,
      signatureHeader: "qualquer-coisa",
      secret: SECRET,
    });

    expect(result).toBe(false);
  });

  it("rejeita timestamp não numérico", () => {
    const body = "{}";

    const result = verifyProviderSignature({
      rawBody: body,
      timestampHeader: "nao-e-um-numero",
      signatureHeader: "qualquer-coisa",
      secret: SECRET,
    });

    expect(result).toBe(false);
  });

  it("rejeita timestamp fora da tolerância de 5 minutos", () => {
    const body = "{}";
    const timestampAntigo = Math.floor(Date.now() / 1000) - 600;

    const result = verifyProviderSignature({
      rawBody: body,
      timestampHeader: String(timestampAntigo),
      signatureHeader: sign(body, timestampAntigo),
      secret: SECRET,
    });

    expect(result).toBe(false);
  });

  it("rejeita quando o corpo foi adulterado após a assinatura", () => {
    const bodyOriginal = JSON.stringify({ event_id: "evt-1" });
    const bodyAdulterado = JSON.stringify({ event_id: "evt-2" });
    const timestamp = Math.floor(Date.now() / 1000);

    const result = verifyProviderSignature({
      rawBody: bodyAdulterado,
      timestampHeader: String(timestamp),
      signatureHeader: sign(bodyOriginal, timestamp),
      secret: SECRET,
    });

    expect(result).toBe(false);
  });

  it("rejeita assinatura calculada com secret diferente", () => {
    const body = "{}";
    const timestamp = Math.floor(Date.now() / 1000);

    const result = verifyProviderSignature({
      rawBody: body,
      timestampHeader: String(timestamp),
      signatureHeader: sign(body, timestamp, "secret-errado"),
      secret: SECRET,
    });

    expect(result).toBe(false);
  });
});