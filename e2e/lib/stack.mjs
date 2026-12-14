/**
 * Sobe a stack do E2E local, toda na máquina (nenhum provedor externo):
 *   MongoDB 7 e ElasticMQ (SQS) em Docker, ou os já fornecidos por E2E_MONGO_URI / E2E_SQS_ENDPOINT (CI);
 *   backend real (jar do Spring Boot) com OpenPix e Meta simulados;
 *   Lambdas reais de webhook e consumer; frontends estáticos.
 *
 * Segredos (JWT, HMAC, AppID, token da Meta, senha da conta OWNER) são gerados a cada execução e nunca impressos.
 */
import { spawn, execFileSync } from 'node:child_process';
import { randomBytes } from 'node:crypto';
import { createWriteStream, existsSync, readdirSync, readFileSync, mkdirSync } from 'node:fs';
import http from 'node:http';
import { extname, join, normalize } from 'node:path';
import { fileURLToPath } from 'node:url';
import { SQSClient, CreateQueueCommand, GetQueueAttributesCommand, GetQueueUrlCommand, PurgeQueueCommand } from '@aws-sdk/client-sqs';
import { MongoClient } from 'mongodb';
import { FakeOpenPix } from './fakeOpenPix.mjs';
import { FakeMeta } from './fakeMeta.mjs';

export const repoRoot = fileURLToPath(new URL('../../', import.meta.url));
export const artifactsDir = process.env.E2E_ARTIFACTS_DIR ?? join(repoRoot, 'target', 'e2e');

export const PORTS = { backend: 8080, frontend: 5500, openpix: 18101, meta: 18102, webhook: 18103 };
const secret = () => randomBytes(32).toString('hex');

export const SECRETS = {
    jwt: secret() + secret(),
    hmac: secret(),
    openpixAppId: `e2e-${secret()}`,
    metaToken: `e2e-${secret()}`,
    ownerEmail: 'dona@e2e.local',
    ownerPassword: `E2e-${secret().slice(0, 20)}`,
};
export const META_PHONE_ID = '100000000000001';

const containers = [];

