#!/usr/bin/env bash
set -euo pipefail

apk="${1:?APK path is required}"
version="${2:?Version name is required}"
version_code="${3:?Version code is required}"
min_sdk="${4:-21}"
tools_dir="${ANDROID_HOME:?ANDROID_HOME is required}/build-tools/${ANDROID_BUILD_TOOLS:-35.0.0}"

badging=$("$tools_dir/aapt2" dump badging "$apk")
package_line=$(sed -n '1p' <<< "$badging")
if [[ "$package_line" != "package: name='com.debugly.aura' versionCode='$version_code' versionName='$version' "* ]]; then
  echo "::error::Unexpected package or version: $package_line" >&2
  exit 1
fi
if ! grep -Eq "^(sdkVersion|minSdkVersion):'${min_sdk}'$" <<< "$badging"; then
  echo "::error::Release APK must support Android 5.0 (API ${min_sdk})" >&2
  exit 1
fi
for entry in launchable-activity leanback-launchable-activity; do
  if ! grep -Eq "^${entry}: name='com\.debugly\.aura\.tv\.ui\.SourceHubTvActivity'( |$)" <<< "$badging"; then
    echo "::error::The release APK is missing the $entry entry for SourceHubTvActivity" >&2
    exit 1
  fi
done
if grep -qx 'application-debuggable' <<< "$badging"; then
  echo '::error::The release APK is debuggable' >&2
  exit 1
fi

signature=$("$tools_dir/apksigner" verify --min-sdk-version "$min_sdk" --verbose --print-certs "$apk")
if ! grep -Fxq 'Verified using v1 scheme (JAR signing): true' <<< "$signature"; then
  echo '::error::The signature must support Android 5.0 (v1 JAR signing)' >&2
  exit 1
fi
if grep -iq '^Signer.*certificate DN:.*CN=Android Debug' <<< "$signature"; then
  echo '::error::A debug signing certificate cannot be used for release' >&2
  exit 1
fi
printf '%s\n' "$package_line" "$signature"
