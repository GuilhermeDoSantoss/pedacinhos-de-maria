#!/usr/bin/env node
/**
 * Checagem SOMENTE LEITURA do banco de produção ANTES do merge da PR #1 (deploy da versão nova).
 * Procura dados que a versão nova trataria de forma diferente, sem alterar nada:
 *
 *  1. Imagens do cardápio em domínios que a nova CSP do Customer App bloqueia (img-src: o próprio site, data: e o
 *     backend de produção). Imagem bloqueada = cardápio sem foto.
 *  2. Pagamentos gravados pelo gateway SIMULADO (a master teve "fake" como padrão entre 23/10 e 06/11/2026) e
 *     pagamentos ainda ativos (CREATED/PENDING), que a reconciliação ou a tela do cliente voltariam a tocar.
 *  3. Pedidos parados em PENDING_PAYMENT (nunca chegam à cozinha sem pagamento confirmado).
 *  4. Conta OWNER existente e e-mails duplicados (o índice único de e-mail já existia; aqui só confirma).
 *
 * Uso (raiz do repositório, depois de "cd e2e && npm ci"):
 *   MONGODB_URI_VERIFICAR='<uri ATUAL de produção>' node scripts/homologacao/verificar-dados-pre-merge.mjs
 * A URI nunca é impressa. Nenhum dado pessoal é impresso (só contagens, domínios e códigos de pedido mascarados).
 * Saída 0 = nada bloqueia o merge; 1 = há item a decidir antes (detalhado na saída).
 */
import { createRequire } from 'node:module';

const require = createRequire(new URL('../../e2e/package.json', import.meta.url));
const { MongoClient } = require('mongodb');

const uri = process.env.MONGODB_URI_VERIFICAR;
if (!uri) {
    console.error('defina MONGODB_URI_VERIFICAR (a URI não é impressa)');
    process.exit(2);
}
const CSP_IMAGE_HOSTS = new Set(['pedacinho-de-maria.onrender.com', 'pedacinho-backend-hml.onrender.com']);
const mask = (code) => (typeof code === 'string' && code.length > 4 ? `${code.slice(0, 3)}*****${code.slice(-2)}` : '***');
let blocking = false;
const out = (level, text) => {
    if (level === 'BLOQUEIA') blocking = true;
    console.log(`${level.padEnd(8)} ${text}`);
};

