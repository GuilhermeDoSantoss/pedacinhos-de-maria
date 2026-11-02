#!/usr/bin/env bash
# S35: execução local dos testes com isolamento fail-closed.
#
# Uso (na raiz do projeto):   scripts/test-isolated.sh [argumentos extras do Maven]
#
# Garantias, todas SEM fallback (se qualquer uma falhar, o script termina com erro ANTES do Maven):
#   1. roda num namespace de rede novo (unshare --user --map-root-user --net): sem rota para fora;
#   2. PROVA o isolamento antes dos testes: só a interface "lo", nenhuma rota e conexão externa falha;
#   3. o Maven roda com ambiente limpo (env -i + lista de variáveis permitidas): nenhuma URI, senha ou
#      token herdado do shell chega aos testes;
#   4. Maven em modo offline (-o): as dependências precisam estar no ~/.m2 (veja o README do S35).
#
# Este script NÃO muda o que o Maven executa: contextos que exigem banco (@Tag mongo-integration) continuam
# excluídos por padrão pelo pom.xml; eles só rodam no CI, contra um MongoDB descartável.
# O argumento -Dtest.excluded.groups= (que libera esses testes) é EXCLUSIVO do CI (backend-tests.yml): aqui não
# há MongoDB nem rede, então o script o RECUSA em vez de reproduzir um erro de conexão.
set -Eeuo pipefail

SELF="$(readlink -f "${BASH_SOURCE[0]}")"
PROJECT_ROOT="$(cd "$(dirname "$SELF")/.." && pwd)"

# Variáveis que o Maven pode receber. Tudo mais (MONGODB_URI, SPRING_*, OWNER_*, tokens...) é descartado.
ALLOWED_ENV=(PATH HOME JAVA_HOME LANG LC_ALL TERM TZ)

die() {
  echo "ISOLAMENTO NÃO ESTABELECIDO: $*" >&2
  exit 1
}

# O modo de integração (-Dtest.excluded.groups=...) só existe no CI, que fornece um MongoDB descartável.
reject_integration_overrides() {
  local arg
  for arg in "$@"; do
    case "$arg" in
      -Dtest.excluded.groups|-Dtest.excluded.groups=*)
        die "'$arg' libera testes que exigem MongoDB. Esse modo é exclusivo do CI (backend-tests.yml); este script não tem MongoDB nem rede" ;;
    esac
  done
}

# ---- primitivas (o autoteste as substitui para simular falhas) ----
net_interfaces() { awk -F: 'NR>2 { gsub(/ /, "", $1); print $1 }' /proc/net/dev; }
route_entries() { awk 'NR>1 && $1 != "lo"' /proc/net/route; }
external_reachable() {
  timeout 3 bash -c 'exec 3<>/dev/tcp/1.1.1.1/443' >/dev/null 2>&1 ||
    timeout 3 bash -c 'exec 3<>/dev/tcp/2606:4700:4700::1111/443' >/dev/null 2>&1
}

assert_isolated_network() {
  local interfaces
  interfaces="$(net_interfaces | tr '\n' ' ' | sed 's/ *$//')"
  [[ "$interfaces" == "lo" ]] || die "interfaces de rede visíveis: '${interfaces:-nenhuma}' (esperado somente 'lo')"
  [[ -z "$(route_entries)" ]] || die "existem rotas de rede fora do loopback"
  if external_reachable; then
    die "uma conexão externa foi possível"
  fi
}

require_userns() {
  command -v unshare >/dev/null 2>&1 || die "'unshare' não encontrado"
  unshare --user --map-root-user --net true >/dev/null 2>&1 ||
    die "este sistema não permite criar um namespace de rede sem privilégio. Não existe modo sem isolamento: rode no CI (workflow backend-tests.yml)"
}

clean_env_run() {
  local args=() name
  for name in "${ALLOWED_ENV[@]}"; do
    if [[ -n "${!name+x}" ]]; then
      args+=("$name=${!name}")
    fi
  done
  env -i ${args[@]+"${args[@]}"} "$@"
}

inner_main() {
  reject_integration_overrides "$@"
  # lo é ligada só para testes que usem 127.0.0.1; não cria rota externa e é revalidado logo abaixo.
  if command -v ip >/dev/null 2>&1; then
    ip link set lo up >/dev/null 2>&1 || true
  fi
  assert_isolated_network
  cd "$PROJECT_ROOT"
  [[ -f pom.xml ]] || die "pom.xml não encontrado em $PROJECT_ROOT"
  local mvn_bin
  mvn_bin="$(command -v mvn)" || die "mvn não encontrado no PATH"
  clean_env_run "$mvn_bin" -B -ntp -o test "$@"
}

outer_main() {
  reject_integration_overrides "$@"
  require_userns
  exec unshare --user --map-root-user --net -- bash "$SELF" --inner "$@"
}

main() {
  case "${1:-}" in
    --inner) shift; inner_main "$@" ;;
    --probe) assert_isolated_network; echo "ISOLAMENTO OK" ;;
    *) outer_main "$@" ;;
  esac
}

if [[ "${BASH_SOURCE[0]}" == "$0" ]]; then
  main "$@"
fi
