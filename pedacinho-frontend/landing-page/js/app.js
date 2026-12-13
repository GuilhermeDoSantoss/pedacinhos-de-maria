/**
 * Links para os outros frontends — fonte única, nada hardcoded no HTML.
 *
 * O destino sai de uma lista do que é CONHECIDO, nunca "o que não for local é produção" (regra antiga: abrir esta
 * página pelo IP da rede ou por um endereço de teste levava aos sites de produção):
 *  - hostname publicado da Landing → sites publicados;
 *  - localhost e equivalentes → localhost nas portas locais; IP de rede privada, *.local, *.localhost e nomes sem
 *    ponto → as mesmas portas no MESMO computador;
 *  - qualquer outro endereço → links desativados, com aviso na página.
 * Ao publicar a Landing em outro endereço, acrescente o hostname em PRODUCTION_HOSTNAMES.
 */
const PRODUCTION_HOSTNAMES = ['pedacinhos-de-maria.onrender.com'];
const PRODUCTION_LINKS = {
    customer: 'https://pedacinho-customer.onrender.com/',
    admin: 'https://pedacinho-admin.onrender.com/',
    kitchen: 'https://pedacinho-dashboard.onrender.com/',
};
const HOMOLOGATION_HOSTNAMES = ['pedacinhos-de-maria-hml.onrender.com'];
const HOMOLOGATION_LINKS = {
    customer: 'https://pedacinho-customer-hml.onrender.com/',
    admin: 'https://pedacinho-admin-hml.onrender.com/',
    kitchen: 'https://pedacinho-dashboard-hml.onrender.com/',
};
const LOCAL_PORTS = { customer: 5500, admin: 5502, kitchen: 5501 };
const LOOPBACK_HOSTNAMES = ['localhost', '127.0.0.1', '0.0.0.0', '[::1]'];

function isPrivateNetworkHostname(hostname) {
    const ipv4 = hostname.match(/^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$/);
    if (ipv4) {
        const [a, b] = [Number(ipv4[1]), Number(ipv4[2])];
        return a === 10 || (a === 172 && b >= 16 && b <= 31) || (a === 192 && b === 168);
    }
    if (/^\d+(\.\d+)*$/.test(hostname)) return false;
    return /^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\.(local|localhost))?$/.test(hostname);
}

function resolveLinks(hostname) {
    const host = String(hostname ?? '').toLowerCase();
    if (PRODUCTION_HOSTNAMES.includes(host)) return PRODUCTION_LINKS;
    if (HOMOLOGATION_HOSTNAMES.includes(host)) return HOMOLOGATION_LINKS;
    const devHost = LOOPBACK_HOSTNAMES.includes(host) ? 'localhost' : (isPrivateNetworkHostname(host) ? host : null);
    if (!devHost) return null;
    return Object.fromEntries(Object.entries(LOCAL_PORTS).map(([key, port]) => [key, `http://${devHost}:${port}`]));
}

const LINKS = resolveLinks(window.location.hostname);

if (LINKS) {
    for (const [key, url] of Object.entries(LINKS)) {
        document.querySelectorAll(`[data-link="${key}"]`).forEach((el) => el.setAttribute('href', url));
    }
} else {
    document.querySelectorAll('[data-link]').forEach((el) => {
        el.removeAttribute('href');
        el.setAttribute('aria-disabled', 'true');
    });
    const notice = document.createElement('p');
    notice.setAttribute('role', 'alert');
    notice.style.cssText = 'margin:0;padding:16px;background:#b3261e;color:#fff;font:600 16px/1.4 sans-serif;text-align:center';
    notice.textContent = `Este endereço (${window.location.hostname}) não está configurado: os links de acesso foram desativados.`;
    document.body.prepend(notice);
}

// Menu mobile — simples toggle de classe + aria-expanded, sem dependência externa.
const menuToggle = document.getElementById('menu-toggle');
const siteNav = document.getElementById('site-nav');

if (menuToggle && siteNav) {
    menuToggle.addEventListener('click', () => {
        const isOpen = siteNav.classList.toggle('is-open');
        menuToggle.setAttribute('aria-expanded', String(isOpen));
        menuToggle.setAttribute('aria-label', isOpen ? 'Fechar menu' : 'Abrir menu');
    });

    // Clicar num link do menu (mobile) fecha o menu antes de navegar/rolar.
    siteNav.querySelectorAll('a').forEach((link) => {
        link.addEventListener('click', () => {
            siteNav.classList.remove('is-open');
            menuToggle.setAttribute('aria-expanded', 'false');
            menuToggle.setAttribute('aria-label', 'Abrir menu');
        });
    });

    document.addEventListener('keydown', (event) => {
        if (event.key === 'Escape' && siteNav.classList.contains('is-open')) {
            siteNav.classList.remove('is-open');
            menuToggle.setAttribute('aria-expanded', 'false');
            menuToggle.setAttribute('aria-label', 'Abrir menu');
            menuToggle.focus();
        }
    });
}