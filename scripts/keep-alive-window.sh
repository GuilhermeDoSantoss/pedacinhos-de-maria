#!/usr/bin/env bash
# Mantém o backend do Render acordado SOMENTE na janela de funcionamento do restaurante, que é quando um cold start
# vira espera para o cliente (medido: ~3 min com 0,1 CPU). Janela em UTC (Brasília = UTC-3, sem horário de verão):
#   início 13:15 UTC (10:15 BRT, antes da abertura às 11:00)   fim 18:45 UTC (15:45 BRT, depois do fechamento)
#
# O agendador do GitHub atrasa ou descarta execuções (observado em 12-13/12/2026: crons de 10:00 e 13:15 UTC rodando
# às 01:41 e 05:14 UTC). A versão anterior media a duração a partir da hora em que o job começava e, atrasada,
# pingava de madrugada e deixava o almoço descoberto. Aqui a decisão usa só o relógio:
#   - fora da janela (e a mais de 60 min do início): sai na hora, sem pingar;
#   - até 60 min antes do início: espera o início;
#   - dentro da janela: pinga a cada 4 min até o fim da janela.
#
# Uso: scripts/keep-alive-window.sh <url>          (executa)
#      scripts/keep-alive-window.sh --plano [epoch] (só imprime a decisão; usado nos testes)
set -euo pipefail

WINDOW_START="${KEEP_ALIVE_WINDOW_START:-13:15}"
WINDOW_END="${KEEP_ALIVE_WINDOW_END:-18:45}"
EARLY_SECONDS=$((60 * 60))
INTERVAL_SECONDS="${KEEP_ALIVE_INTERVAL_SECONDS:-240}"

plan() {
    local now="$1" day start end
    day="$(date -u -d "@$now" +%Y-%m-%d)"
    start="$(date -u -d "$day $WINDOW_START:00" +%s)"
    end="$(date -u -d "$day $WINDOW_END:00" +%s)"
    if (( now >= end || now < start - EARLY_SECONDS )); then
        echo "fora_da_janela 0 0"
    elif (( now < start )); then
        echo "aguardar $((start - now)) $((end - start))"
    else
        echo "pingar 0 $((end - now))"
    fi
}

if [[ "${1:-}" == "--plano" ]]; then
    plan "${2:-$(date -u +%s)}"
    exit 0
fi

URL="${1:?informe a URL do keep-alive}"
read -r mode wait_seconds duration <<<"$(plan "$(date -u +%s)")"
echo "KEEP_ALIVE_PLAN mode=$mode wait_s=$wait_seconds duration_s=$duration now_utc=$(date -u +%H:%M)"
if [[ "$mode" == "fora_da_janela" ]]; then
    exit 0
fi
sleep "$wait_seconds"
end_epoch=$(( $(date -u +%s) + duration ))
while (( $(date -u +%s) < end_epoch )); do
    if curl --silent --show-error --fail --max-time 120 -o /dev/null -H "X-Keep-Alive-Source: github-actions-window" "$URL"; then
        echo "KEEP_ALIVE_SUCCESS at=$(date -u +%H:%M:%S)"
    else
        echo "KEEP_ALIVE_FAILURE at=$(date -u +%H:%M:%S)"
    fi
    sleep "$INTERVAL_SECONDS"
done
echo "KEEP_ALIVE_END at=$(date -u +%H:%M:%S)"
