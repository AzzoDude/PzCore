# PzCore

Fail-open Java agent, security manager, and modding SDK for Project Zomboid.

[![Template](https://img.shields.io/badge/template-PzCoreTemplate-2ea44f?logo=github&logoColor=white)](https://github.com/ChaoswareHQ/PzCoreTemplate)
[![Gradle plugin](https://img.shields.io/badge/Gradle-pz--sdk-02303A?logo=gradle&logoColor=white)](https://github.com/ChaoswareHQ/PzCore)
[![License: GPL-3.0](https://img.shields.io/badge/license-GPL--3.0-blue)](LICENSE)
[![Java 25](https://img.shields.io/badge/Java-25-007396?logo=openjdk&logoColor=white)](https://openjdk.org/)
[![Rust](https://img.shields.io/badge/Rust-stable-CE422B?logo=rust&logoColor=white)](https://www.rust-lang.org/)

## Requirements

&nbsp;&nbsp;&nbsp;&nbsp;<sub><img src="https://cdn.simpleicons.org/openjdk/007396" height="16" alt="OpenJDK"></sub> **Java 25** (JDK) - used by the agent and the PzCore SDK<br>
&nbsp;&nbsp;&nbsp;&nbsp;<sub><img src="https://cdn.simpleicons.org/rust/CE422B" height="16" alt="Rust"></sub> **Rust** stable - see `rust-toolchain.toml`<br>
&nbsp;&nbsp;&nbsp;&nbsp;<sub><img src="https://cdn.simpleicons.org/git/F05032" height="16" alt="Git"></sub> **Git** 2.42+ - SHA-256 repository support

## Mod hooks

The agent scans jars in `~/Zomboid/PzCore/mods` (the PzCore drop folder) and the official
Project Zomboid mod store `~/Zomboid/mods` recursively (`<ModID>/<version>/media/java/*.jar`),
then binds hook methods by name. Mods do not declare targets, annotations, or manifest entries.

```java
public static void onExitRenderBackground(MainScreenState self) {
    TextManager.instance.DrawString(UIFont.Medium, 0.0, 0.0, "Hello from PzCore!", 1.0, 1.0, 1.0, 1.0);
}
```

- `onEnter` runs at method entry; `onExit` runs before every return and on an uncaught exception.
- The suffix names the game method (`RenderBackground` -> `renderBackground`), with the literal
  suffix as a fallback.
- The first parameter names the owning game class; the remaining parameters mirror the target
  method exactly. `onExit(MainScreenState self)` hooks `MainScreenState.exit()`.
- Static game methods are resolved by a one-time index of the game jar. If the launcher keeps
  `projectzomboid.jar` off `java.class.path`, point the agent at it with
  `-Dpzcore.gameJar=<path>`.
- A cancelling `onEnter` hook (returns `boolean`) short-circuits the remaining enter hooks and
  skips the original method, returning its default value.
- Constructors and static initializers (`<init>`, `<clinit>`) are never hooked.
- Hook parameters are copies. Changing them does not change the target method's locals; use the
  game's own setters or a value-returning exit hook.
- Exit hooks also run on the exception path. Only hooks whose last parameter is `Throwable`
  receive the exception.
- `public static final int ORDER` in the hook class sets hook order (lower runs first);
  identical hooks are registered once.

Mod jars are loaded unsigned by default. The agent logs `signed` or `unsigned` per jar and never
loads a jar whose signature is invalid. Require signatures with
`-Dpzcore.mods.requireSigned=true`.

## Relation to ZombieBuddy

[ZombieBuddy](https://github.com/zed-0xff/ZombieBuddy) is another Java modding framework for
Project Zomboid. Both are Java agents that rewrite game classes at runtime, but their mod-facing
APIs differ:

| | PzCore | ZombieBuddy |
| --- | --- | --- |
| Declaring a hook | convention: `onEnterX` / `onExitX` method names | `@Patch(className, methodName)` annotations |
| Bytecode engine | `java.lang.classfile` (JDK) | [ByteBuddy](https://bytebuddy.net/) |
| Loading mod jars | scans `~/Zomboid/PzCore/mods` and `~/Zomboid/mods` | `mod.info`: `require=\ZombieBuddy`, `javaJarFile`, `javaPkgName` |
| Hook bindings | parameters mirror the target; receiver first, `Throwable` / result last | `@Patch.This`, `Argument`, `Return`, `Thrown`, `Field`, `Local`, `VarHandle`, `SuperCall` |
| Lua exposure | - | Java classes and globals exposed to Lua |
| Agent dependencies | none (`java.base` only) | ByteBuddy, native loader on Windows |

They are separate frameworks, not drop-in replacements: PzCore ignores `@Patch` mods and
ZombieBuddy knows nothing about `onEnter` / `onExit` hooks. Both can be attached to the same game
launch as separate agents (`-javaagent:pz-agent.jar` plus ZombieBuddy's `-javaagent` and, on
Windows, its native loader), because the PzCore installer preserves foreign vmArgs. Hook order
between the two agents is not defined, and coexistence on the same target method has not been
verified yet.

## PzCore SDK (Gradle plugin)

Development tools for Project Zomboid modding. Mods compile against game (`zombie.*`)
classes that don't exist outside the game jar; the `pz-sdk` Gradle plugin harvests
code-free API stubs from your local Project Zomboid install into
`build/generated/pzcore-stubs/zombie.jar` and puts them on the compile classpath, so the
classes are available in your IDE after a sync + build:

```kotlin
plugins {
    java
    id("com.chaoswarehq.pz-sdk") version "0.2.0" // publish mavenLocal from this repo, or includeBuild
}

pzSdk {
    gameDir.set("/path/to/ProjectZomboid") // optional: auto-detected (Steam/GOG), or PZ_GAME_DIR / -Ppzcore.gameDir
}
```

Run `./gradlew generateZombieStubs` once (it also runs before `compileJava`); it regenerates
only when the game jar's SHA-256 changes.

## Mod template

The [PzCoreTemplate](https://github.com/ChaoswareHQ/PzCoreTemplate) repository is a ready-to-build
mod project wired to the PzCore SDK plugin:

```powershell
git clone https://github.com/ChaoswareHQ/PzCoreTemplate
cd PzCoreTemplate
./gradlew jar
```

Copy the built jar into `%USERPROFILE%\Zomboid\PzCore\mods`, or run `./gradlew deployMod`.
Rename the `com.example` group and the `com.example.pz` package to your own mod id before
publishing.
