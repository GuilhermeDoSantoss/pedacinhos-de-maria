import { createSign, generateKeyPairSync, KeyObject } from "crypto";
import { loadPublicKey, verifyOpenPixSignature } from "../src/signatureVerifier";

// Chaves fictícias, geradas só para estes testes.
const provider = generateKeyPairSync("rsa", { modulusLength: 2048 });
const stranger = generateKeyPairSync("rsa", { modulusLength: 2048 });

const pem = (key: KeyObject) => key.export({ type: "spki", format: "pem" }).toString();
const base64Pem = (key: KeyObject) => Buffer.from(pem(key)).toString("base64");
const sign = (body: Buffer | string, key: KeyObject = provider.privateKey) =>
  createSign("sha256").update(body).end().sign(key, "base64");

const BODY = Buffer.from('{"event":"OPENPIX:CHARGE_COMPLETED","charge":{"correlationID":"abc"}}', "utf8");
const publicKey = loadPublicKey(base64Pem(provider.publicKey)) as KeyObject;

describe("loadPublicKey", () => {
  it("lê a chave no formato documentado (PEM em Base64) e também o PEM direto", () => {
    expect(loadPublicKey(base64Pem(provider.publicKey))?.asymmetricKeyType).toBe("rsa");
    expect(loadPublicKey(pem(provider.publicKey))?.asymmetricKeyType).toBe("rsa");
    expect(loadPublicKey(`  ${base64Pem(provider.publicKey)}\n`)?.asymmetricKeyType).toBe("rsa");
  });

  it.each([
    ["ausente", undefined],
    ["vazia", "   "],
    ["texto qualquer", "nao-e-uma-chave"],
    ["Base64 que não é PEM", Buffer.from("qualquer coisa").toString("base64")],
    ["PEM truncado", pem(provider.publicKey).slice(0, 80)],
  ])("recusa uma chave %s", (_name, configured) => {
    expect(loadPublicKey(configured)).toBeUndefined();
  });

  it("recusa uma chave privada e uma chave que não é RSA", () => {
    const privatePem = provider.privateKey.export({ type: "pkcs8", format: "pem" }).toString();
    const ec = generateKeyPairSync("ec", { namedCurve: "P-256" });
    expect(loadPublicKey(privatePem)).toBeUndefined();
    expect(loadPublicKey(Buffer.from(privatePem).toString("base64"))).toBeUndefined();
    expect(loadPublicKey(pem(ec.publicKey))).toBeUndefined();
  });
});

describe("verifyOpenPixSignature", () => {
  it("aceita a assinatura RSA-SHA256 em Base64 dos bytes exatos do corpo", () => {
    expect(verifyOpenPixSignature({ signatureHeader: sign(BODY), body: BODY, publicKey })).toBe("VALID");
  });

  it("aceita corpo com acentos assinado como bytes UTF-8", () => {
    const body = Buffer.from('{"comment":"Açaí e pão"}', "utf8");
    expect(verifyOpenPixSignature({ signatureHeader: sign(body), body, publicKey })).toBe("VALID");
  });

  it.each([
    ["ausente", undefined],
    ["vazia", ""],
    ["só espaços", "   "],
  ])("assinatura %s é MISSING", (_name, signatureHeader) => {
    expect(verifyOpenPixSignature({ signatureHeader, body: BODY, publicKey })).toBe("MISSING");
  });

  it.each([
    ["caracteres fora do Base64", "@@@nao-base64@@@"],
    ["Base64 URL-safe", sign(BODY).replace(/\+/g, "-").replace(/\//g, "_") + "-_"],
    ["padding quebrado", "abc"],
    ["grande demais", "A".repeat(2000)],
    ["com quebra de linha", `${sign(BODY).slice(0, 20)}\n${sign(BODY).slice(20)}`],
  ])("assinatura malformada (%s) é MALFORMED", (_name, signatureHeader) => {
    expect(verifyOpenPixSignature({ signatureHeader, body: BODY, publicKey })).toBe("MALFORMED");
  });

  it("recusa a assinatura de outra chave", () => {
    expect(verifyOpenPixSignature({ signatureHeader: sign(BODY, stranger.privateKey), body: BODY, publicKey })).toBe("MISMATCH");
  });

  it("recusa o corpo alterado depois de assinado, inclusive por um único espaço", () => {
    const signature = sign(BODY);
    const tampered = Buffer.from(BODY.toString("utf8").replace('"abc"', '"abd"'), "utf8");
    const respaced = Buffer.from(BODY.toString("utf8").replace('":{', '": {'), "utf8");
    expect(verifyOpenPixSignature({ signatureHeader: signature, body: tampered, publicKey })).toBe("MISMATCH");
    expect(verifyOpenPixSignature({ signatureHeader: signature, body: respaced, publicKey })).toBe("MISMATCH");
  });

  it("recusa um Base64 bem formado que não é uma assinatura", () => {
    const junk = Buffer.alloc(256, 7).toString("base64");
    expect(verifyOpenPixSignature({ signatureHeader: junk, body: BODY, publicKey })).toBe("MISMATCH");
  });

  it("recusa assinatura HMAC ou SHA-1 no lugar da RSA-SHA256", () => {
    const sha1 = createSign("sha1").update(BODY).end().sign(provider.privateKey, "base64");
    expect(verifyOpenPixSignature({ signatureHeader: sha1, body: BODY, publicKey })).toBe("MISMATCH");
  });
});
