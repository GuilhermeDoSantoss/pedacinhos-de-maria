/**
 * Meta WhatsApp Cloud API SIMULADA (teste de contrato). Implementa POST /{phoneNumberId}/messages com
 * Authorization: Bearer <token> e responde como a API real ({messaging_product, contacts, messages:[{id}]}).
 * Guarda as requisições para o teste conferir destinatário, template e parâmetros. Nenhuma mensagem real é enviada.
 */
import http from 'node:http';

export class FakeMeta {
    constructor({ phoneNumberId, accessToken }) {
        this.phoneNumberId = phoneNumberId;
        this.accessToken = accessToken;
        this.messages = [];
        this.faults = [];
        this.sequence = 0;
    }

    injectFault(fault) {
        this.faults.push({ times: 1, ...fault });
    }

    async start(port) {
        this.server = http.createServer(async (req, res) => {
            const chunks = [];
            for await (const chunk of req) chunks.push(chunk);
            const raw = Buffer.concat(chunks).toString('utf8');
            const send = (status, payload) => {
                res.writeHead(status, { 'content-type': 'application/json' });
                res.end(JSON.stringify(payload));
            };
            if (req.method !== 'POST' || req.url !== `/${this.phoneNumberId}/messages`) {
                return send(404, { error: { message: 'rota desconhecida', code: 100 } });
            }
            if (req.headers.authorization !== `Bearer ${this.accessToken}`) {
                return send(401, { error: { message: 'token inválido', code: 190, fbtrace_id: 'E2E' } });
            }
            const fault = this.faults.find((f) => f.times > 0);
            if (fault) {
                fault.times -= 1;
                return send(fault.status, { error: { message: 'falha simulada', code: fault.code ?? 131000, fbtrace_id: 'E2E' } });
            }
            let body;
            try {
                body = JSON.parse(raw);
            } catch {
                return send(400, { error: { message: 'json inválido', code: 100 } });
            }
            const id = `wamid.E2E${++this.sequence}`;
            this.messages.push({ id, body });
            return send(200, { messaging_product: 'whatsapp', contacts: [{ input: body.to, wa_id: body.to }], messages: [{ id }] });
        });
        await new Promise((resolve) => this.server.listen(port, '127.0.0.1', resolve));
        this.baseUrl = `http://127.0.0.1:${port}`;
        return this;
    }

    async stop() {
        await new Promise((resolve) => this.server?.close(resolve));
    }
}
