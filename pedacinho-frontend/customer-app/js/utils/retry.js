/**
 * Executa `task` com um número LIMITADO de novas tentativas, esperando `delaysMs[i]` antes da tentativa i+2.
 * Só repete erros marcados como transitórios (`err.retryable === true`); qualquer outro erro sobe na hora.
 * Nunca repete para sempre: depois da última espera, o erro da última tentativa é devolvido.
 */
export async function withRetry(task, { delaysMs = [], onRetry = () => {}, sleep = defaultSleep } = {}) {
    for (let attempt = 0; ; attempt++) {
        try {
            return await task(attempt);
        } catch (err) {
            if (!err?.retryable || attempt >= delaysMs.length) throw err;
            onRetry({ attempt: attempt + 1, error: err, delayMs: delaysMs[attempt] });
            await sleep(delaysMs[attempt]);
        }
    }
}

function defaultSleep(ms) {
    return new Promise((resolve) => setTimeout(resolve, ms));
}
