import test from 'node:test';
import assert from 'node:assert/strict';
import { installFakeDom, ticketsIn, findTicket, columnOf, allTickets, makeOrder } from './fakeDom.mjs';

const { columns } = installFakeDom();
const { ColumnManager } = await import('../../kitchen-dashboard/js/modules/columnManager.js');
const { canNotifyReady } = await import('../../kitchen-dashboard/js/modules/orderRenderer.js');

function board(orders = [], { onAdvance = () => {}, onNotifyReady = () => {} } = {}) {
    const manager = new ColumnManager(onAdvance, onNotifyReady);
    manager.init(orders);
    return manager;
}

const notifyButton = (code) => findTicket(columns, code)?.querySelector('[data-role="notify-button"]') ?? null;

// ---------- 1. READY nunca é só visual ----------

test('não existe automação por tempo: o ColumnManager não tem como mover pedido para READY sozinho', () => {
    const manager = board([makeOrder({ orderCode: 'PM-OLD', status: 'PREPARING', createdAt: new Date(Date.now() - 3 * 3600_000).toISOString() })]);

    assert.equal(typeof manager.checkAutoReadyTransitions, 'undefined');
    assert.equal(columnOf(columns, 'PM-OLD'), 'PREPARING');
    assert.equal(findTicket(columns, 'PM-OLD').dataset.status, 'PREPARING');
});

test('o cronômetro continua funcionando: o selo muda de cor e o status do pedido não muda', () => {
    const manager = board([makeOrder({ orderCode: 'PM-T', status: 'PREPARING', timerState: 'GREEN' })]);

    assert.equal(manager.updateTimerState('PM-T', 'RED'), true); // virou vermelho agora
    assert.equal(manager.updateTimerState('PM-T', 'RED'), false); // já era vermelho
    assert.equal(manager.hasAnyRedTicket(), true);
    assert.equal(findTicket(columns, 'PM-T').dataset.timerState, 'RED');
    assert.equal(findTicket(columns, 'PM-T').querySelector('[data-role="timer-badge"]').textContent, 'Atrasado');
    assert.equal(columnOf(columns, 'PM-T'), 'PREPARING');
});

// ---------- 2. API + WebSocket sem duplicar ----------

test('resposta da API move o ticket na hora e o evento do WebSocket seguinte não duplica nem recria', () => {
    const manager = board([makeOrder({ orderCode: 'PM-1', status: 'PREPARING' })]);

    assert.equal(manager.applyServerOrder(makeOrder({ orderCode: 'PM-1', status: 'READY', timerState: null })), true);
    assert.equal(columnOf(columns, 'PM-1'), 'READY');
    const element = findTicket(columns, 'PM-1');

    assert.equal(manager.moveOrder('PM-1', 'READY'), false); // evento do WebSocket para o mesmo status
    assert.equal(findTicket(columns, 'PM-1'), element);
    assert.equal(allTickets(columns).length, 1);
});

test('evento atrasado ou repetido nunca faz o pedido voltar no fluxo', () => {
    const manager = board([makeOrder({ orderCode: 'PM-1', status: 'READY' })]);

    assert.equal(manager.moveOrder('PM-1', 'PREPARING'), false);
    assert.equal(manager.moveOrder('PM-1', 'RECEIVED'), false);
    assert.equal(columnOf(columns, 'PM-1'), 'READY');
});

test('evento de pedido desconhecido ou status desconhecido é ignorado sem erro', () => {
    const manager = board([makeOrder({ orderCode: 'PM-1', status: 'RECEIVED' })]);

    assert.equal(manager.moveOrder('PM-NAO-EXISTE', 'READY'), false);
    assert.equal(manager.moveOrder('PM-1', 'ALGO_NOVO'), false);
    assert.equal(columnOf(columns, 'PM-1'), 'RECEIVED');
});

