#!/usr/bin/env bash
# Atalho da Área de Trabalho: sobe o SearchJob v2 (porta 8788) e abre no Firefox.
PORTA=8788
URL="http://localhost:$PORTA"
# readlink -f: se o atalho apontar para um link do abrir.sh, a pasta continua sendo a do projeto
# (senão o servidor sobe noutra pasta, com um data/ vazio)
DIR="$(cd "$(dirname "$(readlink -f "$0")")" && pwd)"
if [[ ! -f "$DIR/pom.xml" ]]; then
  echo "abrir.sh precisa rodar de dentro do projeto (não de uma cópia); rode o ./instalar.sh" >&2
  exit 1
fi
LOG="$DIR/data/servidor.log"
LOCK="${XDG_RUNTIME_DIR:-/tmp}/searchjob-v2-abrir.lock"
# executável gerado pelo ./instalar.sh; sem ele, sobe pelo Maven (mais lento, compila antes)
JAR="$HOME/.local/lib/searchjob-v2/searchjob.jar"

mkdir -p "$DIR/data"

exec 9>"$LOCK"
if ! flock -n 9; then
  exit 0
fi

no_ar() {
  curl -fsS --max-time 2 "$URL/" >/dev/null 2>&1
}

if no_ar; then
  echo "SearchJob v2 já está no ar."
else
  if pgrep -f "spring-boot:run.*--server.port=$PORTA|SearchJobApplication.*--server.port=$PORTA|searchjob-v2/searchjob.jar.*--server.port=$PORTA" >/dev/null; then
    echo "SearchJob v2 está subindo, aguardando..."
  else
    (
      # o servidor não pode herdar o lock: senão segura o flock enquanto roda e o atalho para de abrir o navegador
      exec 9>&-
      cd "$DIR" || exit 1
      export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64
      export PATH="$JAVA_HOME/bin:$PATH"
      if [[ -f "$JAR" ]]; then
        exec setsid nohup java -jar "$JAR" "--server.port=$PORTA" >"$LOG" 2>&1 </dev/null
      fi
      exec setsid nohup mvn -q spring-boot:run "-Dspring-boot.run.arguments=--server.port=$PORTA" \
        >"$LOG" 2>&1 </dev/null
    ) &
    echo "Subindo o SearchJob v2..."
  fi

  for _ in $(seq 1 90); do
    no_ar && break
    sleep 1
  done

  if ! no_ar; then
    echo "SearchJob v2 não subiu; veja $LOG" >&2
    # aberto pelo atalho (Terminal=false) ninguém vê o stderr: avisa na área de notificações
    command -v notify-send >/dev/null && notify-send -i dialog-error "SearchJob v2 não subiu" "Veja $LOG"
    exit 1
  fi
fi

exec 9>&-
FIREFOX=/snap/bin/firefox
[[ -x "$FIREFOX" ]] || FIREFOX="$(command -v firefox || echo firefox)"
nohup "$FIREFOX" --new-window "$URL" >/dev/null 2>&1 </dev/null &
