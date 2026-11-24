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
if [[ "${1:-}" == "--sem-testes" ]]; then mvn -q package -DskipTests; else mvn -q package; fi

mkdir -p "$LIB" "$BIN" "$ICONES" "$APPS" "$DESKTOP"
install -m 644 target/searchjob-*.jar "$LIB/searchjob.jar"
install -m 644 icone/searchjob-v2.svg "$ICONES/searchjob-v2.svg"

cat > "$BIN/searchjob-v2" <<SH
#!/usr/bin/env bash
# Sobe o SearchJob v2 (porta 8788) e abre no navegador.
exec /usr/bin/bash "$DIR/abrir.sh" "\$@"
SH
chmod 755 "$BIN/searchjob-v2"

cat > "$APPS/searchjob-v2.desktop" <<DESK
[Desktop Entry]
Version=1.0
Type=Application
Name=SearchJob v2
Comment=Sobe o SearchJob v2 (candidaturas automáticas; porta 8788) e abre no navegador
Exec=$BIN/searchjob-v2
Path=$DIR
Icon=$ICONES/searchjob-v2.svg
Terminal=false
StartupNotify=true
Categories=Network;Office;
Keywords=vagas;emprego;candidatura;linkedin;gupy;indeed;
DESK
install -m 755 "$APPS/searchjob-v2.desktop" "$DESKTOP/searchjob-v2.desktop"
# o GNOME só executa o atalho da Área de Trabalho marcado como confiável
gio set "$DESKTOP/searchjob-v2.desktop" metadata::trusted true 2>/dev/null || true
update-desktop-database "$APPS" 2>/dev/null || true

echo "Instalado: $LIB/searchjob.jar, $BIN/searchjob-v2 e o atalho \"SearchJob v2\" na Área de Trabalho."
