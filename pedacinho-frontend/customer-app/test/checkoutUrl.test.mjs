import test from 'node:test';
import assert from 'node:assert/strict';
import { isSafeCheckoutUrl, openCheckout } from '../js/utils/checkoutUrl.js';

test('aceita só https de domínios do Mercado Pago', () => {
    for (const url of [
        'https://www.mercadopago.com.br/checkout/v1/redirect?pref_id=1',
        'https://mercadopago.com.br/checkout',
        'https://www.mercadopago.com/checkout/v1/redirect?pref_id=1',
        'https://www.mercadopago.com.br:443/checkout',
    ]) {
        assert.equal(isSafeCheckoutUrl(url), true, url);
    }
});

test('recusa qualquer outro endereço', () => {
    for (const url of [
        'http://www.mercadopago.com.br/checkout',
        'https://mercadopago.com.br.evil.example/checkout',
        'https://evil.example/?x=mercadopago.com.br',
        'https://user:senha@www.mercadopago.com.br/checkout',
        'https://www.mercadopago.com.br:8443/checkout',
        'javascript:alert(1)',
        'data:text/html,<script>1</script>',
        '//www.mercadopago.com.br/checkout',
        'www.mercadopago.com.br/checkout',
        '', '   ', null, undefined, 42, {},
    ]) {
        assert.equal(isSafeCheckoutUrl(url), false, String(url));
    }
});

test('openCheckout navega só quando o endereço é seguro', () => {
    const visited = [];
    const location = { assign: (url) => visited.push(url) };
    assert.equal(openCheckout('https://www.mercadopago.com.br/checkout/1', location), true);
    assert.equal(openCheckout('https://evil.example/', location), false);
    assert.equal(openCheckout(undefined, location), false);
    assert.deepEqual(visited, ['https://www.mercadopago.com.br/checkout/1']);
});