const client = new MongoClient(uri, { serverSelectionTimeoutMS: 10_000, appName: 'pedacinho-pre-merge-check', readPreference: 'secondaryPreferred' });
try {
    await client.connect();
    const db = client.db();
    out('INFO', `banco "${db.databaseName}"`);
    for (const name of ['orders', 'payments', 'users', 'meals', 'side_dishes', 'drinks', 'extras', 'ready_notifications']) {
        out('INFO', `${name}: ${await db.collection(name).estimatedDocumentCount()} documento(s)`);
    }

    // 1. imagens externas bloqueadas pela CSP
    const blocked = new Map();
    for (const name of ['meals', 'side_dishes', 'drinks']) {
        for await (const doc of db.collection(name).find({ imageUrl: { $type: 'string' } }, { projection: { imageUrl: 1, active: 1 } })) {
            let host = null;
            try {
                const url = new URL(doc.imageUrl);
                if (url.protocol === 'data:') continue;
                host = url.host;
            } catch {
                continue; // caminho relativo: servido pelo próprio Static Site, permitido
            }
            if (!CSP_IMAGE_HOSTS.has(host)) blocked.set(`${name}@${host}`, (blocked.get(`${name}@${host}`) ?? 0) + 1);
        }
    }
    if (blocked.size === 0) out('OK', 'imagens do cardápio: todas relativas ou em domínios permitidos pela CSP');
    for (const [key, count] of blocked) {
        out('BLOQUEIA', `imagens em domínio bloqueado pela CSP: ${key} (${count}). Antes do merge: mover as imagens para customer-app/uploads ou incluir o domínio em img-src da CSP do Customer App`);
    }

    // 2. pagamentos simulados e ativos
    const byProvider = await db.collection('payments').aggregate([{ $group: { _id: { provider: '$provider', status: '$status' }, n: { $sum: 1 } } }]).toArray();
    for (const row of byProvider) out('INFO', `payments provider=${row._id.provider ?? '-'} status=${row._id.status ?? '-'}: ${row.n}`);
    // O FakePaymentGateway grava provider="SANDBOX" (todas as versões); FAKE/fake por garantia.
    const simulated = await db.collection('payments').countDocuments({ provider: { $in: ['SANDBOX', 'FAKE', 'fake'] } });
    if (simulated > 0) {
        out('BLOQUEIA', `${simulated} pagamento(s) do gateway SIMULADO em produção. Decidir antes do merge: conferir se algum pedido foi liberado à cozinha por pagamento simulado e registrar; a versão nova não reconhece o provedor simulado em produção`);
    } else {
        out('OK', 'nenhum pagamento do gateway simulado');
    }
    const active = await db.collection('payments').find({ status: { $in: ['CREATED', 'PENDING'] } }, { projection: { order_code: 1, provider: 1, status: 1 } }).limit(20).toArray();
    if (active.length) {
        out('ATENÇÃO', `${active.length} pagamento(s) ainda ativos: ${active.map((p) => `${mask(p.order_code)}:${p.provider}/${p.status}`).join(', ')}. Com o PIX desligado eles não são cobrados de novo; revisar e encerrar pelo runner p4-ops se preciso`);
    } else {
        out('OK', 'nenhum pagamento ativo (CREATED/PENDING)');
    }

    // 3. pedidos aguardando pagamento
    const pendingOrders = await db.collection('orders').countDocuments({ status: 'PENDING_PAYMENT' });
    out(pendingOrders ? 'ATENÇÃO' : 'OK', `${pendingOrders} pedido(s) em PENDING_PAYMENT (não aparecem na cozinha; expiram pelo TTL dos pedidos)`);

    // 4. contas
    const owners = await db.collection('users').countDocuments({ role: 'OWNER', status: 'APPROVED' });
    out(owners > 0 ? 'OK' : 'BLOQUEIA', `${owners} conta(s) OWNER aprovada(s)${owners ? '' : ': sem OWNER ninguém aprova a cozinha; definir OWNER_EMAIL/OWNER_PASSWORD no Render'}`);
    const dupEmails = await db.collection('users').aggregate([
        { $group: { _id: { $toLower: '$email' }, n: { $sum: 1 } } }, { $match: { n: { $gt: 1 } } }, { $count: 'n' },
    ]).toArray();
    // O índice email_unique já existe e diferencia maiúsculas: duplicados assim não quebram o deploy, mas o login
    // normaliza para minúsculas e a conta com maiúsculas não consegue entrar.
    out(dupEmails[0]?.n ? 'ATENÇÃO' : 'OK', `e-mails duplicados ignorando maiúsculas: ${dupEmails[0]?.n ?? 0}`);

    const ttl = (await db.collection('orders').indexes()).find((i) => i.name === 'createdAt_ttl');
    out('INFO', `índice TTL de pedidos: ${ttl ? `${Math.round(ttl.expireAfterSeconds / 86400)} dia(s)` : 'ausente (será criado)'} — se diferente de ORDER_RETENTION_DAYS, o primeiro start executa collMod (exige privilégio além de readWrite)`);
} catch (err) {
    out('BLOQUEIA', `conexão/leitura: ${err.name}: ${String(err.message).replace(uri, '***').slice(0, 200)}`);
} finally {
    await client.close().catch(() => {});
}
console.log(blocking ? '\nResultado: há itens a decidir ANTES do merge da PR #1.' : '\nResultado: nenhum item dos dados bloqueia o merge da PR #1.');
process.exit(blocking ? 1 : 0);
