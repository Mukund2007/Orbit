#!/usr/bin/env bash
set -euo pipefail

if [[ $# -ne 2 ]]; then
  echo "Usage: $0 /path/to/EcoSyncMac.app /path/to/Orbit-macOS.dmg" >&2
  exit 2
fi

app_path="$1"
output_path="$2"
if [[ ! -d "$app_path" || "${app_path##*.}" != "app" ]]; then
  echo "App bundle not found: $app_path" >&2
  exit 1
fi

output_dir="$(dirname "$output_path")"
mkdir -p "$output_dir"
staging_dir="$(mktemp -d "${TMPDIR:-/tmp}/orbit-dmg.XXXXXX")"
trap 'python3 -c "import shutil,sys; shutil.rmtree(sys.argv[1], ignore_errors=True)" "$staging_dir"' EXIT

/usr/bin/ditto "$app_path" "$staging_dir/Orbit.app"
ln -s /Applications "$staging_dir/Applications"
/usr/bin/hdiutil create \
  -volname "Orbit" \
  -srcfolder "$staging_dir" \
  -format UDZO \
  -ov \
  "$output_path"
