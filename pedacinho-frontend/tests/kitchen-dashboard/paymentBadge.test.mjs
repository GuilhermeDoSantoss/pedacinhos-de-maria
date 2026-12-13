/**
 * Regra de negócio no ticket da cozinha: quem está no balcão precisa saber, sem abrir nada, se o pedido JÁ FOI PAGO
 * (online, PIX confirmado) ou se é para COBRAR NO BALCÃO e em qual forma. Só "PIX" era ambíguo: um PIX pago online e
 * um PIX presencial apareciam iguais (risco de cobrar duas vezes ou de entregar sem cobrar).
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import { installFakeDom, makeOrder } from './fakeDom.mjs';

installFakeDom();
const { paymentBadge, createOrderTicket, formatPickupTime } = await import('../../kitchen-dashboard/js/modules/orderRenderer.js');

test('pedido ONLINE (só chega à cozinha depois do PIX confirmado): "Pago online"', () => {
    assert.deepEqual(paymentBadge({ paymentMode: 'ONLINE', paymentMethod: 'PIX' }), { text: 'Pago online · PIX', kind: 'paid' });
});

for (const [method, label] of [['CASH', 'Dinheiro'], ['PIX', 'PIX'], ['CREDIT_CARD', 'Crédito'], ['DEBIT_CARD', 'Débito']]) {
    test(`pedido de BALCÃO em ${label}: "Cobrar no balcão", nunca "pago"`, () => {
        const badge = paymentBadge({ paymentMode: 'AT_COUNTER', paymentMethod: method });
        assert.deepEqual(badge, { text: `Cobrar no balcão · ${label}`, kind: 'due' });
        assert.doesNotMatch(badge.text, /pago/i);
    });
}

test('pedido antigo sem paymentMode é tratado como balcão (padrão do backend)', () => {
    assert.equal(paymentBadge({ paymentMethod: 'CASH' }).kind, 'due');
});

test('o ticket mostra o selo de pagamento com a classe do estado', () => {
    const paid = createOrderTicket(makeOrder({ paymentMode: 'ONLINE', paymentMethod: 'PIX', status: 'RECEIVED' }), () => {}, () => {});
    assert.match(paid.textContent, /Pago online · PIX/);
    const due = createOrderTicket(makeOrder({ paymentMode: 'AT_COUNTER', paymentMethod: 'PIX', status: 'RECEIVED' }), () => {}, () => {});
    assert.match(due.textContent, /Cobrar no balcão · PIX/);
    assert.doesNotMatch(due.textContent, /Pago online/);
});

test('horário de retirada no ticket: HH:MM, sem os segundos que a API devolve', () => {
    assert.equal(formatPickupTime('15:15:00'), '15:15');
    assert.equal(formatPickupTime('12:30'), '12:30');
    assert.equal(formatPickupTime(undefined), '');
    const ticket = createOrderTicket(makeOrder({ pickupTime: '15:15:00', status: 'RECEIVED' }), () => {}, () => {});
    assert.match(ticket.textContent, /15:15/);
    assert.doesNotMatch(ticket.textContent, /15:15:00/);
});

