/**
 * Ambiente local de demonstração para as capturas de tela e o vídeo do README.
 *
 * Reaproveita a stack do E2E local (e2e/lib): backend real (jar), MongoDB e SQS (ElasticMQ) descartáveis em Docker,
 * as duas Lambdas reais e os frontends servidos em http://localhost:5500. A OpenPix e a Meta são SIMULADAS: nada aqui
 * cria cobrança real nem envia mensagem real.
 *
 * O cardápio do E2E é trocado por um cardápio de demonstração com as fotos reais dos pratos que já estão no
 * repositório (pedacinho-frontend/customer-app/uploads/images). Preços, descrições, nomes de clientes e telefones são
 * FICTÍCIOS.
 */
import { createRequire } from 'node:module';
import { startStack, SECRETS, PORTS } from '../../../e2e/lib/stack.mjs';
import { api, login, postWebhook } from '../../../e2e/lib/api.mjs';
import { loadHandler, WebhookGateway, SqsConsumerPoller } from '../../../e2e/lib/lambdas.mjs';

const require = createRequire(new URL('../../../e2e/package.json', import.meta.url));
export const { chromium } = require('playwright');
export { SECRETS, api, login, postWebhook };
export const FRONT = 'http://localhost:5500';

const IMG = 'uploads/images';
const MEALS = [
    ['Feijoada completa', 'Feijão preto com carnes, arroz, couve e farofa.', '32.90', 'main-meals/pratos/feijoada.jpeg', 'DAILY', 30],
    ['Bife a cavalo', 'Bife grelhado com ovo frito, arroz e feijão.', '29.90', 'main-meals/pratos/bife-a-cavalo.jpeg', 'FIXED', 20],
    ['Frango grelhado', 'Filé de frango grelhado, arroz e feijão.', '26.90', 'main-meals/pratos/frango-grelhado.jpg', 'FIXED', 20],
    ['Strogonoff de frango', 'Strogonoff cremoso com arroz e batata palha.', '27.90', 'main-meals/pratos/strogonoff-de-frango-receita.webp', 'FIXED', 20],
    ['Costela com batata', 'Costela bovina assada com batatas.', '34.90', 'main-meals/pratos/costela-com-batata.jpg', 'FIXED', 35],
    ['Linguiça acebolada', 'Linguiça na chapa com cebola, arroz e feijão.', '25.90', 'main-meals/pratos/linguica-acebolada.jpg', 'FIXED', 20],
];
const SIDES = [
    ['Batata frita', '6.50', 'side-dishes/acompanhamentos/fritas.jpeg'],
    ['Purê de batata', '5.50', 'side-dishes/acompanhamentos/pure-batata.jpeg'],
    ['Salada de legumes', '5.00', 'side-dishes/acompanhamentos/salada-legumes.jpeg'],
    ['Couve refogada', '4.50', 'side-dishes/acompanhamentos/couve.jpg'],
    ['Maionese', '5.00', 'side-dishes/acompanhamentos/maionese.jpg'],
    ['Feijão fradinho', '5.00', 'side-dishes/acompanhamentos/feijao-fradinho.jpeg'],
];
const EXTRAS = [['Ovo frito', '3.00'], ['Farofa da casa', '2.50'], ['Porção de bacon', '4.00']];
const DRINKS = [
    ['Guaraná lata', '6.00', 'drinks/guarana.webp'],
    ['Coca-Cola lata', '6.50', 'drinks/coca-normal.webp'],
    ['Fanta laranja', '6.00', 'drinks/fanta-laranja.webp'],
    ['Água com gás', '4.00', 'drinks/agua-com-gas.jpg'],
];

async function seedDemoCatalog(db) {
    for (const name of ['meals', 'side_dishes', 'extras', 'drinks', 'orders', 'payments']) await db.collection(name).deleteMany({});
    await db.collection('meals').insertMany(MEALS.map(([name, description, price, image, type, prep], i) => ({
        name, description, price, imageUrl: `${IMG}/${image}`, estimatedPrepTimeMinutes: prep, type, active: true,
        displayOrder: i + 1, requiresSideDish: true,
    })));
    await db.collection('side_dishes').insertMany(SIDES.map(([name, price, image], i) => ({
        name, description: '', price, imageUrl: `${IMG}/${image}`, active: true, displayOrder: i + 1,
    })));
    await db.collection('extras').insertMany(EXTRAS.map(([name, price], i) => ({ name, price, active: true, displayOrder: i + 1 })));
    await db.collection('drinks').insertMany(DRINKS.map(([name, price, image], i) => ({
        name, description: '', price, imageUrl: `${IMG}/${image}`, active: true, displayOrder: i + 1,
    })));
}

/** Contas fictícias da cozinha para a tela do Admin: duas aguardando aprovação e uma aprovada. */
async function seedStaff() {
    const people = [['Ana Ribeiro', 'ana.cozinha'], ['Bruno Lima', 'bruno.cozinha'], ['Carla Mendes', 'carla.cozinha']];
    for (const [name, user] of people) {
        await api('/api/v1/auth/register', { method: 'POST', body: { name, email: `${user}@exemplo.test`, password: 'Demo#Cozinha2026' } });
    }
    const token = await login();
    const users = await api('/api/v1/admin/users?status=PENDING', { token });
    const carla = (users.json ?? []).find((u) => /carla/.test(u.email));
    if (carla) await api(`/api/v1/admin/users/${carla.id}/approve`, { method: 'PATCH', token });
}

export async function startDemo() {
    const stack = await startStack();
    process.env.PAYMENT_EVENTS_QUEUE_URL = stack.queueUrl;
    process.env.OPENPIX_WEBHOOK_PUBLIC_KEY = stack.openpix.publicKeyBase64;
    process.env.SPRING_BASE_URL = `http://127.0.0.1:${PORTS.backend}`;
    process.env.CONSUMER_SPRING_HMAC_SECRET = SECRETS.hmac;
    const webhook = await new WebhookGateway({ handler: loadHandler('webhook-lambda') }).start(PORTS.webhook);
    const consumer = new SqsConsumerPoller({ sqs: stack.sqs, queueUrl: stack.queueUrl, handler: loadHandler('consumer-lambda') }).start();
    await seedDemoCatalog(stack.db);
    await seedStaff();
    return {
        ...stack,
        webhook,
        consumer,
        /** Confirma, pelo caminho real (webhook assinado → SQS → consumer com HMAC → backend), um PIX SIMULADO. */
        async payOnline(orderCode) {
            const payment = await stack.db.collection('payments').findOne({ order_code: orderCode });
            stack.openpix.setStatus(payment.payment_id, 'COMPLETED');
            return postWebhook(webhook.url, stack.openpix.webhook('OPENPIX:CHARGE_COMPLETED', payment.payment_id));
        },
        async stopAll() {
            await consumer.stop();
            await webhook.stop();
            await stack.stop();
        },
    };
}

/** Fuso em que agora é meio-dia: o Customer App valida a retirada (11:00–15:30) com o relógio do navegador. */
export function noonTimezone() {
    const offset = ((12 - new Date().getUTCHours() + 36) % 24) - 12;
    if (offset === 0) return 'Etc/UTC';
    return offset > 0 ? `Etc/GMT-${offset}` : `Etc/GMT+${-offset}`;
}

export const CUSTOMER = { name: 'Marina', phone: '21900000001', pickup: '13:30' };
