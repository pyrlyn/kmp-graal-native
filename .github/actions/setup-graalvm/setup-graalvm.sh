#!/usr/bin/env bash
# Shared GraalVM CE setup for CI. The release tag, archive prefix, download base URL
# and per-platform SHA-256 checksums are read from the root mise.toml, which is the
# single source of truth for the pin.
set -euo pipefail

readonly MISE_CONFIG="${GITHUB_WORKSPACE:?GITHUB_WORKSPACE is not set}/mise.toml"
readonly ARCHIVE_DIR_NAME="graalvm"
readonly CURL_RETRIES=3

die() {
  echo "setup-graalvm: $*" >&2
  exit 1
}

# Print "key=value" lines for the GRAALVM_CE_* keys of the [env] table in mise.toml.
# Plain bash parsing keeps the setup free of extra tools and Python version needs.
read_pins() {
  test -f "$MISE_CONFIG" || die "$MISE_CONFIG not found (did actions/checkout run?)"
  local line key value in_env=0
  while IFS= read -r line || [ -n "$line" ]; do
    if [[ "$line" =~ ^[[:space:]]*\[ ]]; then
      if [[ "$line" =~ ^[[:space:]]*\[env\][[:space:]]*(#.*)?$ ]]; then in_env=1; else in_env=0; fi
      continue
    fi
    [ "$in_env" = 1 ] || continue
    if [[ "$line" =~ ^[[:space:]]*(GRAALVM_CE_[A-Z0-9_]+)[[:space:]]*=[[:space:]]*\"([A-Za-z0-9._:/+-]+)\"[[:space:]]*(#.*)?$ ]]; then
      key="${BASH_REMATCH[1]}"
      value="${BASH_REMATCH[2]}"
      printf '%s=%s\n' "$key" "$value"
    fi
  done < "$MISE_CONFIG"
}

detect_platform() {
  local os arch
  os="$(uname -s)"
  arch="$(uname -m)"
  case "$os/$arch" in
    Linux/x86_64) echo linux-x64 ;;
    Linux/aarch64 | Linux/arm64) echo linux-aarch64 ;;
    Darwin/arm64) echo macos-aarch64 ;;
    *) die "unsupported runner platform: $os/$arch" ;;
  esac
}

pin() {
  local name="$1" value
  value="$(printf '%s\n' "$PINS" | sed -n "s/^${name}=//p")"
  test -n "$value" || die "$name is not set in $MISE_CONFIG"
  printf '%s\n' "$value"
}

verify_sha256() {
  local expected="$1" file="$2"
  if [ "$(uname -s)" = Darwin ]; then
    echo "$expected  $file" | shasum -a 256 -c -
  else
    echo "$expected  $file" | sha256sum -c -
  fi
}

# Prints the launcher in the JDK's own bin directory, the one with java next to it. The archive
# also ships lib/svm/bin/native-image, and find's order depends on the file system, so the first
# match alone is not reliable.
locate_native_image() {
  local root="$1" pattern candidate
  if [ "$(uname -s)" = Darwin ]; then
    # macOS archives unpack a bundle; the JDK lives under Contents/Home.
    pattern='*/Contents/Home/bin/native-image'
  else
    pattern='*/bin/native-image'
  fi
  while IFS= read -r candidate; do
    if [ -x "${candidate%/native-image}/java" ]; then
      printf '%s\n' "$candidate"
      return
    fi
  done < <(find "$root" -path "$pattern" -not -path '*/lib/svm/*')
}

main() {
  local platform checksum_key archive_name archive extract_dir native_image graalvm_home
  PINS="$(read_pins)"

  platform="$(detect_platform)"
  checksum_key="GRAALVM_CE_SHA256_$(printf '%s' "$platform" | tr 'a-z-' 'A-Z_')"
  archive_name="$(pin GRAALVM_CE_ARCHIVE_PREFIX)_${platform}_bin.tar.gz"

  archive="${RUNNER_TEMP:?RUNNER_TEMP is not set}/graalvm.tar.gz"
  extract_dir="$RUNNER_TEMP/$ARCHIVE_DIR_NAME"
  curl --fail --location --retry "$CURL_RETRIES" -o "$archive" \
    "$(pin GRAALVM_CE_DOWNLOAD_BASE_URL)/$(pin GRAALVM_CE_RELEASE_TAG)/$archive_name"
  verify_sha256 "$(pin "$checksum_key")" "$archive"

  test ! -e "$extract_dir" || die "$extract_dir already exists"
  mkdir "$extract_dir"
  tar -xzf "$archive" -C "$extract_dir"

  native_image="$(locate_native_image "$extract_dir")"
  test -n "$native_image" || die "native-image not found under $extract_dir"
  test -x "${native_image%/native-image}/java" || die "java not found next to native-image"
  graalvm_home="${native_image%/bin/native-image}"
  echo "GRAALVM_HOME=$graalvm_home" >> "${GITHUB_ENV:?GITHUB_ENV is not set}"
  "$native_image" --version
}

# Sourcing the script (scripts/test-setup-graalvm.py) only defines the functions.
if [ "${BASH_SOURCE[0]}" = "$0" ]; then
  main "$@"
fi
