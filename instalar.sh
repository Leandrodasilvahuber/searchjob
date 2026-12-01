#!/usr/bin/env bash
# Gera o executável do SearchJob v2 e instala o atalho na Área de Trabalho e no menu de aplicativos.
#   ./instalar.sh             compila (com os testes de unidade) e instala
#   ./instalar.sh --sem-testes compila sem rodar os testes
set -euo pipefail
DIR="$(cd "$(dirname "$0")" && pwd)"
export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64
export PATH="$JAVA_HOME/bin:$PATH"

LIB="$HOME/.local/lib/searchjob-v2"
BIN="$HOME/.local/bin"
ICONES="$HOME/.local/share/icons"
APPS="$HOME/.local/share/applications"
DESKTOP="$(xdg-user-dir DESKTOP 2>/dev/null || echo "$HOME/Área de Trabalho")"

cd "$DIR"
# instalação nova começa zerada: sem banco, sem CVs; cada um preenche os seus dados
[[ -f .env ]] || install -m 600 .env.exemplo .env
mkdir -p entrada
if [[ "${1:-}" == "--sem-testes" ]]; then mvn -q package -DskipTests; else mvn -q package; fi

mkdir -p "$LIB" "$BIN" "$ICONES" "$APPS" "$DESKTOP"
install -m 644 target/searchjob-*.jar "$LIB/searchjob.jar"
install -m 644 icone/searchjob.svg "$ICONES/searchjob.svg"

cat > "$BIN/searchjob-v2" <<SH
#!/usr/bin/env bash
# Sobe o SearchJob v2 (porta 8788) e abre no navegador.
exec /usr/bin/bash "$DIR/abrir.sh" "\$@"
SH
chmod 755 "$BIN/searchjob-v2"

cat > "$APPS/SearchJob.desktop" <<DESK
[Desktop Entry]
Version=1.0
Type=Application
Name=SearchJobs-v2
Comment=Inicia o SearchJobs v2 (porta 8788) e abre no navegador
Exec=$BIN/searchjob-v2
Path=$DIR
Icon=$ICONES/searchjob.svg
Terminal=false
StartupNotify=true
Categories=Network;
Keywords=vagas;emprego;candidatura;linkedin;gupy;indeed;
DESK
# o atalho da Área de Trabalho é sempre o SearchJob.desktop: reescrito no lugar, nunca duplicado
# remove o atalho e o ícone com o nome antigo (searchjob-v2.*) de instalações anteriores
rm -f "$APPS/searchjob-v2.desktop" "$DESKTOP/searchjob-v2.desktop" "$ICONES/searchjob-v2.svg"
install -m 755 "$APPS/SearchJob.desktop" "$DESKTOP/SearchJob.desktop"
# o GNOME só executa o atalho da Área de Trabalho marcado como confiável
gio set "$DESKTOP/SearchJob.desktop" metadata::trusted true 2>/dev/null || true
update-desktop-database "$APPS" 2>/dev/null || true

echo "Instalado: $LIB/searchjob.jar, $BIN/searchjob-v2 e o atalho \"SearchJobs-v2\" na Área de Trabalho."
