#!/data/data/com.termux/files/usr/bin/bash
# Запустить в Termux ПОСЛЕ того, как скачал libxray.aar из артефакта
# build-libxray-aar.yml. Показывает реальный package/класс внутри AAR
# без Android Studio — .aar это просто zip с classes.jar внутри, тоже zip.
#
# Использование:
#   pkg install unzip        # если unzip ещё не стоит
#   bash scripts/inspect-libxray-aar.sh /путь/к/libxray.aar

set -e

AAR_PATH="${1:?Укажи путь к libxray.aar первым аргументом}"
WORK_DIR=$(mktemp -d)

echo "Распаковываю $AAR_PATH во временную папку..."
unzip -oq "$AAR_PATH" -d "$WORK_DIR"

if [ ! -f "$WORK_DIR/classes.jar" ]; then
    echo "classes.jar не найден внутри AAR — вот что там реально есть:"
    find "$WORK_DIR" -maxdepth 2
    exit 1
fi

CLASSES_DIR="$WORK_DIR/classes_unzipped"
unzip -oq "$WORK_DIR/classes.jar" -d "$CLASSES_DIR"

echo ""
echo "=== Все .class файлы с 'libxray'/'LibXray' в пути (без учёта регистра) ==="
found=$(find "$CLASSES_DIR" -iname "*.class" | grep -i "libxray" || true)
if [ -z "$found" ]; then
    echo "Не нашлось ничего по 'libxray' — вот вообще все .class файлы верхнего уровня:"
    find "$CLASSES_DIR" -maxdepth 3 -iname "*.class"
else
    echo "$found"
    echo ""
    echo "Путь до .class = package. Например:"
    echo "  classes_unzipped/libxray/LibXray.class  ->  import libxray.LibXray"
fi

rm -rf "$WORK_DIR"