test('pedido cancelado sai do board sem quebrar (CANCELLED não tem coluna)', () => {
    const manager = board([makeOrder({ orderCode: 'PM-1', status: 'RECEIVED' }), makeOrder({ orderCode: 'PM-2', status: 'RECEIVED' })]);

    assert.doesNotThrow(() => manager.moveOrder('PM-1', 'CANCELLED'));

    assert.equal(findTicket(columns, 'PM-1'), null);
    assert.equal(columnOf(columns, 'PM-2'), 'RECEIVED');
    assert.equal(manager.moveOrder('PM-1', 'READY'), false); // já não existe
});

test('ORDER_CREATED repetido não duplica o ticket', () => {
    const manager = board();
    manager.addOrder(makeOrder({ orderCode: 'PM-1' }));
    manager.addOrder(makeOrder({ orderCode: 'PM-1' }));

    assert.equal(allTickets(columns).length, 1);
});

test('pedido que nunca aparece no board (PENDING_PAYMENT/CANCELLED) é ignorado ao criar', () => {
    const manager = board();

    assert.equal(manager.applyServerOrder(makeOrder({ orderCode: 'PM-P', status: 'PENDING_PAYMENT' })), false);
    assert.equal(manager.applyServerOrder(makeOrder({ orderCode: 'PM-C', status: 'CANCELLED' })), false);
    assert.equal(allTickets(columns).length, 0);
});

// ---------- 3. ressincronização ----------

test('sync: cria o que faltou, avança o que estava atrasado e remove o que saiu da lista ativa', () => {
    const manager = board([
        makeOrder({ orderCode: 'PM-ATRASADO', status: 'RECEIVED' }),
        makeOrder({ orderCode: 'PM-SAIU', status: 'PREPARING' }),
        makeOrder({ orderCode: 'PM-IGUAL', status: 'READY' }),
    ]);
    const igual = findTicket(columns, 'PM-IGUAL');
    const token = manager.beginSync();

    manager.sync([
        makeOrder({ orderCode: 'PM-ATRASADO', status: 'READY', timerState: null }),
        makeOrder({ orderCode: 'PM-NOVO', status: 'PREPARING' }),
        makeOrder({ orderCode: 'PM-IGUAL', status: 'READY' }),
    ], token);

    assert.equal(columnOf(columns, 'PM-ATRASADO'), 'READY');
    assert.equal(columnOf(columns, 'PM-NOVO'), 'PREPARING');
    assert.equal(findTicket(columns, 'PM-SAIU'), null);
    assert.equal(findTicket(columns, 'PM-IGUAL'), igual, 'ticket inalterado não é recriado (sem flicker)');
    assert.equal(allTickets(columns).length, 3);
});

test('sync: tickets "Entregue" locais permanecem (mesma decisão de hoje para DELIVERED)', () => {
    const manager = board([makeOrder({ orderCode: 'PM-1', status: 'READY' })]);
    manager.applyServerOrder(makeOrder({ orderCode: 'PM-1', status: 'DELIVERED' }));
    const token = manager.beginSync();

    manager.sync([], token);

    assert.equal(columnOf(columns, 'PM-1'), 'DELIVERED');
});

test('sync: o que chegou depois do início da busca não é apagado por uma lista mais antiga', () => {
    const manager = board([]);
    const token = manager.beginSync(); // GET /kitchen/orders ainda em andamento
    manager.addOrder(makeOrder({ orderCode: 'PM-CHEGOU-DEPOIS', status: 'RECEIVED' })); // ORDER_CREATED pelo WebSocket

    manager.sync([], token); // a lista vinda do backend é anterior a esse pedido

    assert.equal(columnOf(columns, 'PM-CHEGOU-DEPOIS'), 'RECEIVED');
});

test('sync: lista mais antiga não faz um pedido retroceder', () => {
    const manager = board([makeOrder({ orderCode: 'PM-1', status: 'PREPARING' })]);
    const token = manager.beginSync();
    manager.moveOrder('PM-1', 'READY'); // evento do WebSocket durante o GET

    manager.sync([makeOrder({ orderCode: 'PM-1', status: 'PREPARING' })], token);

    assert.equal(columnOf(columns, 'PM-1'), 'READY');
});

// ---------- 4. botão de WhatsApp só em READY ----------

