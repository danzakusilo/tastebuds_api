#!/usr/bin/env bash
# Installs the pinned Helm, kubectl and k3d into .tools/bin (git-ignored) and prints that directory, its only output on
# stdout. Nothing is installed before its SHA-256 matches. Works with the bash 3.2 of macOS.
set -euo pipefail

HELM_VERSION=v4.3.2
KUBECTL_VERSION=v1.35.10
K3D_VERSION=v5.9.0

case "$(uname -s)" in
  Linux) os=linux ;;
  Darwin) os=darwin ;;
  *) echo "error: unsupported operating system $(uname -s); only Linux and macOS work" >&2; exit 1 ;;
esac
case "$(uname -m)" in
  x86_64 | amd64) arch=amd64 ;;
  aarch64 | arm64) arch=arm64 ;;
  *) echo "error: unsupported processor $(uname -m); only amd64 and arm64 work" >&2; exit 1 ;;
esac

# From the checksum files that the projects publish. A new version needs new values for all four platforms.
expected_sha256() {
  case "$1-$os-$arch" in
    helm-linux-amd64)     echo d1c0278d46beab79582d7e50f5b3dc206944ba8e577cde618513fd07daa53983 ;;
    helm-linux-arm64)     echo df31cb61680ef728f82c770e5280dd565617bee6b039d37e85c677288be4bbb0 ;;
    helm-darwin-amd64)    echo 9e0068e9ae18c441d27388190ee7f53ae65eba44bfe910b40bdac44c4b51fa71 ;;
    helm-darwin-arm64)    echo 6f3421de3a8cc2ac578c8cfb33b8edde290dde2871bc1bab12e24f2e5caeaa90 ;;
    kubectl-linux-amd64)  echo c49a28f1f4efc4d475ed05f47f2ce8e563bf7bef69ed77fe1b924ea6d83b6327 ;;
    kubectl-linux-arm64)  echo 283f1be6a46b3695b625e25030106b8ffe18bd0d3a900f5b65c259ca407f04f5 ;;
    kubectl-darwin-amd64) echo 4787e20d9029871845d8a57bf56f533870f5d98d9cf3b82b6f5e2ad5eaeee3a3 ;;
    kubectl-darwin-arm64) echo 77ec066f3404edb81760865c9cd812d03c25e9a89aa0349fd3c1aa60bd5fb068 ;;
    k3d-linux-amd64)      echo 06d8f25bc3a971c4eb29e0ff08429b180402db0f4dec838c9eac427e296800a0 ;;
    k3d-linux-arm64)      echo 03cde5cf23e6e8e67de5a039ecf26e5b85aca82fba3e5d13dadf904cd218a250 ;;
    k3d-darwin-amd64)     echo b4aabc37534f95b9c764e7823f2df923f50d57600837aa60a06266cce47db732 ;;
    k3d-darwin-arm64)     echo fe106541d5d0a3f18debcd4d432a16f8c0ce3e6ddc06f8fbb6f696a122313e00 ;;
  esac
}

sha256_of() {
  if command -v sha256sum >/dev/null; then sha256sum "$1"; else shasum -a 256 "$1"; fi | cut -d ' ' -f 1
}

root="$(git -C "$(dirname "$0")" rev-parse --show-toplevel)"
bin="$root/.tools/bin"
mkdir -p "$bin"
download_dir=""
trap '[[ -z "$download_dir" ]] || rm -rf "$download_dir"' EXIT

# install_tool <tool> <version> <url> [path of the binary, when the download is an archive]
install_tool() {
  local tool="$1" version="$2" url="$3" member="${4:-}" expected actual
  if [[ -x "$bin/$tool" && "$(cat "$bin/.$tool.version" 2>/dev/null)" == "$version" ]]; then return; fi

  echo "Downloading $tool $version ($os-$arch)" >&2
  [[ -n "$download_dir" ]] || download_dir="$(mktemp -d "$root/.tools/download.XXXXXX")"
  curl -fsSL --proto '=https' --tlsv1.2 --connect-timeout 20 --speed-time 60 --retry 3 -o "$download_dir/$tool.download" "$url"
  expected="$(expected_sha256 "$tool")"
  actual="$(sha256_of "$download_dir/$tool.download")"
  if [[ "$actual" != "$expected" ]]; then
    echo "checksum mismatch for $tool $version ($os-$arch): expected $expected, got $actual" >&2
    exit 1
  fi

  if [[ -n "$member" ]]; then
    tar -xzf "$download_dir/$tool.download" -C "$download_dir" "$member"
    mv "$download_dir/$member" "$download_dir/$tool"
  else
    mv "$download_dir/$tool.download" "$download_dir/$tool"
  fi
  chmod 755 "$download_dir/$tool"
  rm -f "$bin/.$tool.version"
  mv "$download_dir/$tool" "$bin/$tool"
  echo "$version" > "$bin/.$tool.version"
}

install_tool helm "$HELM_VERSION" "https://get.helm.sh/helm-$HELM_VERSION-$os-$arch.tar.gz" "$os-$arch/helm"
install_tool kubectl "$KUBECTL_VERSION" "https://dl.k8s.io/release/$KUBECTL_VERSION/bin/$os/$arch/kubectl"
install_tool k3d "$K3D_VERSION" "https://github.com/k3d-io/k3d/releases/download/$K3D_VERSION/k3d-$os-$arch"

echo "$bin"
