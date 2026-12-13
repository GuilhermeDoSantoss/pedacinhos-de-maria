/**
 * K2 — links da Landing por ambiente. O app.js REAL é carregado com um DOM mínimo; nada acessa a rede.
 */
import test from 'node:test';
import assert from 'node:assert/strict';

let run = 0;

function makeLink(key) {
    return { key, attributes: { href: '#' }, setAttribute(k, v) { this.attributes[k] = v; }, removeAttribute(k) { delete this.attributes[k]; },
        addEventListener() {} };
}

async function loadLanding(hostname) {
    const links = ['customer', 'customer', 'kitchen', 'admin'].map(makeLink);
    const notices = [];
    globalThis.window = { location: { hostname } };
    globalThis.document = {
        querySelectorAll: (selector) => {
            const key = selector.match(/data-link="(.+)"/)?.[1];
            return key ? links.filter((link) => link.key === key) : links;
        },
        getElementById: () => null,
        addEventListener() {},
        createElement: () => ({ style: {}, textContent: '', attributes: {}, setAttribute(k, v) { this.attributes[k] = v; } }),
        body: { prepend: (node) => notices.push(node) },
    };
    run += 1;
    await import(`../../landing-page/js/app.js?k2=${run}`);
    const href = (key) => links.find((link) => link.key === key).attributes.href;
    return { links, notices, hrefs: { customer: href('customer'), kitchen: href('kitchen'), admin: href('admin') } };
}

const PRODUCTION = {
    customer: 'https://pedacinho-customer.onrender.com/',
    kitchen: 'https://pedacinho-dashboard.onrender.com/',
    admin: 'https://pedacinho-admin.onrender.com/',
};
const local = (host) => ({ customer: `http://${host}:5500`, kitchen: `http://${host}:5501`, admin: `http://${host}:5502` });

for (const hostname of ['localhost', '127.0.0.1']) {
    test(`${hostname}: links locais nas portas atuais (5500, 5501, 5502)`, async () => {
        const page = await loadLanding(hostname);
        assert.deepEqual(page.hrefs, local('localhost'));
        assert.equal(page.notices.length, 0);
    });
}

for (const hostname of ['192.168.0.10', '10.0.0.5', '172.20.1.1', 'notebook.local', 'notebook-cozinha']) {
    test(`${hostname} (rede local): links para o mesmo computador, nunca para produção`, async () => {
        const page = await loadLanding(hostname);
        assert.deepEqual(page.hrefs, local(hostname));
        assert.equal(page.notices.length, 0);
    });
}

test('hostname publicado da Landing: links de produção, como hoje', async () => {
    const page = await loadLanding('pedacinhos-de-maria.onrender.com');
    assert.deepEqual(page.hrefs, PRODUCTION);
    assert.equal(page.notices.length, 0);
});

for (const hostname of ['preview-123.onrender.com', 'pedacinhos-de-maria.onrender.com.evil.example', '8.8.8.8', '172.32.0.1', 'exemplo.ngrok.io']) {
    test(`${hostname} (desconhecido): nenhum link leva a produção e a página avisa`, async () => {
        const page = await loadLanding(hostname);
        for (const link of page.links) {
            assert.equal(link.attributes.href, undefined, 'link desativado');
            assert.equal(link.attributes['aria-disabled'], 'true');
        }
        assert.equal(page.notices.length, 1);
        assert.match(page.notices[0].textContent, /não está configurado/);
    });
}

test('hostname de homologação da Landing: links só para os apps de homologação', async () => {
    const page = await loadLanding('pedacinhos-de-maria-hml.onrender.com');
    assert.deepEqual(page.hrefs, {
        customer: 'https://pedacinho-customer-hml.onrender.com/',
        kitchen: 'https://pedacinho-dashboard-hml.onrender.com/',
        admin: 'https://pedacinho-admin-hml.onrender.com/',
    });
    assert.equal(page.notices.length, 0);
});
