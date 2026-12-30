#!/bin/sh
set -eu

dir=${MODELS_DIR:-"$(dirname "$0")/../models"}
base=https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models
mkdir -p "$dir"
tmp=$(mktemp -d "$dir/.download.XXXXXXXX")
trap 'rm -f "$tmp/data.gz" "$tmp/data"; rmdir "$tmp"' EXIT
trap 'exit 1' HUP INT TERM

download() {
    if [ -s "$dir/$1" ]; then
        printf 'Already installed: %s\n' "$1"
        return
    fi
    printf 'Downloading %s\n' "$1"
    curl -fSL "$base/$1.gz" -o "$tmp/data.gz"
    gzip -dc "$tmp/data.gz" > "$tmp/data"
    test -s "$tmp/data"
    chmod 644 "$tmp/data"
    mv "$tmp/data" "$dir/$1"
}

if [ "$#" -eq 0 ]; then
    set -- ja en-ru-uk ko zh yue
fi
download silero_vad.onnx
download tinylid.bin
for bundle do
    case "$bundle" in
        ''|*[!a-z-]*|-*) printf 'Invalid bundle: %s\n' "$bundle" >&2; exit 1 ;;
        en|ru|uk) bundle=en-ru-uk ;;
        fr|de) bundle=fr-de ;;
        es|it|pt) bundle=en-es-it-pt ;;
    esac
    download "$bundle.tzf"
done
