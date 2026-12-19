# Shared by the offline Kotlin tests and Android CLI build.
for player in "$HOME"/Unity/Hub/Editor/*/Editor/Data/PlaybackEngines/AndroidPlayer; do
    if [[ -d "$player" ]]; then
        : "${ANDROID_HOME:=$player/SDK}" "${JAVA_HOME:=$player/OpenJDK}" "${GRADLE_HOME:=$player/Tools/gradle}" "${ANDROID_NDK_HOME:=$player/NDK}"
    fi
done
if [[ -z "${GRADLE_HOME:-}" ]]; then
    for dir in "$HOME"/.gradle/wrapper/dists/gradle-*/*/gradle-*; do
        if [[ -d "$dir/lib" ]]; then GRADLE_HOME="$dir"; fi
    done
fi
lib="${GRADLE_HOME:?Set GRADLE_HOME to a Gradle distribution}/lib"
if [[ -n "${JAVA_HOME:-}" ]]; then export JAVA_HOME PATH="$JAVA_HOME/bin:$PATH"; fi
jars=("$lib"/kotlin-stdlib-[0-9]*.jar "$lib"/kotlinx-coroutines-core-jvm-*.jar)
for jar in "${jars[@]}"; do
    [[ -f "$jar" ]] || { echo "Missing $jar" >&2; exit 1; }
done
classpath=$(IFS=:; echo "${jars[*]}")
compile_kotlin() {
    java -cp "$lib/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect "$@"
}
