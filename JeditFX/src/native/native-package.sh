#!/usr/bin/env bash
#
# Packages the GraalVM native image of JeditFX with jpackage:
#   macOS -> DMG, Windows -> MSI, Linux -> DEB (all with application icon).
#
# jpackage only packages Java applications, so the script first lets it
# create a regular application image (with a tiny java.base runtime), then
# replaces the Java launcher by the native executable and removes the
# runtime and the jar. The resulting image is turned into the installer.
#
# Called by Maven in the "native" profile (mvn -Pnative package) with:
#   native-package.sh <basedir> <target dir> <name> <version> <vendor> <description> <main jar> <main class>
#
set -euo pipefail

BASEDIR=$1
TARGET=$2
NAME=$3
VERSION=$4
VENDOR=$5
DESCRIPTION=$6
MAIN_JAR=$7
MAIN_CLASS=$8

JDK=${JAVA_HOME:?JAVA_HOME must point to the GraalVM JDK}
if command -v cygpath >/dev/null 2>&1; then
    # Git Bash on Windows: C:\... -> /c/...
    JDK=$(cygpath -u "$JDK")
    BASEDIR=$(cygpath -u "$BASEDIR")
    TARGET=$(cygpath -u "$TARGET")
fi
JPACKAGE="$JDK/bin/jpackage"
JLINK="$JDK/bin/jlink"

case "$(uname -s)" in
    Darwin*) OS=mac ;;
    Linux*) OS=linux ;;
    MINGW* | MSYS* | CYGWIN*) OS=win ;;
    *) echo "Unsupported OS: $(uname -s)" >&2; exit 1 ;;
esac

NATIVE="$TARGET/native"
WORK="$TARGET/native-package"
EXE="$NAME"
if [ "$OS" = win ]; then
    EXE="$NAME.exe"
    JPACKAGE="$JPACKAGE.exe"
    JLINK="$JLINK.exe"
fi
if [ ! -f "$NATIVE/$EXE" ]; then
    echo "Native executable $NATIVE/$EXE not found - run the native build first" >&2
    exit 1
fi

rm -rf "$WORK"
mkdir -p "$WORK/input" "$WORK/image"
cp "$TARGET/dependency/$MAIN_JAR" "$WORK/input/"

echo "== jlink: minimal runtime for the jpackage application image"
"$JLINK" --add-modules java.base --strip-debug --no-man-pages --no-header-files --output "$WORK/runtime"

COMMON=(--name "$NAME" --app-version "$VERSION" --vendor "$VENDOR" --description "$DESCRIPTION"
    --copyright "(C) $VENDOR")

case "$OS" in
    mac) ICON="$BASEDIR/res/osx/icon.icns" ;;
    win) ICON="$BASEDIR/res/win/icon.ico" ;;
    linux) ICON="$BASEDIR/res/linux/icon.png" ;;
esac

IMAGE_ARGS=(--type app-image --dest "$WORK/image" --input "$WORK/input" --main-jar "$MAIN_JAR"
    --main-class "$MAIN_CLASS" --runtime-image "$WORK/runtime" --icon "$ICON")
if [ "$OS" = mac ]; then
    IMAGE_ARGS+=(--resource-dir "$BASEDIR/res/osx")
fi

echo "== jpackage: application image"
"$JPACKAGE" "${COMMON[@]}" "${IMAGE_ARGS[@]}"

# copies the native executable and the shared libraries next to it
install_native() {
    local dir=$1
    # jpackage creates its launcher read-only on Windows: remove it first
    rm -f "$dir/$EXE"
    cp "$NATIVE/$EXE" "$dir/$EXE"
    chmod +x "$dir/$EXE"
    shopt -s nullglob
    for lib in "$NATIVE"/*.dylib "$NATIVE"/*.so "$NATIVE"/*.dll; do
        rm -f "$dir/$(basename "$lib")"
        cp "$lib" "$dir/"
    done
    shopt -u nullglob
}

echo "== replace the Java launcher by the native executable"
case "$OS" in
    mac)
        APP="$WORK/image/$NAME.app"
        install_native "$APP/Contents/MacOS"
        rm -f "$APP/Contents/app/"*.jar
        # jpackage (dmg) insists on signing Contents/runtime as a bundle:
        # keep an empty bundle stub instead of the Java runtime
        rm -rf "$APP/Contents/runtime"
        mkdir -p "$APP/Contents/runtime/Contents/Home"
        cat > "$APP/Contents/runtime/Contents/Info.plist" <<EOF
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict>
<key>CFBundleIdentifier</key><string>at.itarchitects.jeditfx.runtime</string>
<key>CFBundleName</key><string>runtime</string>
<key>CFBundlePackageType</key><string>BNDL</string>
<key>CFBundleInfoDictionaryVersion</key><string>6.0</string>
</dict></plist>
EOF
        # res/osx/Info.plist is copied verbatim: set the version of this build
        /usr/libexec/PlistBuddy -c "Set :CFBundleShortVersionString $VERSION" \
            -c "Set :CFBundleVersion $VERSION" "$APP/Contents/Info.plist"
        # the bundle changed: sign it again (ad hoc unless a identity is given)
        codesign --force --deep --sign "${MAC_SIGN_IDENTITY:--}" "$APP"
        PACKAGE_ARGS=(--type dmg --app-image "$APP" --resource-dir "$BASEDIR/res/osx")
        ;;
    linux)
        APP="$WORK/image/$NAME"
        install_native "$APP/bin"
        rm -rf "$APP/lib/runtime"
        rm -f "$APP/lib/app/"*.jar
        PACKAGE_ARGS=(--type deb --app-image "$APP" --icon "$ICON" --linux-shortcut
            --linux-menu-group "Development;TextEditor" --linux-app-category editors)
        ;;
    win)
        APP="$WORK/image/$NAME"
        install_native "$APP"
        rm -rf "$APP/runtime"
        rm -f "$APP/app/"*.jar
        PACKAGE_ARGS=(--type msi --app-image "$APP" --win-menu --win-shortcut --win-dir-chooser
            --win-upgrade-uuid "${WIN_UPGRADE_UUID:-3559e02e-f0f5-4bdf-ac71-a839a33f6b7e}")
        ;;
esac

echo "== jpackage: installer"
"$JPACKAGE" "${COMMON[@]}" "${PACKAGE_ARGS[@]}" --dest "$TARGET"
ls -l "$TARGET"/*.dmg "$TARGET"/*.msi "$TARGET"/*.deb 2>/dev/null || true
