#!/usr/bin/env bash
# Atalho da Área de Trabalho: sobe o SearchJob v2 (porta 8788) só se ainda não estiver no ar e abre no navegador.
PORTA=8788
URL="http://localhost:$PORTA"
DIR="$(cd "$(dirname "$0")" && pwd)"
LOG="$DIR/data/servidor.log"

# clique duplo (ou vários cliques): só a primeira execução segue; as outras saem sem abrir outro navegador
exec 9>"${XDG_RUNTIME_DIR:-/tmp}/searchjob-v2-abrir.lock"
flock -n 9 || { echo "Já estou abrindo o SearchJob v2."; exit 0; }

no_ar() { curl -s -o /dev/null --max-time 2 "$URL/"; }

if no_ar; then
  echo "SearchJob v2 já está no ar."
elif pgrep -f "searchjob-v2.*spring-boot:run|SearchJobApplication --server.port=$PORTA" >/dev/null; then
  echo "SearchJob v2 está subindo, aguardando..."
else
  mkdir -p "$DIR/data"
  (cd "$DIR" && nohup mvn -q spring-boot:run -Dspring-boot.run.arguments=--server.port=$PORTA >"$LOG" 2>&1 9>&- &)
  echo "Subindo o SearchJob v2..."
fi

for _ in $(seq 1 90); do
  no_ar && break
  sleep 1
done
no_ar || { echo "SearchJob v2 não subiu; veja $LOG"; exit 1; }
nohup firefox "$URL" >/dev/null 2>&1 9>&- &
