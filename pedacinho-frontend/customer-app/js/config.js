/**
 * Configuração central de ambiente. Único lugar do frontend que sabe onde o
 * backend está, decidido em runtime pelo hostname de onde a página foi
 * servida — este projeto é HTML/CSS/JS puro, sem build step que pudesse
 * injetar uma variável por ambiente.
 *
 * A regra é uma lista do que é CONHECIDO, nunca "o que não for local é
 * produção" (regra antiga: abrir a página pelo IP da rede, pelo celular ou
 * por um endereço de teste apontava para o backend de produção):
 *
 *  - produção: somente o hostname publicado deste frontend;
 *  - desenvolvimento: localhost e equivalentes usam localhost:8080; IP de
 *    rede privada, *.local, *.localhost e nomes sem ponto usam a porta 8080
 *    do MESMO computador (o backend local só responde a essa origem se ela
 *    for incluída conscientemente em CORS_ALLOWED_ORIGINS);
 *  - qualquer outro endereço: nenhum backend. O módulo avisa na tela e não
 *    carrega, em vez de escolher um servidor por palpite.
 *
 * Mesma regra do config.js do Kitchen Dashboard — são Static Sites separados, sem
 * como compartilhar um módulo. Ao publicar este frontend em outro endereço,
 * acrescente o hostname em PRODUCTION_HOSTNAMES.
 */
const PRODUCTION_HOSTNAMES = ['pedacinho-customer.onrender.com'];
const PRODUCTION_BACKEND_HOST = 'pedacinho-de-maria.onrender.com';
// Homologação: outro Static Site, outro backend e outro banco. Nunca se mistura com produção.
const HOMOLOGATION_HOSTNAMES = ['pedacinho-customer-hml.onrender.com'];
const HOMOLOGATION_BACKEND_HOST = 'pedacinho-backend-hml.onrender.com';
const LOOPBACK_HOSTNAMES = ['localhost', '127.0.0.1', '0.0.0.0', '[::1]'];
const DEV_BACKEND_PORT = 8080;

function isPrivateNetworkHostname(hostname) {
    const ipv4 = hostname.match(/^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$/);
    if (ipv4) {
        const [a, b] = [Number(ipv4[1]), Number(ipv4[2])];
        return a === 10 || (a === 172 && b >= 16 && b <= 31) || (a === 192 && b === 168);
    }
    if (/^\d+(\.\d+)*$/.test(hostname)) return false; // outro endereço numérico: não é nome de máquina
    // Nome de máquina da rede local: sem ponto, ou terminado em .local / .localhost. Nunca é um site público.
    return /^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\.(local|localhost))?$/.test(hostname);
}

export function resolveBackend(hostname) {
    const host = String(hostname ?? '').toLowerCase();
    if (PRODUCTION_HOSTNAMES.includes(host)) {
        return {
            environment: 'production',
            API_BASE_URL: `https://${PRODUCTION_BACKEND_HOST}/api/v1`,
            WS_URL: `wss://${PRODUCTION_BACKEND_HOST}/ws`,
        };
    }
    if (HOMOLOGATION_HOSTNAMES.includes(host)) {
        return {
            environment: 'homologation',
            API_BASE_URL: `https://${HOMOLOGATION_BACKEND_HOST}/api/v1`,
            WS_URL: `wss://${HOMOLOGATION_BACKEND_HOST}/ws`,
        };
    }
    const devHost = LOOPBACK_HOSTNAMES.includes(host) ? 'localhost' : (isPrivateNetworkHostname(host) ? host : null);
    if (devHost) {
        return {
            environment: 'development',
            API_BASE_URL: `http://${devHost}:${DEV_BACKEND_PORT}/api/v1`,
            WS_URL: `ws://${devHost}:${DEV_BACKEND_PORT}/ws`,
        };
    }
    return { environment: 'unknown', API_BASE_URL: null, WS_URL: null };
}

function refuseUnknownEnvironment(hostname) {
    const text = `Este endereço (${hostname}) não está configurado para acessar o sistema. Nenhum dado foi enviado.`;
    if (typeof document !== 'undefined' && document.body) {
        const notice = document.createElement('p');
        notice.setAttribute('role', 'alert');
        notice.style.cssText = 'margin:0;padding:16px;background:#b3261e;color:#fff;font:600 16px/1.4 sans-serif;text-align:center';
        notice.textContent = text; // sempre como texto
        document.body.prepend(notice);
    }
    throw new Error(`Ambiente não reconhecido: ${text}`);
}

const backend = resolveBackend(window.location.hostname);
if (backend.environment === 'unknown') refuseUnknownEnvironment(window.location.hostname);

export const CONFIG = {
    API_BASE_URL: backend.API_BASE_URL,
    WS_URL: backend.WS_URL,
};
