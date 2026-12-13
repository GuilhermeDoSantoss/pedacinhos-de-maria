#!/usr/bin/env node
/**
 * Confere uma connection string do MongoDB ANTES de colocá-la no Render (rotação da credencial do Atlas).
 * Somente leitura: ping, usuário autenticado, papéis e privilégios (connectionStatus). Não cria nem altera nada.
 * A URI vem de MONGODB_URI_VERIFICAR e nunca é impressa.
 *
 * Uso (a partir da raiz do repositório, depois de "cd e2e && npm ci"):
 *   MONGODB_URI_VERIFICAR='<uri nova>' node scripts/homologacao/verificar-mongo.mjs
 * Saída 0: conecta, autentica e tem readWrite no banco da URI. Saída 1: falha ou privilégio insuficiente.
 */
import { createRequire } from 'node:module';

const require = createRequire(new URL('../../e2e/package.json', import.meta.url));
const { MongoClient } = require('mongodb');

const uri = process.env.MONGODB_URI_VERIFICAR;
if (!uri) {
    console.error('defina MONGODB_URI_VERIFICAR (a URI não é impressa)');
    process.exit(2);
}
const client = new MongoClient(uri, { serverSelectionTimeoutMS: 10_000, appName: 'pedacinho-rotacao-check' });
let failed = false;
const report = (ok, text) => { if (!ok) failed = true; console.log(`${ok ? 'OK   ' : 'FALHA'} ${text}`); };
try {
    await client.connect();
    const db = client.db(); // banco do caminho da URI
    const ping = await db.command({ ping: 1 });
    report(ping.ok === 1, `ping no banco "${db.databaseName}"`);
    report(db.databaseName !== 'test', 'a URI informa o banco da aplicação no caminho (não cai no banco "test")');

    const status = await db.command({ connectionStatus: 1, showPrivileges: true });
    const users = status.authInfo.authenticatedUsers.map((u) => `${u.user}@${u.db}`);
    report(users.length === 1, `autenticado como 1 usuário (${users.length})`);
    const roles = status.authInfo.authenticatedUserRoles.map((r) => `${r.role}@${r.db}`);
    console.log(`      papéis: ${roles.join(', ') || '(nenhum)'}`);
    const actionsOnDb = new Set(status.authInfo.authenticatedUserPrivileges
        .filter((p) => p.resource?.db === db.databaseName || p.resource?.db === '' || p.resource?.anyResource)
        .flatMap((p) => p.actions));
    const needed = ['find', 'insert', 'update', 'remove', 'createIndex', 'listIndexes', 'createCollection'];
    const missing = needed.filter((a) => !actionsOnDb.has(a));
    report(missing.length === 0, `privilégios mínimos da aplicação${missing.length ? ` — faltam: ${missing.join(', ')}` : ''}`);
    console.log(`      collMod: ${actionsOnDb.has('collMod') ? 'sim' : 'não'} (só necessário para mudar ORDER_RETENTION_DAYS ou a retenção dos avisos)`);
    const broad = roles.filter((r) => /^(atlasAdmin|root|readWriteAnyDatabase|dbAdminAnyDatabase|userAdminAnyDatabase|clusterAdmin)@/.test(r));
    report(broad.length === 0, `sem papéis amplos além do necessário${broad.length ? ` — encontrados: ${broad.join(', ')}` : ''}`);
} catch (err) {
    report(false, `conexão/autenticação: ${err.name}: ${String(err.message).replace(uri, '***').slice(0, 200)}`);
} finally {
    await client.close().catch(() => {});
}
process.exit(failed ? 1 : 0);
