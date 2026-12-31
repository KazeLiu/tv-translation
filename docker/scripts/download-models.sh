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

translation() {
    model_dir="$dir/m2m100-418m-int8"
    repo=https://huggingface.co/mydubber-org/m2m100-418M-ct2-int8/resolve/71ff251591f41fa743595db5577a144460d77296
    mkdir -p "$model_dir"
    while read -r digest file; do
        if [ -f "$model_dir/$file" ]; then
            printf '%s  %s\n' "$digest" "$model_dir/$file" | sha256sum -c -
            continue
        fi
        printf 'Downloading %s\n' "$file"
        curl -fSL "$repo/$file" -o "$tmp/data"
        printf '%s  %s\n' "$digest" "$tmp/data" | sha256sum -c -
        chmod 644 "$tmp/data"
        mv "$tmp/data" "$model_dir/$file"
    done <<'FILES'
52412d7bc7ce4157ea628bbaacb8829e0a9cb3c58f57f99176126bc8cf2bfc85 LICENSE
72901fbd8abd89fb5cf4a388f26fc681f5c4c58a1e1a88b30b879f107270e7ee config.json
18916ac68f9ac8fbd5250ca603dcb3861aac8672924d93a8dadc82eb3147f941 shared_vocabulary.json
d8f7c76ed2a5e0822be39f0a4f95a55eb19c78f4593ce609e2edbc2aea4d380a sentencepiece.bpe.model
590e9c7e229e84de8affe7b15487660a286d3d76e44a4ca10e33099b198d9a76 model.bin
FILES
}

if [ "$#" -eq 0 ]; then
    set -- ja en-ru-uk ko zh yue
fi
download silero_vad.onnx
download tinylid.bin
for bundle do
    case "$bundle" in
        translation) translation; continue ;;
        ''|*[!a-z-]*|-*) printf 'Invalid bundle: %s\n' "$bundle" >&2; exit 1 ;;
        en|ru|uk) bundle=en-ru-uk ;;
        fr|de) bundle=fr-de ;;
        es|it|pt) bundle=en-es-it-pt ;;
    esac
    download "$bundle.tzf"
done
