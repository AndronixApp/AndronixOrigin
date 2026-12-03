#!/usr/bin/env bash
# Qwen 2.5 local setup for the Ubuntu Terminal APK (Andronix standalone).
#
# Run INSIDE the Ubuntu shell of the app (as root — the app's default):
#
#   curl -fsSL "https://raw.githubusercontent.com/lx2142853max-glitch/Andronixapp-in-apk/refs/heads/arena/6ea1ef2a-andronixapp-in-apk/ubuntu-terminal-app/scripts/qwen-setup.sh" -o /tmp/qwen-setup.sh && bash /tmp/qwen-setup.sh
#
# What it does, idempotently (safe to re-run):
#   1. installs the toolchain (apt: build-essential, cmake, git, curl)
#   2. builds llama.cpp from source (llama-server + llama-cli, NEON/native)
#   3. picks a Qwen2.5-Instruct GGUF by the phone's RAM:
#        >= 14 GB → 3B Q4_K_M      (~2.0 GB file)
#        >= 6 GB  → 1.5B Q4_K_M    (~1.1 GB file)
#        else     → 0.5B Q4_K_M    (~0.5 GB file)
#   4. downloads it from Hugging Face (resumable; official Qwen repo,
#      bartowski mirror as fallback)
#   5. writes two launchers in $HOME:
#        ~/start-qwen.sh  — OpenAI-compatible server + web UI on :8080
#        ~/qwen-chat.sh   — plain terminal chat
#
# Keep the app in the foreground for the build (10–25 min on a phone) and
# be on Wi-Fi for the model download. Needs ~3 GB free storage.

set -euo pipefail

say() { printf '\n\033[1;33m==> %s\033[0m\n' "$*"; }

RAM_KB=$(awk '/MemTotal/ {print $2}' /proc/meminfo)
RAM_GB=$(( RAM_KB / 1024 / 1024 ))
say "Phone RAM: ${RAM_GB} GB"

if [ "$RAM_GB" -ge 14 ]; then
    TAG=3b;   CTX=4096
elif [ "$RAM_GB" -ge 6 ]; then
    TAG=1.5b; CTX=4096
else
    TAG=0.5b; CTX=2048
fi
say "Chosen model: Qwen2.5-${TAG}-Instruct (Q4_K_M), context ${CTX}"

say "Installing the build toolchain (apt)"
export DEBIAN_FRONTEND=noninteractive
apt-get update -qq
apt-get install -y -qq build-essential cmake git curl ca-certificates > /dev/null

say "Building llama.cpp (llama-server + llama-cli) — this is the long step (10–25 min)"
[ -d "$HOME/llama.cpp" ] || git clone --depth 1 https://github.com/ggml-org/llama.cpp "$HOME/llama.cpp"
cd "$HOME/llama.cpp"
if [ ! -x build/bin/llama-server ] || [ ! -x build/bin/llama-cli ]; then
    cmake -B build -DCMAKE_BUILD_TYPE=Release -DGGML_NATIVE=ON \
          -DLLAMA_BUILD_TESTS=OFF -DLLAMA_BUILD_BENCH=OFF \
          -DLLAMA_BUILD_EXAMPLES=OFF -DLLAMA_BUILD_SERVER=ON
    cmake --build build --target llama-server llama-cli -j "$(nproc)"
else
    echo "    already built — skipping"
fi

say "Downloading Qwen2.5-${TAG}-Instruct Q4_K_M (resumable — Wi-Fi recommended)"
mkdir -p "$HOME/models"
MODEL="$HOME/models/qwen2.5-${TAG}-instruct-q4_k_m.gguf"
if [ -s "$MODEL" ]; then
    echo "    already downloaded — skipping"
else
    TAGUP="${TAG/b/B}"   # 1.5b -> 1.5B for the repo names
    URLS=(
        "https://huggingface.co/Qwen/Qwen2.5-${TAGUP}-Instruct-GGUF/resolve/main/qwen2.5-${TAG}-instruct-q4_k_m.gguf"
        "https://huggingface.co/bartowski/Qwen2.5-${TAGUP}-Instruct-GGUF/resolve/main/Qwen2.5-${TAGUP}-Instruct-Q4_K_M.gguf"
    )

    # 0.5B/1.5B/3B repos all follow the same naming; official Qwen file is
    # lowercase (confirmed for 1.5B), bartowski is the uppercase mirror.

    OK=0
    for u in "${URLS[@]}"; do
        echo "    trying: $u"
        if curl -L -C - --fail --retry 3 -o "$MODEL" "$u"; then OK=1; break; fi
        rm -f "$MODEL"
    done
    [ "$OK" = 1 ] || { echo "download failed — check the network and re-run this script" >&2; exit 1; }
fi

say "Writing launchers"
cat > "$HOME/start-qwen.sh" <<LAUNCHER
#!/usr/bin/env bash
# Qwen server + built-in web UI. Open http://127.0.0.1:8080 in the phone's
# browser (or http://<phone-ip>:8080 from a PC on the same Wi-Fi).
# More threads:  T=8 ~/start-qwen.sh
THREADS=\${T:-4}
exec "$HOME/llama.cpp/build/bin/llama-server" \\
    -m "$MODEL" -c $CTX -t "\$THREADS" \\
    --host 0.0.0.0 --port 8080
LAUNCHER
cat > "$HOME/qwen-chat.sh" <<LAUNCHER
#!/usr/bin/env bash
# Qwen terminal chat. End a reply / exit with Ctrl+C.
exec "$HOME/llama.cpp/build/bin/llama-cli" \\
    -m "$MODEL" -c $CTX -t "\${T:-4}" -cnv
LAUNCHER
chmod +x "$HOME/start-qwen.sh" "$HOME/qwen-chat.sh"

say "Done! Qwen2.5-${TAG}-Instruct is ready."
echo
echo "  Terminal chat :  ~/qwen-chat.sh"
echo "  Server + UI   :  ~/start-qwen.sh     (then browser → http://127.0.0.1:8080)"
echo "  API test      :"
echo "    curl http://127.0.0.1:8080/v1/chat/completions -H 'Content-Type: application/json' \\"
echo "      -d '{\"model\":\"qwen\",\"messages\":[{\"role\":\"user\",\"content\":\"namaste, kaise ho?\"}]}'"
echo
echo "  Bigger model (RAM allowed): download another GGUF into ~/models and"
echo "  edit the -m path in ~/start-qwen.sh, e.g. 7B Q4_K_M (~4.7 GB, slow on phones)."