test('o botão de WhatsApp só existe com o pedido READY, em viagem e com telefone', () => {
    board([
        makeOrder({ orderCode: 'PM-RECEIVED', status: 'RECEIVED' }),
        makeOrder({ orderCode: 'PM-PREPARING', status: 'PREPARING' }),
        makeOrder({ orderCode: 'PM-READY', status: 'READY' }),
        makeOrder({ orderCode: 'PM-DELIVERED', status: 'DELIVERED' }),
        makeOrder({ orderCode: 'PM-DINEIN', status: 'READY', orderType: 'DINE_IN', phoneNumber: null }),
        makeOrder({ orderCode: 'PM-SEMFONE', status: 'READY', phoneNumber: null }),
    ]);

    assert.ok(notifyButton('PM-READY'));
    for (const code of ['PM-RECEIVED', 'PM-PREPARING', 'PM-DELIVERED', 'PM-DINEIN', 'PM-SEMFONE']) {
        assert.equal(notifyButton(code), null, code);
    }
});

test('canNotifyReady espelha a regra do backend (READY + viagem + telefone)', () => {
    assert.equal(canNotifyReady(makeOrder({ status: 'READY' })), true);
    assert.equal(canNotifyReady(makeOrder({ status: 'PREPARING' })), false);
    assert.equal(canNotifyReady(makeOrder({ status: 'READY', phoneNumber: '' })), false);
    assert.equal(canNotifyReady(makeOrder({ status: 'READY', orderType: 'DINE_IN' })), false);
});

test('o botão aparece quando o pedido vira READY e o clique chama onNotifyReady com o código', () => {
    const clicked = [];
    const manager = board([makeOrder({ orderCode: 'PM-1', status: 'PREPARING' })], { onNotifyReady: (code) => clicked.push(code) });
    assert.equal(notifyButton('PM-1'), null);

    manager.applyServerOrder(makeOrder({ orderCode: 'PM-1', status: 'READY', timerState: null }));
    notifyButton('PM-1').click();

    assert.deepEqual(clicked, ['PM-1']);
});

test('ocupado desabilita o botão; o resultado aparece no ticket, visível e com a classe do tipo', () => {
    const manager = board([makeOrder({ orderCode: 'PM-1', status: 'READY' })]);
    const button = notifyButton('PM-1');
    const notice = () => findTicket(columns, 'PM-1').querySelector('[data-role="notify-status"]');
    assert.ok(notice().classList.contains('hidden'));

    manager.setNotifyBusy('PM-1', true);
    assert.equal(button.disabled, true);
    manager.setNotifyBusy('PM-1', false);
    assert.equal(button.disabled, false);

    manager.showNotifyResult('PM-1', { kind: 'error', text: 'Falhou' });
    assert.equal(notice().textContent, 'Falhou');
    assert.ok(notice().classList.contains('ticket__notify-status--error'));
    assert.ok(!notice().classList.contains('hidden'));

    assert.doesNotThrow(() => manager.showNotifyResult('PM-NAO-EXISTE', { kind: 'ok', text: 'x' }));
    assert.doesNotThrow(() => manager.setNotifyBusy('PM-NAO-EXISTE', true));
});

test('o botão de avançar continua existindo em cada etapa, com o próximo status certo', () => {
    const advanced = [];
    board([
        makeOrder({ orderCode: 'PM-A', status: 'RECEIVED' }),
        makeOrder({ orderCode: 'PM-B', status: 'PREPARING' }),
        makeOrder({ orderCode: 'PM-C', status: 'READY' }),
    ], { onAdvance: (code, next) => advanced.push([code, next]) });

    for (const code of ['PM-A', 'PM-B', 'PM-C']) {
        findTicket(columns, code).querySelector('.ticket__action').click();
    }
    assert.deepEqual(advanced, [['PM-A', 'PREPARING'], ['PM-B', 'READY'], ['PM-C', 'DELIVERED']]);
});

