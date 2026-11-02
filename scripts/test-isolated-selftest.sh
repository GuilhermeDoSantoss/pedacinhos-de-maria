#!/usr/bin/env bash
# S35: autoteste do script de execução isolada (N4 a N6). Não executa Maven, não usa o Atlas e não
# precisa de rede. Falhas simuladas substituem as primitivas do script; o isolamento real é provado,
# quando o sistema permite namespaces, por um namespace novo de verdade.
set -Eeuo pipefail

SELF_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=scripts/test-isolated.sh
source "$SELF_DIR/test-isolated.sh"
SCRIPT="$SELF_DIR/test-isolated.sh"

PASS=0; FAIL=0; SKIP=0
ok()   { PASS=$((PASS + 1)); echo "  PASS  $1"; }
bad()  { FAIL=$((FAIL + 1)); echo "  FAIL  $1"; }
skip() { SKIP=$((SKIP + 1)); echo "  SKIP  $1"; }

# expect_abort DESCRIÇÃO CÓDIGO...   (roda em subshell; deve sair com erro e sem "MAVEN-RAN")
expect_abort() {
  local description="$1" code="$2" output status
  set +e
  output="$( ( eval "$code" ) 2>&1 )"
  status=$?
  set -e
  if [[ $status -ne 0 && "$output" != *MAVEN-RAN* ]]; then ok "$description"; else bad "$description (status=$status)"; fi
}

expect_success() {
  local description="$1" code="$2" status
  set +e
  ( eval "$code" ) >/dev/null 2>&1
  status=$?
  set -e
  if [[ $status -eq 0 ]]; then ok "$description"; else bad "$description (status=$status)"; fi
}

echo "== N6: prova de isolamento de rede (primitivas simuladas)"
expect_abort "interface extra além de lo aborta" \
  "net_interfaces() { printf 'lo\neth0\n'; }; route_entries() { :; }; external_reachable() { return 1; }; assert_isolated_network"
expect_abort "nenhuma interface aborta" \
  "net_interfaces() { :; }; route_entries() { :; }; external_reachable() { return 1; }; assert_isolated_network"
expect_abort "rota fora do loopback aborta" \
  "net_interfaces() { echo lo; }; route_entries() { echo 'eth0 00000000'; }; external_reachable() { return 1; }; assert_isolated_network"
expect_abort "conexão externa possível aborta" \
  "net_interfaces() { echo lo; }; route_entries() { :; }; external_reachable() { return 0; }; assert_isolated_network"
expect_success "somente lo, sem rota e sem alcance externo passa" \
  "net_interfaces() { echo lo; }; route_entries() { :; }; external_reachable() { return 1; }; assert_isolated_network"

echo "== N5: sem namespace de rede não há execução"
expect_abort "unshare indisponível aborta antes do Maven" \
  "unshare() { return 1; }; clean_env_run() { echo MAVEN-RAN; }; outer_main"
expect_abort "unshare ausente no PATH aborta" \
  "PATH=/nonexistent; hash -r; require_userns"
expect_abort "require_userns aborta quando criar o namespace falha (verificação direta)" \
  "unshare() { return 1; }; require_userns"
expect_abort "inner_main aborta antes do Maven se o isolamento não for provado" \
  "net_interfaces() { printf 'lo\neth0\n'; }; mvn() { :; }; clean_env_run() { echo MAVEN-RAN; }; inner_main"
expect_abort "inner_main aborta antes do Maven se houver alcance externo" \
  "net_interfaces() { echo lo; }; route_entries() { :; }; external_reachable() { return 0; }; mvn() { :; }; clean_env_run() { echo MAVEN-RAN; }; inner_main"

echo "== modo de integração é exclusivo do CI"
expect_abort "-Dtest.excluded.groups= é recusado antes do Maven" \
  "require_userns() { echo MAVEN-RAN; }; outer_main -Dtest.excluded.groups="
expect_abort "-Dtest.excluded.groups=outra-coisa também é recusado" \
  "require_userns() { echo MAVEN-RAN; }; outer_main -Dfoo=bar -Dtest.excluded.groups=outra"
expect_abort "inner_main também recusa (defesa em profundidade)" \
  "net_interfaces() { echo lo; }; route_entries() { :; }; external_reachable() { return 1; }; mvn() { :; }; clean_env_run() { echo MAVEN-RAN; }; inner_main -Dtest.excluded.groups="
expect_success "argumentos comuns do Maven continuam aceitos" \
  "reject_integration_overrides -Dtest=MongoIsolationRulesTest -Dfoo=bar"

echo "== N4: ambiente limpo (uma URI hostil exportada nunca chega ao Maven)"
set +e
child_env="$(MONGODB_URI='mongodb://admin:SEGREDO@evil.invalid/producao' SPRING_DATA_MONGODB_URI='mongodb://evil.invalid/x' \
  SPRING_PROFILES_ACTIVE=prod OWNER_PASSWORD=segredo MERCADOPAGO_ACCESS_TOKEN=token-falso JWT_SECRET=jwt-falso \
  bash -c "source '$SCRIPT'; clean_env_run printenv" 2>&1)"
set -e
if grep -Eq '^(MONGODB_URI|SPRING_DATA_MONGODB_URI|SPRING_PROFILES_ACTIVE|OWNER_PASSWORD|MERCADOPAGO_ACCESS_TOKEN|JWT_SECRET)=' <<<"$child_env" \
   || grep -q 'SEGREDO' <<<"$child_env"; then
  bad "variáveis sensíveis vazaram para o processo filho"
else
  ok "nenhuma variável sensível chega ao processo filho"
fi
unexpected="$(cut -d= -f1 <<<"$child_env" | grep -vxE 'PATH|HOME|JAVA_HOME|LANG|LC_ALL|TERM|TZ' || true)"
if [[ -z "$unexpected" ]]; then ok "o filho recebe somente variáveis da lista de permitidas"; else bad "variáveis inesperadas: $unexpected"; fi

echo "== isolamento real (namespace de rede de verdade)"
if unshare --user --map-root-user --net true >/dev/null 2>&1; then
  set +e
  probe_output="$(unshare --user --map-root-user --net -- bash "$SCRIPT" --probe 2>&1)"
  probe_status=$?
  set -e
  if [[ $probe_status -eq 0 && "$probe_output" == *"ISOLAMENTO OK"* ]]; then
    ok "namespace real: somente lo, sem rota e sem conexão externa"
  else
    bad "namespace real não provou o isolamento: $probe_output"
  fi
else
  skip "este sistema não permite namespace de rede sem privilégio (o script recusará executar aqui)"
fi

echo
echo "Resumo: $PASS PASS, $FAIL FAIL, $SKIP SKIP"
[[ $FAIL -eq 0 ]]
