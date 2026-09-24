import { createHmac } from "crypto";
import { signRequest } from "../src/hmacSigner";

describe("signRequest", () => {
  it("gera a mesma assinatura que o cálculo de referência HMAC-SHA256", () => {
    const body = JSON.stringify({ providerEventId: "evt-1" });
    const secret = "meu-secret";
    const timestamp = 1700000000;

    const expected = createHmac("sha256", secret).update(`${timestamp}.${body}`).digest("hex");

    expect(signRequest(body, secret, timestamp)).toBe(expected);
  });

  it("produz assinaturas diferentes para corpos diferentes", () => {
    const secret = "meu-secret";
    const timestamp = 1700000000;

    const sig1 = signRequest(JSON.stringify({ a: 1 }), secret, timestamp);
    const sig2 = signRequest(JSON.stringify({ a: 2 }), secret, timestamp);

    expect(sig1).not.toBe(sig2);
  });

  it("produz assinaturas diferentes para timestamps diferentes, mesmo corpo", () => {
    const body = JSON.stringify({ a: 1 });
    const secret = "meu-secret";

    const sig1 = signRequest(body, secret, 1700000000);
    const sig2 = signRequest(body, secret, 1700000001);

    expect(sig1).not.toBe(sig2);
  });

  it("produz assinaturas diferentes para secrets diferentes", () => {
    const body = JSON.stringify({ a: 1 });
    const timestamp = 1700000000;

    const sig1 = signRequest(body, "secret-a", timestamp);
    const sig2 = signRequest(body, "secret-b", timestamp);

    expect(sig1).not.toBe(sig2);
  });
});