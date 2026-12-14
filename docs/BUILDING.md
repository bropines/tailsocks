# 🛠 Building TailSocks

TailSocks builds its own Tailscale core, kept as a fork with every change as a commit.

## The core: `tailsocks-core`

1. **The fork:** [`bropines/tailsocks-core`](https://github.com/bropines/tailsocks-core), branch `tailsocks` — Tailscale (currently `v1.106.4`) with TailSocks' changes as ordinary commits (SOCKS5 and HTTP proxies, Taildrop and Taildrive on Android, the exit node kill switch, the native TUN engine, network monitoring for an app process…). It is the submodule `appctr/tailscale_src`, pinned to one commit; a Tailscale update is a merge of the upstream tag into `tailsocks` there, then the submodule moves here. Up to 6.7.x the core was Tailscale's release archive plus `appctr/patches/`.
2. **Built as it is:** `appctr/build.sh` builds the commit the submodule names and never edits it; its outputs go to `appctr/tmp`.
3. **Aggressive Trimming:** Uses a massive array of Go build tags (`ts_omit_systray`, `ts_omit_kube`, `ts_omit_aws`, `ts_omit_bird`, `ts_omit_drive`, etc.) to strip out desktop Linux and enterprise features. 
4. **Result:** One `libtailscale.so` per ABI — the daemon with the CLI linked in (`ts_include_cli`) — that compiles quickly and operates efficiently in the Android sandbox.

In the core repository, [TailSocks core](https://github.com/bropines/tailsocks-core/actions/workflows/tailsocks.yml) checks pushes and pull requests to `tailsocks`. It builds the Linux daemon and the Android arm64 daemon with its CLI, runs networking tests and compiles three minimal NATLab variants. The full VM suites run on demand. The `run-natlab-tests` PR label also triggers `natlab-test`. Daily `govulncheck` jobs scan Linux packages with tests and the Android daemon with the app’s build tags separately. Keep the core’s `.github/scripts/tailsocks-android.sh` in sync when changing tags in `appctr/build.sh`.

## Build Steps

**1. Clone the repository:**
```bash
git clone --recurse-submodules https://github.com/bropines/tailsocks.git
cd tailsocks
```
An existing clone from before 6.8 gets the core with `git submodule update --init --recursive` (again whenever a pull moves it).

**2. Compile the Go core (`libtailscale.so`):**
The daemon is a Position Independent Executable (PIE) that Android runs as a child process via `fork/exec`. It is built with upstream's `ts_include_cli` tag, so the same file is also the CLI: it runs as `tailscale` when its argv[0] is `tailscale` (the app's link in its data directory) or when `TS_BE_CLI=1` is set (the Root Mode wrapper). Up to 4.9 the CLI was a second binary, `libtailscale_cli.so`; one file instead of two saves about 12 MB per ABI on the device. `build.sh` deletes a stale `libtailscale_cli.so` it finds in `jniLibs`.
```bash
cd appctr
bash build.sh
cd ..
```

**3. Build the Android APK:**

*Debug build* — installs alongside the release app (application id suffix `.dev`), needs no keystore:
```bash
./gradlew app:assembleDebug
```

*One ABI while developing* — a plain `assembleDebug` writes and signs five APKs (one per ABI plus the universal one, about 450 MB together, the universal one alone ~145 MB). For a device in hand, build its ABI only; `appctr/build.sh` takes the same choice through `TS_ABIS`:
```bash
(cd appctr && TS_ABIS=arm64-v8a bash build.sh)
./gradlew app:assembleDebug -PtargetAbi=arm64-v8a
adb install -r app/build/outputs/apk/debug/app-arm64-v8a-debug.apk
```
Gradle then makes two APKs of that one ABI (`app-arm64-v8a-debug.apk` and a universal one holding the same ABI — the universal APK is always built, for the release's reproducibility). Without `-PtargetAbi` nothing changes: all four ABIs and the universal APK, which is what a release and F-Droid build. A core built with `TS_ABIS` lacks the other ABIs, so run `build.sh` without it again before a full build.

*Configuration cache* — the build is clean under Gradle's configuration cache (debug, unit tests and a release build were checked), which saves the configuration phase on every repeated command. It is not switched on in the repository's `gradle.properties`, because that file is also what F-Droid builds with, and a cache problem there would fail their build for a gain they do not need. Switch it on for yourself in `~/.gradle/gradle.properties`:
```properties
org.gradle.configuration-cache=true
```
`scripts/licenses/generate.py` passes `--no-configuration-cache` for its own init script.

*Tests* — the JVM unit tests, and the bridge's Go tests on Linux (they need the core in `appctr/tailscale_src`; on macOS the bridge does not compile for the host, since the core's `netmon.WakePollingMonitors` is not built for darwin — use a Linux container, e.g. the `golang` image, or leave them to CI):
```bash
./gradlew app:testDebugUnitTest
(cd appctr && go test -count=1 .)
```
CI runs both — with the core packages' quick tests, a debug APK of one ABI and the NewApi lint — on every push to `main` and every pull request (`.github/workflows/ci.yml`), and the release workflow runs them before a tag is published. A call above `minSdk` fails every release build (`lintVital`, see `app/build.gradle.kts`).

*Release build* — **requires your own signing keystore**. Since 4.0.0 the build refuses to fall back to the debug key: a release APK signed with a throwaway key installs once and can then never be updated by a properly signed build (Android rejects any update whose certificate differs, so the only way out is uninstalling and losing the app state). Provide all four variables, otherwise `packageRelease` fails with an explanatory error:
```bash
KEYSTORE_FILE="$PWD/tailsocks.jks" KEYSTORE_PASSWORD=... \
KEY_ALIAS=... KEY_PASSWORD=... ./gradlew app:assembleRelease
```
Create a keystore with `keytool -genkeypair -v -keystore tailsocks.jks -alias tailsocks -keyalg RSA -keysize 4096 -validity 10000` if you do not have one.

## Release build internals

* **R8 minification and resource shrinking are on** (`isMinifyEnabled = true`, `isShrinkResources = true`). The project deliberately contains no reflection-based JSON: models are serialised with `kotlinx.serialization` (`core/AppJson.kt`), resources are never looked up by dynamic name, and the AppFunctions service constructs the KSP-generated `$Aggregated…_Impl` classes directly instead of locating them by reflection, so a shrunk build does not depend on keep rules for those paths.
* **JNI keep verification (`verifyReleaseNativeMethods`).** The TUN library registers its Java methods by name inside `JNI_OnLoad`; if R8 ever removes an `external fun`, `System.loadLibrary` throws at runtime (this happened once and crashed every Stop). The task runs automatically after `minifyReleaseWithR8` and before `assembleRelease` / `bundleRelease`: it collects every `external fun` in `app/src/main/java`, checks that each one is matched by a keep rule in R8's `seeds.txt` and that no native member appears in `usage.txt`, and fails the build otherwise. You can run it on its own with `./gradlew :app:verifyReleaseNativeMethods` after a release build. If it fails, fix `app/proguard-rules.pro` with a plain `-keep` for `native <methods>` (not `-keepclasseswithmembernames`).
* **Third-party licenses (`app/src/main/assets/licenses.json`).** The Open-source licenses screen reads a committed list: `python3 scripts/licenses/generate.py` writes it from what the build links — the Go module lists recorded in `libgojni.so` and `libtailscale.so`, the artifacts of `releaseRuntimeClasspath` (through `scripts/licenses/shipped-artifacts.init.gradle.kts`), the C libraries ndk-build compiles — with the license texts from the Go module cache, the POMs and the artifacts. Run it after `appctr/build.sh` and a Gradle build whenever a dependency changes; CI runs `--check` and warns when the list no longer matches. Texts that no artifact carries are in `scripts/licenses/texts/`.
* **Version naming:** `versionName` and `versionCode` come from `version.properties` (`4.5.2` / `4050200`; a debug build adds `-dev`); the commit hash is `BuildConfig.GIT_HASH`. A release builder that updates the app itself adds `-PselfUpdate=false`. The code must follow the name — a release's, or a beta's (`5.1.0-beta.1` / `5009910`) — or Gradle refuses to configure the build: the rule, the two channels and how a release is cut are in [RELEASING.md](RELEASING.md).

## Installing via ADB

ABI splits are enabled, so each build produces a universal APK plus one per ABI (`arm64-v8a`, `armeabi-v7a`, `x86`, `x86_64`) under `app/build/outputs/apk/<debug|release>/`.

For a single device, the APK of its ABI is half the size of the universal one (see *One ABI while developing* above).

```bash
# Debug build
adb install -r app/build/outputs/apk/debug/app-universal-debug.apk

# Release build
adb install -r app/build/outputs/apk/release/app-universal-release.apk
```
