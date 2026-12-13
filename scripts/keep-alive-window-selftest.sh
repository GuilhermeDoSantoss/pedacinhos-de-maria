#!/usr/bin/env bash
# Testes da decisão de horário do keep-alive (sem rede): scripts/keep-alive-window-selftest.sh
set -euo pipefail
S="$(dirname "$0")/keep-alive-window.sh"
fail=0
check() {
    local label="$1" utc="$2" expected="$3" got
    got="$("$S" --plano "$(date -u -d "2026-12-14 $utc:00" +%s)" | cut -d' ' -f1)"
    if [[ "$got" == "$expected" ]]; then echo "OK    $label ($utc UTC) -> $got"; else echo "FALHA $label ($utc UTC) -> $got, esperado $expected"; fail=1; fi
}
check "run atrasado de madrugada (como 01:41 UTC em 13/12)" "01:41" fora_da_janela
check "run atrasado de madrugada (como 05:14 UTC em 13/12)" "05:14" fora_da_janela
check "mais de 1 h antes da janela"                     "12:00" fora_da_janela
check "45 min antes da janela: espera o início"        "12:30" aguardar
check "início da janela (10:15 BRT)"                    "13:15" pingar
check "abertura do restaurante (11:00 BRT)"             "14:00" pingar
check "almoço (13:00 BRT)"                              "16:00" pingar
check "fechamento (15:30 BRT)"                          "18:30" pingar
check "depois do fim da janela"                         "18:45" fora_da_janela
check "noite"                                           "22:50" fora_da_janela
duration="$("$S" --plano "$(date -u -d "2026-12-14 14:00:00" +%s)" | cut -d' ' -f3)"
[[ "$duration" == "17100" ]] && echo "OK    às 14:00 UTC pinga até 18:45 UTC (17100 s)" || { echo "FALHA duração $duration"; fail=1; }
exit "$fail"
