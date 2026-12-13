/**
 * OpenPix SIMULADA (teste de contrato). Implementa só o que o OpenPixPaymentGateway do backend usa:
 *   POST   /api/v1/charge?return_existing=true   {correlationID, value, expiresIn} -> {charge}
 *   GET    /api/v1/charge/{correlationID}                                       -> {charge}
 *   DELETE /api/v1/charge/{correlationID}
 * Autenticação pelo cabeçalho Authorization igual ao AppID configurado (como a API real), senão 401.
 *
 * Também emite webhooks no formato da OpenPix (evento + charge + pix), assinados com RSA-SHA256 sobre o corpo bruto
 * no cabeçalho x-webhook-signature, como a Lambda de webhook espera. A chave é gerada a cada execução.
 *
 * Nada aqui fala com a OpenPix real e nenhuma cobrança real é criada.
 */
import http from 'node:http';
import { generateKeyPairSync, sign } from 'node:crypto';

export class FakeOpenPix {
    constructor({ appId }) {
        this.appId = appId;
        this.charges = new Map();
        this.requests = [];
        this.faults = []; // [{ method, times, kind: 'status', status } | { kind: 'delay', ms }]
        const { publicKey, privateKey } = generateKeyPairSync('rsa', { modulusLength: 2048 });
        this.privateKey = privateKey;
        this.publicKeyBase64 = Buffer.from(publicKey.export({ type: 'spki', format: 'pem' })).toString('base64');
    }

    /** Próximas `times` chamadas do método respondem com falha (status HTTP) ou atraso (timeout no cliente). */
    injectFault(fault) {
        this.faults.push({ times: 1, ...fault });
    }

    clearFaults() {
        this.faults = [];
    }

    setStatus(correlationID, status) {
        const charge = this.charges.get(correlationID);
        if (!charge) throw new Error(`cobrança simulada inexistente: ${correlationID}`);
        charge.status = status;
        if (status === 'COMPLETED') charge.paidAt = new Date().toISOString();
    }

    chargeFor(correlationID) {
        return this.charges.get(correlationID);
    }

    /** Corpo do webhook da OpenPix para a cobrança, já serializado, e a assinatura RSA-SHA256 em base64. */
    webhook(event, correlationID, { tamper = false } = {}) {
        const charge = this.charges.get(correlationID) ?? { correlationID, status: 'COMPLETED', value: 1 };
        const body = JSON.stringify({
            event,
            charge: { ...charge },
            pix: { time: new Date().toISOString(), value: charge.value, endToEndId: `E2E${Date.now()}` },
        });
        const signature = sign('sha256', Buffer.from(body), this.privateKey).toString('base64');
        return { body: tamper ? body.replace('"value":', '"value":9') : body, signature };
    }

    async start(port) {
        this.server = http.createServer((req, res) => this.#handle(req, res));
        await new Promise((resolve) => this.server.listen(port, '127.0.0.1', resolve));
        this.baseUrl = `http://127.0.0.1:${port}`;
        return this;
    }

    async stop() {
        await new Promise((resolve) => this.server?.close(resolve));
    }

    async #handle(req, res) {
        const chunks = [];
        for await (const chunk of req) chunks.push(chunk);
        const raw = Buffer.concat(chunks).toString('utf8');
        const url = new URL(req.url, 'http://x');
        this.requests.push({ method: req.method, path: url.pathname, query: url.search, body: raw });

        const send = (status, payload) => {
            if (res.destroyed) return;
            res.writeHead(status, { 'content-type': 'application/json' });
            res.end(payload === undefined ? '' : JSON.stringify(payload));
        };

        const fault = this.faults.find((f) => f.method === req.method && f.times > 0);
        if (fault) {
            fault.times -= 1;
            if (fault.kind === 'delay') {
                await new Promise((r) => setTimeout(r, fault.ms));
            } else {
                return send(fault.status, { error: 'falha simulada' });
            }
        }

        if (req.headers.authorization !== this.appId) return send(401, { error: 'appID inválido' });
        if (!url.pathname.startsWith('/api/v1/charge')) return send(404, { error: 'rota desconhecida' });

        if (req.method === 'POST' && url.pathname === '/api/v1/charge') {
            let request;
            try {
                request = JSON.parse(raw);
            } catch {
                return send(400, { error: 'json inválido' });
            }
            if (typeof request.correlationID !== 'string' || !Number.isInteger(request.value) || request.value <= 0) {
                return send(400, { error: 'campos obrigatórios' });
            }
            const existing = this.charges.get(request.correlationID);
            if (existing && url.searchParams.get('return_existing') === 'true') return send(200, { charge: existing });
            if (existing) return send(400, { error: 'correlationID já usado' });
            const charge = {
                correlationID: request.correlationID,
                value: request.value,
                status: 'ACTIVE',
                brCode: `00020101021226990014br.gov.bcb.pix2577e2e.local/qr/v2/${request.correlationID}5204000053039865802BR6304ABCD`,
                expiresDate: new Date(Date.now() + request.expiresIn * 1000).toISOString(),
                createdAt: new Date().toISOString(),
            };
            this.charges.set(request.correlationID, charge);
            return send(200, { charge });
        }

        const id = decodeURIComponent(url.pathname.slice('/api/v1/charge/'.length));
        const charge = this.charges.get(id);
        if (req.method === 'GET') return charge ? send(200, { charge }) : send(404, { error: 'não encontrada' });
        if (req.method === 'DELETE') {
            if (!charge) return send(404, { error: 'não encontrada' });
            if (charge.status === 'ACTIVE') charge.status = 'EXPIRED';
            return send(200, { status: 'OK', id });
        }
        return send(405, { error: 'método não suportado' });
    }
}