test('init substitui o conteúdo anterior das colunas', () => {
    board([makeOrder({ orderCode: 'PM-1' })]);
    board([makeOrder({ orderCode: 'PM-2', status: 'PREPARING' })]);

    assert.equal(allTickets(columns).length, 1);
    assert.equal(ticketsIn(columns.PREPARING).length, 1);
});

// ---------- C2-E3b/E3c: recusa de avisos por WhatsApp (opt-out) — valores fictícios ----------

const { canRecordOptOut } = await import('../../kitchen-dashboard/js/modules/orderRenderer.js');

function optOutBoard(orders = [], { onOptOut = () => {}, onNotifyReady = () => {}, onAdvance = () => {} } = {}) {
    const manager = new ColumnManager(onAdvance, onNotifyReady, onOptOut);
    manager.init(orders);
    return manager;
}

const optOutButton = (code) => findTicket(columns, code)?.querySelector('[data-role="optout-button"]') ?? null;
const optOutStatus = (code) => findTicket(columns, code)?.querySelector('[data-role="optout-status"]') ?? null;

test('opt-out: o botão aparece em RECEIVED, PREPARING, READY e DELIVERED com telefone utilizável, inclusive no local', () => {
    optOutBoard([
        makeOrder({ orderCode: 'PM-R', status: 'RECEIVED' }),
        makeOrder({ orderCode: 'PM-P', status: 'PREPARING' }),
        makeOrder({ orderCode: 'PM-Y', status: 'READY' }),
        makeOrder({ orderCode: 'PM-D', status: 'DELIVERED' }),
        makeOrder({ orderCode: 'PM-L', status: 'READY', orderType: 'DINE_IN', phoneNumber: '(21) 3333-4444' }),
    ]);

    for (const code of ['PM-R', 'PM-P', 'PM-Y', 'PM-D', 'PM-L']) {
        const button = optOutButton(code);
        assert.ok(button, code);
        assert.equal(button.tagName, 'BUTTON');
        assert.equal(button.getAttribute('type'), 'button');
        assert.equal(button.textContent, 'Não receber WhatsApp');
        assert.equal(button.disabled, false);
        assert.match(button.getAttribute('aria-label'), new RegExp(`${code}`));
        assert.ok(button.getAttribute('aria-label').startsWith(button.textContent),
            'o nome acessível começa pelo texto visível (WCAG 2.5.3): quem usa comando de voz diz o que lê');
        const status = optOutStatus(code);
        assert.equal(status.getAttribute('role'), 'status');
        assert.equal(status.getAttribute('aria-live'), 'polite');
        assert.ok(status.classList.contains('hidden'));
    }
});

test('opt-out: sem telefone utilizável (ausente, vazio, curto ou longo demais) o botão não aparece', () => {
    optOutBoard([
        makeOrder({ orderCode: 'PM-N1', phoneNumber: null }),
        makeOrder({ orderCode: 'PM-N2', phoneNumber: '' }),
        makeOrder({ orderCode: 'PM-N3', phoneNumber: '123' }),
        makeOrder({ orderCode: 'PM-N4', phoneNumber: '219999988881234' }),
    ]);
    for (const code of ['PM-N1', 'PM-N2', 'PM-N3', 'PM-N4']) {
        assert.equal(optOutButton(code), null, code);
        assert.equal(optOutStatus(code), null, code);
    }
});

test('canRecordOptOut: telefone de 10 ou 11 dígitos (com ou sem formatação) e status exibido no quadro', () => {
    assert.equal(canRecordOptOut(makeOrder({ phoneNumber: '21999998888' })), true);
    assert.equal(canRecordOptOut(makeOrder({ phoneNumber: '(21) 3333-4444' })), true);
    assert.equal(canRecordOptOut(makeOrder({ phoneNumber: '2199999' })), false);
    assert.equal(canRecordOptOut(makeOrder({ status: 'CANCELLED' })), false);
    assert.equal(canRecordOptOut(makeOrder({ status: 'PENDING_PAYMENT' })), false);
});

test('opt-out: sem handler (uso antigo do ColumnManager) o botão não aparece e o ticket fica como antes', () => {
    board([makeOrder({ orderCode: 'PM-OLD1', status: 'READY' })]);
    assert.equal(optOutButton('PM-OLD1'), null);
    assert.ok(notifyButton('PM-OLD1'));
});

