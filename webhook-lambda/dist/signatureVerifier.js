"use strict";
Object.defineProperty(exports, "__esModule", { value: true });
exports.verifyMercadoPagoSignature = verifyMercadoPagoSignature;
const crypto_1 = require("crypto");
function verifyMercadoPagoSignature(input) {
    const { signatureHeader, requestIdHeader, dataId, secret, toleranceSeconds } = input;
    if (!signatureHeader || !requestIdHeader || !dataId)
        return "MISSING_FIELDS";
    const { ts, v1 } = parseSignatureHeader(signatureHeader);
    if (!ts || !v1 || !/^\d{1,16}$/.test(ts))
        return "MALFORMED";
    // Documentado em milissegundos; aceita segundos (10 dígitos) por segurança. O manifesto usa o ts original.
    const tsMs = ts.length <= 10 ? Number(ts) * 1000 : Number(ts);
    if (Math.abs((input.nowMs ?? Date.now()) - tsMs) > toleranceSeconds * 1000)
        return "STALE";
    const manifest = `id:${dataId};request-id:${requestIdHeader};ts:${ts};`;
    const expected = Buffer.from((0, crypto_1.createHmac)("sha256", secret).update(manifest).digest("hex"), "utf8");
    const provided = Buffer.from(v1.toLowerCase(), "utf8");
    // timingSafeEqual lança com tamanhos diferentes: tratado como "não confere".
    return expected.length === provided.length && (0, crypto_1.timingSafeEqual)(expected, provided) ? "VALID" : "MISMATCH";
}
function parseSignatureHeader(header) {
    const parts = {};
    for (const part of header.split(",")) {
        const index = part.indexOf("=");
        if (index > 0)
            parts[part.slice(0, index).trim()] = part.slice(index + 1).trim();
    }
    return { ts: parts.ts, v1: parts.v1 };
}
//# sourceMappingURL=signatureVerifier.js.map