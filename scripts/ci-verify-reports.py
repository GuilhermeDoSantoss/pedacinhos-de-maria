#!/usr/bin/env python3
"""CI: prova que um teste REALMENTE executou contra o MongoDB local descartável.

O Maven retorna sucesso quando nenhum teste é selecionado ou quando um teste se declara "ignorado".
Este verificador lê os relatórios do Surefire e falha se, para a classe pedida:
  - o relatório não existe (o teste não rodou);
  - tests = 0, ou failures/errors/skipped diferentes de zero;
  - o total de testes for diferente do esperado (--expect-tests N): pega teste removido, desativado ou duplicado;
  - faltar um texto exigido no log do teste (--require-log), por exemplo STARTUP_MONGO_INDEXES;
  - o log do driver mencionar QUALQUER servidor diferente de 127.0.0.1 (sempre verificado);
  - não houver nenhuma conexão registrada em 127.0.0.1 (quando --require-connection).

Uso:
  python3 scripts/ci-verify-reports.py --class PaymentReservationMongoIT
  python3 scripts/ci-verify-reports.py --class WhatsAppWebhookMongoIntegrationTest --expect-tests 10
  python3 scripts/ci-verify-reports.py --class com.pedacinhodemaria.PedacinhoBackendApplicationTests \
      --require-log STARTUP_MONGO_INDEXES --require-connection
Saída 0 = aprovado, 1 = reprovado. Não usa rede nem credenciais.
"""
import argparse
import glob
import os
import re
import sys
import xml.etree.ElementTree as ET

ALLOWED_HOSTS = {"127.0.0.1"}
ADDRESS = re.compile(r"(?:address=|Adding discovered server )(\[[0-9A-Fa-f:]+\]|[A-Za-z0-9._-]+)(?::(\d+))?")


def load_suites(reports_dir, cls, problems):
    found = []
    for path in sorted(glob.glob(os.path.join(reports_dir, "TEST-*.xml"))):
        try:
            root = ET.parse(path).getroot()
        except ET.ParseError:
            problems.append("relatório ilegível: " + os.path.basename(path))
            continue
        suites = list(root.iter("testsuite")) if root.tag == "testsuites" else [root]
        for suite in suites:
            name = suite.get("name", "")
            if name == cls or name.endswith("." + cls):
                found.append((path, suite))
    return found


def positive_int(value):
    try:
        number = int(value)
    except ValueError:
        raise argparse.ArgumentTypeError("precisa ser um inteiro: %r" % value)
    if number < 1:
        raise argparse.ArgumentTypeError("precisa ser maior que zero: %d" % number)
    return number


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--reports", default="target/surefire-reports")
    parser.add_argument("--class", dest="cls", required=True, help="nome simples ou qualificado da classe de teste")
    parser.add_argument("--expect-tests", type=positive_int, metavar="N",
                        help="número exato de testes que a classe deve ter executado")
    parser.add_argument("--require-log", action="append", default=[], metavar="TEXTO")
    parser.add_argument("--require-connection", action="store_true")
    args = parser.parse_args()

    problems = []
    suites = load_suites(args.reports, args.cls, problems)
    if not suites:
        problems.append("nenhum relatório para %s em %s: o teste NÃO foi executado" % (args.cls, args.reports))

    tests = failures = errors = skipped = 0
    text = ""
    for path, suite in suites:
        tests += int(suite.get("tests", "0"))
        failures += int(suite.get("failures", "0"))
        errors += int(suite.get("errors", "0"))
        skipped += int(suite.get("skipped", "0"))
        with open(path, encoding="utf-8", errors="replace") as handle:
            text += handle.read()

    if suites and tests < 1:
        problems.append("%s: 0 testes executados" % args.cls)
    elif suites and args.expect_tests is not None and tests != args.expect_tests:
        problems.append("%s: %d teste(s) executado(s), esperado %d" % (args.cls, tests, args.expect_tests))
    if failures or errors:
        problems.append("%s: failures=%d errors=%d" % (args.cls, failures, errors))
    if skipped:
        problems.append("%s: %d teste(s) IGNORADO(S); ignorado não conta como aprovado" % (args.cls, skipped))

    for needle in args.require_log:
        if suites and needle not in text:
            problems.append("%s: o log não contém '%s'" % (args.cls, needle))

    hosts = {}
    for match in ADDRESS.finditer(text):
        host = match.group(1)
        hosts[host] = hosts.get(host, 0) + 1
    foreign = sorted(h for h in hosts if h not in ALLOWED_HOSTS)
    if foreign:
        problems.append("%s: o log do driver cita servidor(es) fora de 127.0.0.1 (%d distinto(s))" % (args.cls, len(foreign)))
    if args.require_connection and suites and not hosts.get("127.0.0.1"):
        problems.append("%s: nenhuma conexão com 127.0.0.1 registrada no log" % args.cls)

    if problems:
        for problem in problems:
            print("FALHA  " + problem)
        return 1
    print("OK  %s: tests=%d failures=0 errors=0 skipped=0 | conexões 127.0.0.1: %d registro(s) | outros servidores: 0"
          % (args.cls, tests, hosts.get("127.0.0.1", 0)))
    return 0


if __name__ == "__main__":
    sys.exit(main())
