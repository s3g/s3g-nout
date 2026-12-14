# Source from the build and test scripts to locate JDK 17.
rout_jdk="${JAVA_HOME:-}"
if [ -z "$rout_jdk" ] && [ "$(uname -s)" = Darwin ]; then
    rout_jdk="$(/usr/libexec/java_home -v 17 2>/dev/null || true)"
    if [ -z "$rout_jdk" ] && command -v brew >/dev/null 2>&1; then
        rout_brew_jdk="$(brew --prefix openjdk@17 2>/dev/null || true)"
        if [ -n "$rout_brew_jdk" ]; then
            rout_jdk="$rout_brew_jdk/libexec/openjdk.jdk/Contents/Home"
        fi
    fi
fi

if [ -n "$rout_jdk" ]; then
    export JAVA_HOME="$rout_jdk"
    export PATH="$JAVA_HOME/bin:$PATH"
fi

if ! command -v javac >/dev/null 2>&1; then
    printf '%s\n' 'Install JDK 17 or set JAVA_HOME to its location.' >&2
    exit 1
fi
