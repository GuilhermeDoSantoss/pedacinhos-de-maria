export const AVAILABILITY = Object.freeze({
    AVAILABLE: 'available',
    UNAVAILABLE: 'unavailable',
    UNKNOWN: 'unknown',
});

const KNOWN_STATES = new Set(Object.values(AVAILABILITY));

/**
 * Guarda por pouco tempo a resposta do backend sobre o pagamento online, para a mesma tela e o envio do pedido
 * não repetirem a consulta, e junta consultas simultâneas em uma só. Resposta inesperada ou falha viram
 * "unknown", que nunca habilita o PIX e é lembrada por menos tempo para o cliente poder tentar de novo logo.
 */
export function createAvailabilityChecker({
    fetchAvailability,
    ttlMs = 30_000,
    unknownTtlMs = 5_000,
    now = () => Date.now(),
}) {
    let cached = null;
    let inFlight = null;

    function peek() {
        if (!cached) return null;
        const age = now() - cached.at;
        const ttl = cached.state === AVAILABILITY.UNKNOWN ? unknownTtlMs : ttlMs;
        return age >= 0 && age < ttl ? cached.state : null;
    }

    function check() {
        const fresh = peek();
        if (fresh !== null) return Promise.resolve(fresh);
        if (!inFlight) {
            inFlight = Promise.resolve()
                .then(fetchAvailability)
                .then((state) => (KNOWN_STATES.has(state) ? state : AVAILABILITY.UNKNOWN))
                .catch(() => AVAILABILITY.UNKNOWN)
                .then((state) => {
                    cached = { state, at: now() };
                    inFlight = null;
                    return state;
                });
        }
        return inFlight;
    }

    return { check, peek };
}
