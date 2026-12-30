#!/usr/bin/env bash
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
cache="${TMPDIR:-/tmp}/therapy-speech-deps"
mkdir -p "$cache" "$root/app/libs" "$root/app/src/main/assets/speech"

download() {
  local url="$1"
  local dest="$2"
  local sha="$3"
  if [[ -f "$dest" ]] && echo "$sha  $dest" | sha256sum -c --status; then
    return
  fi
  curl -fL --retry 4 --retry-delay 4 -o "$dest" "$url"
  echo "$sha  $dest" | sha256sum -c
}

download \
  "https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.4/sherpa-onnx-2.0.4.aar" \
  "$root/app/libs/sherpa-onnx-2.0.4.aar" \
  "1a0408dd0b315e20c2f7a340476c56e5581e923f44e0dc38e9f7750640905efc"

archive="$cache/giga-am-v2.tar.bz2"
download \
  "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-nemo-transducer-giga-am-v2-russian-2025-04-19.tar.bz2" \
  "$archive" \
  "6c4bec4c4a70961fc4ec583bf5506089480a9a649c1816ef96b6e4fb8338cd71"

extract="$cache/giga"
rm -rf "$extract"
mkdir -p "$extract"
tar -xjf "$archive" -C "$extract"
src="$extract/sherpa-onnx-nemo-transducer-giga-am-v2-russian-2025-04-19"
assets="$root/app/src/main/assets/speech"

copy_checked() {
  local from="$1"
  local name="$2"
  local sha="$3"
  cp "$from" "$assets/$name"
  echo "$sha  $assets/$name" | sha256sum -c
}

copy_checked "$src/encoder.int8.onnx" encoder.int8.onnx b51efc61e3c0037ad1cb804079975468de3d175324fe8323aef5be4f5c6a38a1
copy_checked "$src/decoder.onnx" decoder.onnx 208e24cc150fb0ebca3fab169502796daa12e0255dcf7b4acf65015c436e9f76
copy_checked "$src/joiner.onnx" joiner.onnx 4b02eced18e033fc5173e6c47b6ab166b5efea8d35c3f33a6755ff0d622fb5b0
copy_checked "$src/tokens.txt" tokens.txt 17cc514451bcceac9c280068c71502f8448f99e9fb1456b8d0761651fd0392f2

download \
  "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx" \
  "$assets/silero_vad.onnx" \
  "9e2449e1087496d8d4caba907f23e0bd3f78d91fa552479bb9c23ac09cbb1fd6"

download \
  "https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx" \
  "$assets/speaker.onnx" \
  "53cab20ba8f2eb2f6e2d89ecc18e88ef3222169b61b4419cbc13666744a4574b"

echo "Speech dependencies are ready."