test('opt-out: fica numa seção própria, depois do botão de avançar, separado das ações de status', () => {
    optOutBoard([makeOrder({ orderCode: 'PM-SEP', status: 'READY' })]);
    const ticket = findTicket(columns, 'PM-SEP');
    const kids = ticket.children;
    const actionIndex = kids.findIndex((n) => n.className === 'ticket__action');
    const sectionIndex = kids.findIndex((n) => n.className === 'ticket__optout');

    assert.ok(actionIndex >= 0 && sectionIndex > actionIndex);
    assert.equal(kids[sectionIndex].querySelector('[data-role="optout-button"]'), optOutButton('PM-SEP'));
    assert.equal(kids[actionIndex].textContent, 'Marcar como entregue');
    assert.ok(notifyButton('PM-SEP'), 'o aviso continua no lugar de antes');
});

test('opt-out: o clique chama onOptOut com o código, uma vez por clique, sem mudar o status do pedido', () => {
    const calls = [];
    optOutBoard([makeOrder({ orderCode: 'PM-CLK', status: 'PREPARING' })], { onOptOut: (code) => calls.push(code) });

    optOutButton('PM-CLK').click();

    assert.deepEqual(calls, ['PM-CLK']);
    assert.equal(columnOf(columns, 'PM-CLK'), 'PREPARING');
    assert.equal(findTicket(columns, 'PM-CLK').dataset.status, 'PREPARING');
});

test('opt-out: busy desabilita o botão com aria-busy e libera depois', () => {
    const manager = optOutBoard([makeOrder({ orderCode: 'PM-BSY', status: 'READY' })]);

    manager.setOptOutBusy('PM-BSY', true);
    assert.equal(optOutButton('PM-BSY').disabled, true);
    assert.equal(optOutButton('PM-BSY').getAttribute('aria-busy'), 'true');

    manager.setOptOutBusy('PM-BSY', false);
    assert.equal(optOutButton('PM-BSY').disabled, false);
    assert.equal(optOutButton('PM-BSY').getAttribute('aria-busy'), 'false');
});

test('opt-out registrado: mensagem de sucesso, botão vira "Recusa registrada" e o aviso daquele ticket é desabilitado', () => {
    const manager = optOutBoard([makeOrder({ orderCode: 'PM-OK', status: 'READY' }), makeOrder({ orderCode: 'PM-OTR', status: 'READY' })]);

    manager.setOptOutBusy('PM-OK', true);
    manager.showOptOutResult('PM-OK', { kind: 'ok', text: 'Recusa registrada: fictício.', recorded: true });
    manager.setOptOutBusy('PM-OK', false); // o recorder libera o busy depois do resultado

    const status = optOutStatus('PM-OK');
    assert.equal(status.textContent, 'Recusa registrada: fictício.');
    assert.ok(status.classList.contains('ticket__optout-status--ok'));
    assert.ok(!status.classList.contains('hidden'));
    assert.equal(optOutButton('PM-OK').disabled, true, 'liberar o busy não reabilita a recusa');
    assert.equal(optOutButton('PM-OK').textContent, 'Recusa registrada');
    assert.equal(optOutButton('PM-OK').getAttribute('aria-label'),
        'Recusa registrada: o cliente do pedido PM-OK não recebe avisos por WhatsApp',
        'o leitor de tela não anuncia a ação antiga, e o nome acessível começa pelo texto visível (WCAG 2.5.3)');
    assert.equal(notifyButton('PM-OK').disabled, true);
    assert.equal(notifyButton('PM-OK').getAttribute('aria-disabled'), 'true');

    manager.setNotifyBusy('PM-OK', false);
    assert.equal(notifyButton('PM-OK').disabled, true, 'o aviso não volta a ficar disponível');

    assert.equal(optOutButton('PM-OTR').disabled, false, 'outro ticket não é afetado');
    assert.equal(notifyButton('PM-OTR').disabled, false);
    assert.equal(columnOf(columns, 'PM-OK'), 'READY');
});

