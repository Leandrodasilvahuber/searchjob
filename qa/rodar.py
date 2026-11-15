#!/usr/bin/env python3
"""Bateria de QA dos textos: manda cada caso de qa/bateria.json ao teste de textos do painel (não grava nada).

Uso: python3 qa/rodar.py [porta] [modelo] > saida.md
"""
import json
import sys
import time
import urllib.request
from pathlib import Path

porta = sys.argv[1] if len(sys.argv) > 1 else "8788"
base = f"http://127.0.0.1:{porta}"
bateria = json.loads((Path(__file__).parent / "bateria.json").read_text(encoding="utf-8"))


def chamar(caminho, corpo=None):
    req = urllib.request.Request(base + caminho, method="POST" if corpo else "GET",
                                 data=json.dumps(corpo).encode() if corpo else None,
                                 headers={"Content-Type": "application/json", "Origin": base})
    try:
        with urllib.request.urlopen(req, timeout=300) as r:
            return json.loads(r.read())
    except urllib.error.HTTPError as e:
        return {"erro": e.read().decode()[:300]}


modelo = sys.argv[2] if len(sys.argv) > 2 else chamar("/api/teste-ia/modelos")[0]
print(f"# QA dos textos · {modelo}\n")
for caso in bateria["casos"]:
    t = time.time()
    r = chamar("/api/teste-ia/responder", {"pergunta": caso["pergunta"], "tipo": caso["tipo"],
                                            "opcoes": caso.get("opcoes", []),
                                            "vaga": bateria["vagas"][caso["vaga"]], "modelo": modelo})
    resposta = r.get("resposta") or r.get("erro") or ""
    print(f"## {caso['id']} ({time.time() - t:.0f}s · {r.get('caminho', 'erro')})")
    print(f"- **Pergunta:** {caso['pergunta']}")
    print(f"- **Esperado:** {caso['espera']}")
    print(f"- **Resposta:** {resposta}" + (f"\n- **Motivo:** {r['motivo']}" if r.get("motivo") else "") + "\n")
    sys.stdout.flush()