function docker(args) {
    return execFileSync('docker', args, { encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'] }).trim();
}

async function waitUntil(check, timeoutMs, label) {
    const deadline = Date.now() + timeoutMs;
    let lastError;
    while (Date.now() < deadline) {
        try {
            if (await check()) return;
        } catch (err) {
            lastError = err;
        }
        await new Promise((r) => setTimeout(r, 500));
    }
    throw new Error(`tempo esgotado: ${label}${lastError ? ` (${lastError.message})` : ''}`);
}

async function startInfra() {
    let mongoUri = process.env.E2E_MONGO_URI;
    let sqsEndpoint = process.env.E2E_SQS_ENDPOINT;
    if (!mongoUri) {
        const name = `e2e-mongo-${process.pid}`;
        docker(['run', '-d', '--rm', '--name', name, '-p', '127.0.0.1:27017:27017', 'mongo:7.0']);
        containers.push(name);
        mongoUri = 'mongodb://127.0.0.1:27017';
    }
    if (!sqsEndpoint) {
        const name = `e2e-sqs-${process.pid}`;
        docker(['run', '-d', '--rm', '--name', name, '-p', '127.0.0.1:9324:9324',
            '-v', `${join(repoRoot, 'e2e/config/elasticmq.conf')}:/opt/elasticmq.conf:ro`,
            'softwaremill/elasticmq-native:1.6.11']);
        containers.push(name);
        sqsEndpoint = 'http://127.0.0.1:9324';
    }
    return { mongoUri, sqsEndpoint };
}

/** Frontends estáticos, como os Static Sites do Render (sem cabeçalhos extras: a CSP vem da meta tag). */
function startStaticServer(port) {
    const root = join(repoRoot, 'pedacinho-frontend');
    const types = { '.html': 'text/html; charset=utf-8', '.js': 'text/javascript', '.css': 'text/css', '.svg': 'image/svg+xml',
        '.webp': 'image/webp', '.jpeg': 'image/jpeg', '.jpg': 'image/jpeg', '.avif': 'image/avif', '.png': 'image/png', '.json': 'application/json' };
    const server = http.createServer((req, res) => {
        const path = normalize(decodeURIComponent(new URL(req.url, 'http://x').pathname)).replace(/^(\.\.[/\\])+/, '');
        let file = join(root, path);
        if (file.endsWith('/')) file = join(file, 'index.html');
        if (!file.startsWith(root) || !existsSync(file)) {
            res.writeHead(404);
            return res.end('not found');
        }
        res.writeHead(200, { 'content-type': types[extname(file)] ?? 'application/octet-stream', 'cache-control': 'no-store' });
        res.end(readFileSync(file));
    });
    return new Promise((resolve) => server.listen(port, '127.0.0.1', () => resolve(server)));
}

function findJar() {
    const dir = join(repoRoot, 'target');
    const jar = existsSync(dir) && readdirSync(dir).find((f) => /^pedacinho-backend-.*\.jar$/.test(f));
    if (!jar) throw new Error('jar do backend não encontrado: rode "mvn -DskipTests package" antes do E2E');
    return join(dir, jar);
}

/** Data de hoje em São Paulo (AAAA-MM-DD), para montar instantes do relógio da política de retirada. */
export function saoPauloToday() {
    return new Intl.DateTimeFormat('en-CA', { timeZone: 'America/Sao_Paulo' }).format(new Date());
}

/** Instante em que a política de retirada deve "estar": agora, se já for 11:00–14:30 em São Paulo; senão, 12:00 de hoje. */
export function pickupClockStart() {
    const now = new Date();
    const spHour = Number(new Intl.DateTimeFormat('en-GB', { timeZone: 'America/Sao_Paulo', hour: '2-digit', hourCycle: 'h23' }).format(now));
    if (spHour >= 11 && spHour < 14) return null;
    const day = new Intl.DateTimeFormat('en-CA', { timeZone: 'America/Sao_Paulo' }).format(now);
    return `${day}T12:00:00-03:00`;
}

export async function startBackend({ mongoUri, extraEnv = {}, logName = 'backend.log', port = PORTS.backend }) {
    mkdirSync(artifactsDir, { recursive: true });
    const logPath = join(artifactsDir, logName);
    const log = createWriteStream(logPath);
    const shift = pickupClockStart();
    const env = {
        PATH: process.env.PATH,
        HOME: process.env.HOME,
        JAVA_HOME: process.env.JAVA_HOME ?? '',
        JAVA_TOOL_OPTIONS: process.env.JAVA_TOOL_OPTIONS ?? '',
        SPRING_PROFILES_ACTIVE: 'e2e',
        PORT: String(port),
        MONGODB_URI: `${mongoUri.replace(/\/$/, '')}/pt_test_e2e`,
        JWT_SECRET: SECRETS.jwt,
        PAYMENT_EVENTS_HMAC_SECRET: SECRETS.hmac,
        CORS_ALLOWED_ORIGINS: `http://localhost:${PORTS.frontend},http://127.0.0.1:${PORTS.frontend}`,
        OWNER_EMAIL: SECRETS.ownerEmail,
        OWNER_PASSWORD: SECRETS.ownerPassword,
        OWNER_NAME: 'Dona E2E',
        PAYMENT_PROVIDER: 'openpix',
        APP_OPENPIX_BASE_URL: `http://127.0.0.1:${PORTS.openpix}`,
        APP_OPENPIX_APP_ID: SECRETS.openpixAppId,
        APP_OPENPIX_READ_TIMEOUT_MS: '1500',
        APP_PAYMENT_ONLINE_CREATION_ENABLED: 'true',
        WHATSAPP_API_URL: `http://127.0.0.1:${PORTS.meta}`,
        WHATSAPP_PHONE_NUMBER_ID: META_PHONE_ID,
        WHATSAPP_ACCESS_TOKEN: SECRETS.metaToken,
        APP_WHATSAPP_ENABLED: 'true',
        ...(shift ? { APP_ORDER_PICKUP_POLICY_START_AT: shift } : {}),
        ...extraEnv,
    };
    const proc = spawn('java', ['-jar', findJar()], { env, stdio: ['ignore', 'pipe', 'pipe'] });
    proc.stdout.pipe(log);
    proc.stderr.pipe(log);
    let exited = false;
    proc.on('exit', () => { exited = true; });
    // Falha na hora se o processo encerrar (ex.: configuração recusada no startup), em vez de esperar o tempo todo.
    const deadline = Date.now() + 120_000;
    for (;;) {
        if (exited) throw new Error(`backend encerrou; ver ${logPath}`);
        if (Date.now() > deadline) {
            proc.kill('SIGKILL');
            throw new Error(`tempo esgotado: backend pronto; ver ${logPath}`);
        }
        try {
            const res = await fetch(`http://127.0.0.1:${port}/api/v1/payments/availability`);
            if (res.status === 200) break;
        } catch { /* ainda subindo */ }
        await new Promise((r) => setTimeout(r, 500));
    }
    return {
        proc,
        logPath,
        base: `http://127.0.0.1:${port}`,
        wsUrl: `ws://127.0.0.1:${port}/ws`,
        readLog: () => readFileSync(logPath, 'utf8'),
        stop: () => new Promise((resolve) => {
            if (exited) return resolve();
            proc.once('exit', resolve);
            proc.kill('SIGTERM');
        }),
    };
}

function removeContainers() {
    for (const name of containers.splice(0)) {
        try { docker(['rm', '-f', name]); } catch { /* já removido */ }
    }
}

export async function startStack() {
    findJar(); // falha ANTES de subir qualquer contêiner se o backend não foi empacotado
    const started = { mongo: null, openpix: null, meta: null };
    try {
        return await startStackUnsafe(started);
    } catch (err) {
        // Preparo falhou no meio: não deixa contêineres, servidores nem conexões abertas (o processo ficaria preso).
        await started.openpix?.stop().catch(() => {});
        await started.meta?.stop().catch(() => {});
        await started.mongo?.close().catch(() => {});
        removeContainers();
        throw err;
    }
}

async function startStackUnsafe(started) {
    const infra = await startInfra();

    process.env.AWS_REGION = 'us-east-1';
    process.env.AWS_ACCESS_KEY_ID = 'e2e';
    process.env.AWS_SECRET_ACCESS_KEY = 'e2e';
    process.env.AWS_ENDPOINT_URL_SQS = infra.sqsEndpoint;
    const sqs = new SQSClient({ endpoint: infra.sqsEndpoint });
    await waitUntil(async () => {
        await sqs.send(new CreateQueueCommand({ QueueName: 'payment-events-dlq' }));
        return true;
    }, 60_000, 'ElasticMQ pronto');
    // Em CI o ElasticMQ sobe sem o arquivo de configuração: cria as filas com a mesma redrive policy.
    const dlqUrl = (await sqs.send(new GetQueueUrlCommand({ QueueName: 'payment-events-dlq' }))).QueueUrl;
    const dlqArn = (await sqs.send(new GetQueueAttributesCommand({ QueueUrl: dlqUrl, AttributeNames: ['QueueArn'] }))).Attributes.QueueArn;
    await sqs.send(new CreateQueueCommand({
        QueueName: 'payment-events',
        Attributes: {
            VisibilityTimeout: '2',
            RedrivePolicy: JSON.stringify({ deadLetterTargetArn: dlqArn, maxReceiveCount: '3' }),
        },
    })).catch(() => { /* já criada pelo elasticmq.conf com a mesma topologia */ });
    const queueUrl = (await sqs.send(new GetQueueUrlCommand({ QueueName: 'payment-events' }))).QueueUrl;
    await sqs.send(new PurgeQueueCommand({ QueueUrl: queueUrl })).catch(() => {});
    await sqs.send(new PurgeQueueCommand({ QueueUrl: dlqUrl })).catch(() => {});

    const mongo = await new MongoClient(infra.mongoUri).connect();
    started.mongo = mongo;
    const db = mongo.db('pt_test_e2e');
    await db.dropDatabase();
    await seedCatalog(db);

    const openpix = await new FakeOpenPix({ appId: SECRETS.openpixAppId }).start(PORTS.openpix);
    started.openpix = openpix;
    const meta = await new FakeMeta({ phoneNumberId: META_PHONE_ID, accessToken: SECRETS.metaToken }).start(PORTS.meta);
    started.meta = meta;
    const backend = await startBackend({ mongoUri: infra.mongoUri });
    const staticServer = await startStaticServer(PORTS.frontend);

    return {
        infra, sqs, queueUrl, dlqUrl, mongo, db, openpix, meta, backend, staticServer,
        async stop() {
            await backend.stop();
            await openpix.stop();
            await meta.stop();
            await new Promise((r) => staticServer.close(r));
            await mongo.close();
            removeContainers();
        },
    };
}

/** Catálogo fixo do E2E (preços como string, como o Spring Data grava BigDecimal), com imagens reais do app. */
export const CATALOG = {
    meal: { name: 'Feijoada E2E', price: '28.90', image: 'uploads/images/main-meals/pratos/feijoada.jpeg' },
    side: { name: 'Fritas E2E', price: '6.50', image: 'uploads/images/side-dishes/acompanhamentos/fritas.jpeg' },
    drink: { name: 'Guaraná E2E', price: '5.00', image: 'uploads/images/drinks/guarana.webp' },
};

async function seedCatalog(db) {
    const { meal, side, drink } = CATALOG;
    await db.collection('meals').insertOne({
        name: meal.name, description: 'Prato de teste do E2E', price: meal.price, imageUrl: meal.image,
        estimatedPrepTimeMinutes: 25, type: 'FIXED', active: true, displayOrder: 1, requiresSideDish: true,
    });
    await db.collection('side_dishes').insertOne({
        name: side.name, description: 'Acompanhamento de teste', price: side.price, imageUrl: side.image, active: true, displayOrder: 1,
    });
    await db.collection('drinks').insertOne({
        name: drink.name, description: 'Bebida de teste', price: drink.price, imageUrl: drink.image, active: true, displayOrder: 1,
    });
}
