import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { JSDOM } from 'jsdom';
import {
    whatsappConsentFields, WHATSAPP_CONSENT_TEXT, WHATSAPP_CONSENT_TEXT_VERSION,
} from '../js/utils/whatsappConsent.js';

const html = readFileSync(new URL('../index.html', import.meta.url), 'utf8');
const document = new JSDOM(html).window.document;

test('só pedido para viagem com a caixa marcada autoriza, e a versão acompanha a autorização', () => {
    assert.deepEqual(whatsappConsentFields({ orderType: 'TAKEAWAY', whatsappOptIn: true }),
        { whatsappOptIn: true, whatsappConsentTextVersion: 'v1' });
    assert.deepEqual(whatsappConsentFields({ orderType: 'TAKEAWAY', whatsappOptIn: false }),
        { whatsappOptIn: false, whatsappConsentTextVersion: null });
    assert.deepEqual(whatsappConsentFields({ orderType: 'DINE_IN', whatsappOptIn: true }),
        { whatsappOptIn: false, whatsappConsentTextVersion: null });
});

test('qualquer valor que não seja exatamente true nunca vira autorização', () => {
    for (const value of [undefined, null, 'true', 'sim', 1, 0, {}, [], NaN, '']) {
        assert.equal(whatsappConsentFields({ orderType: 'TAKEAWAY', whatsappOptIn: value }).whatsappOptIn, false, String(value));
    }
});

test('a versão enviada é a do texto que está na tela', () => {
    assert.equal(WHATSAPP_CONSENT_TEXT_VERSION, 'v1');
    const shown = document.querySelector('#whatsapp-consent-text').textContent.trim();
    assert.equal(shown, WHATSAPP_CONSENT_TEXT, 'o texto de index.html e o da versão têm que ser idênticos');
});

test('o texto identifica o restaurante e a finalidade, sem promoção', () => {
    assert.match(WHATSAPP_CONSENT_TEXT, /Pedacinhos de Maria/);
    assert.match(WHATSAPP_CONSENT_TEXT, /pedido estiver pronto para retirada/);
    assert.doesNotMatch(WHATSAPP_CONSENT_TEXT, /promo|oferta|novidade|desconto|marketing/i);
    assert.match(document.title, /Pedacinhos de Maria/, 'o nome na tela é o mesmo do texto');
});

test('a caixa fica no passo do telefone, desmarcada, opcional e associada ao texto', () => {
    const box = document.querySelector('#step-phone #input-whatsapp-consent');
    assert.ok(box, 'dentro de #step-phone');
    assert.equal(box.type, 'checkbox');
    assert.equal(box.hasAttribute('checked'), false);
    assert.equal(box.hasAttribute('required'), false);
    assert.equal(box.hasAttribute('disabled'), false);
    const label = box.closest('label');
    assert.equal(label.getAttribute('for'), 'input-whatsapp-consent', 'clicar no texto também marca');
    assert.ok(label.querySelector('#whatsapp-consent-text'));
    assert.equal(box.getAttribute('aria-describedby'), 'whatsapp-consent-note');
    assert.match(document.querySelector('#whatsapp-consent-note').textContent, /sem marcar/);
});

test('só existe uma caixa de consentimento e ela não está em nenhum outro passo', () => {
    assert.equal(document.querySelectorAll('#input-whatsapp-consent').length, 1);
    assert.equal(document.querySelectorAll('input[type="checkbox"]').length >= 1, true);
    for (const step of document.querySelectorAll('section.step')) {
        if (step.id !== 'step-phone') assert.equal(step.querySelector('#input-whatsapp-consent'), null, step.id);
    }
});