test('opt-out com resultado definitivo de erro ou incerto: mensagem no ticket e o botão continua disponível', () => {
    const manager = optOutBoard([makeOrder({ orderCode: 'PM-ERR', status: 'READY' })]);

    manager.showOptOutResult('PM-ERR', { kind: 'error', text: 'Não foi possível confirmar o registro.', recorded: null });
    manager.setOptOutBusy('PM-ERR', false);

    assert.equal(optOutStatus('PM-ERR').textContent, 'Não foi possível confirmar o registro.');
    assert.ok(optOutStatus('PM-ERR').classList.contains('ticket__optout-status--error'));
    assert.equal(optOutButton('PM-ERR').disabled, false, 'nova tentativa é permitida');
    assert.equal(notifyButton('PM-ERR').disabled, false);
});

test('opt-out: o estado da sessão sobrevive à mudança de coluna, ao sync e ao evento do WebSocket', () => {
    const manager = optOutBoard([makeOrder({ orderCode: 'PM-KEEP', status: 'PREPARING' })]);
    manager.showOptOutResult('PM-KEEP', { kind: 'ok', text: 'ok', recorded: true });

    manager.moveOrder('PM-KEEP', 'READY'); // evento do WebSocket recria o ticket
    assert.equal(notifyButton('PM-KEEP').disabled, true, 'o aviso nasce desabilitado');
    assert.equal(optOutButton('PM-KEEP').disabled, true);
    assert.equal(optOutButton('PM-KEEP').textContent, 'Recusa registrada');

    manager.sync([makeOrder({ orderCode: 'PM-KEEP', status: 'READY' })]);
    assert.equal(notifyButton('PM-KEEP').disabled, true);

    manager.applyServerOrder(makeOrder({ orderCode: 'PM-KEEP', status: 'DELIVERED' }));
    assert.equal(columnOf(columns, 'PM-KEEP'), 'DELIVERED');
    assert.equal(optOutButton('PM-KEEP').disabled, true);
});

test('opt-out: um resultado para pedido que não está no quadro não quebra nada (formulário por código)', () => {
    const manager = optOutBoard([makeOrder({ orderCode: 'PM-ON', status: 'READY' })]);

    manager.showOptOutResult('PM-FORA0001', { kind: 'ok', text: 'ok', recorded: true });
    manager.showOptOutResult(null, { kind: 'error', text: 'inválido', recorded: false });
    manager.setOptOutBusy('PM-FORA0001', true);

    assert.equal(optOutButton('PM-ON').disabled, false);
    assert.equal(allTickets(columns).length, 1);
});

test('opt-out: re-renderizar não duplica listeners (um clique = uma chamada depois de mover o ticket)', () => {
    const calls = [];
    const manager = optOutBoard([makeOrder({ orderCode: 'PM-LST', status: 'RECEIVED' })], { onOptOut: (code) => calls.push(code) });

    manager.moveOrder('PM-LST', 'PREPARING');
    manager.moveOrder('PM-LST', 'READY');
    manager.sync([makeOrder({ orderCode: 'PM-LST', status: 'READY' })]);
    optOutButton('PM-LST').click();

    assert.deepEqual(calls, ['PM-LST']);
    assert.equal(optOutButton('PM-LST').handlers.click.length, 1);
});

test('opt-out: nomes, códigos e mensagens com HTML viram texto, nunca elementos', () => {
    const evil = '<img src=x onerror="alert(1)">';
    const manager = optOutBoard([makeOrder({ orderCode: 'PM-XSS', status: 'READY', customerName: evil, observation: evil })]);
    manager.showOptOutResult('PM-XSS', { kind: 'error', text: evil, recorded: false });

    const ticket = findTicket(columns, 'PM-XSS');
    assert.equal(ticket.descendants().some((el) => el.tagName === 'IMG'), false);
    assert.equal(optOutStatus('PM-XSS').textContent, evil);
    assert.ok(ticket.textContent.includes(evil));
});
