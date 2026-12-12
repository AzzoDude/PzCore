<p align="center">
  <img src="assets/thumbnails.png" alt="PzCore" width="320">
</p>

# PzCore

A Java modding framework for Project Zomboid - hook game methods at runtime without touching game files.

[![Template](https://img.shields.io/badge/template-PzCoreTemplate-2ea44f?logo=github&logoColor=white)](https://github.com/ChaoswareHQ/PzCoreTemplate)
[![Gradle plugin](https://img.shields.io/badge/Gradle-pz--sdk-02303A?logo=gradle&logoColor=white)](https://github.com/ChaoswareHQ/PzCore)
[![License: GPL-3.0](https://img.shields.io/badge/license-GPL--3.0-blue)](LICENSE)
[![Java 25](https://img.shields.io/badge/Java-25-007396?logo=openjdk&logoColor=white)](https://openjdk.org/)
[![Rust](https://img.shields.io/badge/Rust-stable-CE422B?logo=rust&logoColor=white)](https://www.rust-lang.org/)

## What is PzCore?

PzCore is a framework for writing Java mods for Project Zomboid without editing or replacing
game files. A mod is an ordinary jar containing plain static methods; the PzCore agent finds
those methods by name, patches the matching game classes in memory, and calls the mod before,
after, or instead of each targeted method.

Around the agent, the project provides the rest of the modding toolchain:

| Part | Purpose |
| --- | --- |
| `java/pz-agent` | the runtime agent: discovers mod jars, resolves hook targets, injects calls |
| `java/pz-sdk` | Gradle SDK plugin: harvests `zombie.jar` API stubs so the game API compiles in the IDE |
| `crates/pzcore-security` | Rust library: game discovery (Steam/GOG), mod inventory and risk, profiles, install/uninstall, LPAC sandbox launcher |
| `crates/pzcore` | `PzCore.exe`, the thin manager binary built on the library |
| `mod/` | PzCore's own mod metadata (`mod.info`, poster, icon, Workshop preview) |
| `PzCoreTemplate` | starter mod project (separate repository) |

## How it works

1. **Startup.** The game launcher is configured once with `-javaagent:pz-agent.jar`. At
   `premain`, before the game's main class runs, the agent registers a
   `ClassFileTransformer`. It is fail-open by design: if the agent, a mod, or a single hook
   fails, that piece is disabled and the game still starts.
2. **Discovery.** Mod jars are collected recursively from the official mod store
   `~/Zomboid/mods` (including the Workshop layout `<ModID>/<version>/media/java/*.jar`).
   Hooks come in two styles: faithful override hooks (a class extending a `zombie.*` class,
   overriding its methods 1:1 — see [Faithful override hooks](#faithful-override-hooks)) and
   the convention style (`public static onEnter<Method>` / `onExit<Method>`). No annotations,
   manifests, or target strings are needed in either style.
3. **Resolution.** Override hooks bind to the same-named, same-descriptor method declared in
   the hook class's superclass chain. For the convention style, the first parameter that is a
   game class is the instance receiver; otherwise the target must be a unique static method
   found in a one-time index of the game jar (`GameApiIndex`). The hook descriptor picks the
   kind: `boolean` enter = cancelling hook, non-void exit = return override, trailing
   `Throwable` = observe the exception.
4. **Injection.** When a targeted game class is loaded, the transformer parses it and injects
   a guarded call to the hook using `java.lang.classfile`, the JDK's own bytecode API. There
   is no ByteBuddy, ASM, or relocation step, and the agent has no runtime dependencies
   (`java.base` and `java.instrument` only).
5. **Isolation.** Every injected call is wrapped in a per-hook guard with bounded logging, and
   the transformer disables itself after repeated failures. Constructors and static
   initializers are never hooked, and hook parameters are copies, so a mod cannot corrupt the
   game method it observes.

Mods can be signed or unsigned. The agent logs the state per jar, never loads a jar with an
invalid signature, and can require signatures with `-Dpzcore.mods.requireSigned=true`.

## Requirements

&nbsp;&nbsp;&nbsp;&nbsp;<sub><img src="https://cdn.simpleicons.org/openjdk/007396" height="16" alt="OpenJDK"></sub> **Java 25** (JDK) - used by the agent and the PzCore SDK<br>
&nbsp;&nbsp;&nbsp;&nbsp;<sub><img src="https://cdn.simpleicons.org/rust/CE422B" height="16" alt="Rust"></sub> **Rust** stable - see `rust-toolchain.toml`<br>
&nbsp;&nbsp;&nbsp;&nbsp;<sub><img src="https://cdn.simpleicons.org/git/F05032" height="16" alt="Git"></sub> **Git** 2.42+ - SHA-256 repository support

## Mod hooks

The agent scans jars in the official Project Zomboid mod store `~/Zomboid/mods` recursively
(`<ModID>/<version>/media/java/*.jar`), then binds hook methods by name. Mods do not declare
targets, annotations, or manifest entries.

### Faithful override hooks

Write the hook as if editing the Project Zomboid source: same package as the game class,
`extends` the real class, and override the exact method 1:1 (same name, parameters, return
type, and `throws`). `this` is the real game instance, so inherited fields and protected or
package-private members are used directly. `super.<method>(...)` calls the original game
method wherever you put it; never calling it replaces the method entirely, and `return x;`
is the game's return value.

```java
package zombie.gameStates;

import zombie.ui.TextManager;
import zombie.ui.UIFont;

public final class MainScreenStateHooks extends MainScreenState {

    @Override
    public void renderBackground() {
        // before the original PZ body
        TextManager.instance.DrawString(UIFont.Medium, 0.0, 0.0, "Hello from PzCore!", 1.0, 1.0, 1.0, 1.0);

        super.renderBackground(); // the original PZ method

        // after the original PZ body
    }
}
```

Rules and limits:

- The target is the method declared in the superclass chain with the same name and
  parameters. `private`, `final`, and `abstract` target methods cannot be overridden (the
  compiler already rejects them against the stubs) — use a legacy hook for those.
- `final` game classes cannot be extended at all; use a legacy hook there too.
- Static methods are hidden, not overridden (`@Override` is not allowed on statics). Call
  the original via the real class name, e.g. `MainScreenState.statik(...)`; the agent
  rewrites it to the original method.
- Your own instance helper methods and instance fields are transplanted too (fields become
  synthetic fields on the game instance), but field *initializers* are rejected: hook
  constructors never run. Move initialization into the hook body. Own static fields and
  static helpers are likewise transplanted into the game class (their initializers run
  merged into the game class's `<clinit>`, guarded so a failing hook initializer cannot
  break game class loading); static state is then per target class.
- Lambdas and method references to the hook class, `instanceof`/casts of `this` to the hook
  class, and extra interfaces on the hook class are not supported yet and are reported as
  skips instead of failing at runtime.
- Multiple mods overriding the same method chain through `super`, outermost first.
  `public static final int ORDER` on the hook class sets the chain position (lower runs
  first), like a subclass order.
- Constructors and static initializers are never hooked, in either style.
- If a hook body throws, the failure is logged (bounded) and the original method runs —
  the same fail-open rule as legacy hooks. Catch your own exceptions for control flow.
- Override hooks are transplanted bytecode. They hot-reload live only on JetBrains Runtime
  with enhanced class redefinition enabled (see [Hot reload](#hot-reload)); elsewhere a
  game restart applies changes.

### Convention hooks (legacy style)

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

## Packaging a mod

The agent never reads `mod.info`: it walks `Zomboid\mods`, opens every jar and binds hook
methods by name. `mod.info` only matters to the game's mod manager:

```text
name=My Mod
id=MyMod
require=PzCore
poster=poster.png
icon=icon.png
```

`require=PzCore` is a game-side dependency: the game loads PzCore first and will not enable
your mod when PzCore is missing. It is recommended for every mod that depends on the PzCore
runtime, but the agent itself works without it (for example during isolated `runGame` runs,
where PzCore is installed automatically).

## Configuration

| Property | Default | Effect |
| --- | --- | --- |
| `-Dpzcore.agent.enabled=false` | `true` | kill switch: the agent registers nothing |
| `-Dpzcore.mods=<path>` | official mod store | scans only this mod folder |
| `-Dpzcore.mods.requireSigned=true` | `false` | refuses unsigned mod jars |
| `-Dpzcore.gameJar=<path>` | from `java.class.path` | game jar used to resolve static targets |
| `-Dpzcore.stats=true` | `false` | logs transform statistics at shutdown |
| `-Dpzcore.hotReload=<classes dir>` | off | reloads mod hooks live while the game runs |

## Hot reload

With `-Dpzcore.hotReload=<classes dir>` the agent routes every legacy hook through a generated
dispatcher and loads mod classes in a fresh class loader. When the IDE recompiles a class,
the dispatcher is repointed: new hook bodies, new fields and changed signatures run without
restarting the game, and mod static state resets like a mod restart. Changes that alter the
game-side call shape (new target method, new parameter list) still need a restart. A failed
reload keeps the previous code running.

Faithful override hooks have no dispatcher to repoint (their bodies are transplanted into
the game class), so they reload by **retransplantation**: when a hook class changes, its
target game classes are retransformed from the cached original game bytes with the fresh
hook bytes. That requires a JVM with enhanced class redefinition — **JetBrains Runtime**
(the JVM bundled with JetBrains IDEs) launched with
`-XX:+AllowEnhancedClassRedefinition`. On JetBrains Runtime, body edits and structural edits
(new helpers/fields) both reload live. On any other JVM, override hook changes are logged
and need a game restart (legacy hooks still hot-reload there). The SDK enables this
automatically when `pzCore.javaHome` (or `-PpzJavaHome`) points at a JetBrains Runtime: it
launches the game on that JVM and passes the enhanced-redefinition flag. A debugger
redefinition of a hook class (for example IntelliJ's _Reload Changed Classes_ over a JDWP
attach) is picked up the same way.

## Safety limits

Mods are treated as untrusted input:

- A jar with an invalid signature is never loaded; unsigned jars load but are logged.
- At most 512 mod jars are appended, and every appended jar is logged.
- Per jar: 4096 zip entries, 64 MiB inflated and 1 MiB per class.
- All jars share a 256 MiB scan budget.
- Hook failures are logged at most 5 times, then silenced; the transformer disables itself
  after 5 transform failures.
- Anything unexpected is contained: the agent fails open and the game still launches.

## Relation to ZombieBuddy

[ZombieBuddy](https://github.com/zed-0xff/ZombieBuddy) is another Java modding framework for
Project Zomboid. Both are Java agents that rewrite game classes at runtime, but their mod-facing
APIs differ:

| | PzCore | ZombieBuddy |
| --- | --- | --- |
| Declaring a hook | override a `zombie.*` class 1:1 (`super` = original), or convention: `onEnterX` / `onExitX` method names | `@Patch(className, methodName)` annotations |
| Bytecode engine | `java.lang.classfile` (JDK) | [ByteBuddy](https://bytebuddy.net/) |
| Loading mod jars | scans `~/Zomboid/mods` | `mod.info`: `require=\ZombieBuddy`, `javaJarFile`, `javaPkgName` |
| Hook bindings | parameters mirror the target; receiver first, `Throwable` / result last | `@Patch.This`, `Argument`, `Return`, `Thrown`, `Field`, `Local`, `VarHandle`, `SuperCall` |
| Lua exposure | - | Java classes and globals exposed to Lua |
| Agent dependencies | none (`java.base` only) | ByteBuddy, native loader on Windows |

They are separate frameworks, not drop-in replacements: PzCore ignores `@Patch` mods and
ZombieBuddy knows nothing about `onEnter` / `onExit` hooks. Both can be attached to the same game
launch as separate agents (`-javaagent:pz-agent.jar` plus ZombieBuddy's `-javaagent` and, on
Windows, its native loader), because the PzCore installer preserves foreign vmArgs. Hook order
between the two agents is not defined, and coexistence on the same target method has not been
verified yet.

The same hook written for each framework:

```java
// ZombieBuddy
import me.zed_0xff.zombie_buddy.annotations.Patch;
import zombie.gameStates.MainScreenState;

@Patch(className = "zombie.gameStates.MainScreenState", methodName = "renderBackground")
public static class RenderBackgroundPatch {
    @Patch.OnEnter
    public static void enter(@Patch.This MainScreenState self) {
        System.out.println("rendering the main menu");
    }

    @Patch.OnExit
    public static void exit(@Patch.This MainScreenState self) {
        System.out.println("main menu rendered");
    }
}
```

```java
// PzCore - plain static methods, no annotations
import zombie.gameStates.MainScreenState;

public final class MyHooks {
    public static void onEnterRenderBackground(MainScreenState self) {
        System.out.println("rendering the main menu");
    }

    public static void onExitRenderBackground(MainScreenState self) {
        System.out.println("main menu rendered");
    }
}
```

The same hook the faithful way — no `self`, no name convention; `super` is the original:

```java
package zombie.gameStates;

public final class MyHooks extends MainScreenState {
    @Override
    public void renderBackground() {
        System.out.println("rendering the main menu");
        super.renderBackground();
        System.out.println("main menu rendered");
    }
}
```

## PzCore SDK (Gradle plugin)

Development tools for Project Zomboid modding. Mods compile against game (`zombie.*`)
classes that don't exist outside the game jar; the `pz-sdk` Gradle plugin harvests
code-free API stubs from your local Project Zomboid install into
`build/generated/pzcore-stubs/zombie.jar` and puts them on the compile classpath, so the
classes are available in your IDE after a sync + build:

```kotlin
plugins {
    java
    id("com.chaoswarehq.pzcore-sdk") version "0.7.2" // publish mavenLocal from this repo, or includeBuild
}

pzSdk {
    gameDir.set("/path/to/ProjectZomboid") // optional: auto-detected (Steam/GOG), or PZ_GAME_DIR / -Ppzcore.gameDir
}
```

Run `./gradlew generateZombieStubs` once (it also runs before `compileJava`); it regenerates
only when the game jar's SHA-256 changes.

### `pzCore {}` dev-run DSL

Applying the plugin also registers the `pzCore` extension (the old `pzGame` name is kept as
an alias) and the `prepareRunDir` / `runGame` tasks. These settings configure a dev run in
the build script; the game's `ProjectZomboid64.json` is only read for launcher defaults.
`gameDir` is optional: when it is unset, the plugin finds the game through the Steam and
GOG libraries.

```kotlin
pzCore {
    // gameDir is auto-detected (Steam/GOG); set it only to override the detection.

    // Hot reload: true by default. Set false (or -PpzHotReload=false) to disable.
    hotReload.set(true)

    // Ordered mod list. Declaration order is load order: prepareRunDir installs the
    // entries in this order and writes the same order to default.txt.
    mods {
        local(file("../mods/library"))        // plain folder, copied as-is
        modProject(project(":mods:alpha"))    // sibling Gradle project; its jar is built first
        self()                                 // this project's <projectDir>/mod + built jar
        workshop("Some Workshop Mod", "1234567890")
        workshop("2345678901", false)          // skipped: not checked, downloaded or enabled
    }

    // Extra JVM args. -Xmx/-Xms replace the launcher's values; required game args
    // cannot be overridden here.
    jvmArgs.add("-Xmx4g")

    // Window size written to the isolated options.ini, and the isolated cache root.
    width.set("1600")
    height.set("900")
    cacheDir.set(file("../Zomboid"))
}
```

`agentJar` follows `cacheDir`, so its default is `Zomboid/PzCore/pz-agent.jar`. In this
repository, `installAgentJar` copies the freshly built SDK agent there and runs
automatically before `prepareRunDir`, so the jar usually needs no explicit configuration.

| Setting | Type | Default | What it does |
|---|---|---|---|
| `gameDir` | `Property<String>` | auto-detected (Steam/GOG) | Project Zomboid install containing `projectzomboid.jar`. Override with `pzSdk.gameDir`, `-Ppzcore.gameDir` or `PZ_GAME_DIR`. |
| `agentJar` | `Property<File>` | `<cacheDir>/PzCore/pz-agent.jar` | Jar passed as `-javaagent:` (`-PpzAgentJar`). The SDK build's `installAgentJar` task copies the built agent here automatically. |
| `hotReload` | `Property<Boolean>` | `true` | Enables the dispatcher/watcher (`-PpzHotReload`; empty or `false` disables). |
| `hotReloadDir` | `Property<File>` | `build/classes/java/main` | Classes directory recompiled on save and watched by the agent. |
| `mods {}` | ordered block | empty | Mod list whose call order is load order (see the methods below). |
| `mods` | `ListProperty<File>` | empty | Legacy flat local-mod list, appended after `mods {}`. |
| `workshopIds` | `ListProperty<String>` | empty | Legacy flat Workshop list (`-PpzWorkshopIds=111,222`), appended after `mods {}`. |
| `workshopMods` | `MapProperty<String,String>` | empty | Legacy named Workshop map (`label` to ID), appended after `mods {}`. |
| `workshop {}` | nested block | empty | Legacy `mod(name,id,enabled)` / `id(id,enabled)`; appended after `mods {}`. |
| `jvmArgs` | `ListProperty<String>` | empty | Extra VM args; `-Xmx`/`-Xms` replace launcher values. |
| `width`, `height` | `Property<String>` | `1280`, `720` | Window size written to `options.ini` (`-PpzWidth`/`-PpzHeight`). |
| `cacheDir` | `Property<File>` | `Zomboid/` under the project | Isolated `-cachedir`; dev runs never touch the real save folder. |
| `javaHome` | `Property<String>` | unset (`-PpzJavaHome`) | JVM home for `runGame`. Point it at a JetBrains Runtime (e.g. an IDE `jbr` directory) to enable live reload of faithful override hooks; the SDK then adds `-XX:+AllowEnhancedClassRedefinition`. |

Inside `mods {}`:

| Entry | What it adds |
|---|---|
| `local(path)` / `local(path, enabled)` | A mod folder copied as-is into the dev cache. |
| `self()` / `self(dir)` / `self(dir, enabled)` | This project's mod, defaulting to `<projectDir>/mod`; its built jar is copied into the installed mod. |
| `modProject(project)` / `project(project)` (and `enabled` overloads) | A sibling Gradle project's `<projectDir>/mod`; `prepareRunDir` and `runGame` depend on that project's `jar`, and the fresh jar is copied into the installed mod. |
| `workshop(id)` / `workshop(name, id)` (and `enabled` overloads) | A Workshop item; `false` skips it entirely. |

The call order inside `mods {}` is the load order. Disabled entries are skipped and do not
occupy a position; duplicate mod IDs warn and keep the first declaration. Entries from the
legacy flat settings and the nested `workshop {}` block are appended after the block in
their previous order, so old build scripts keep working. A Workshop ID disabled in
`mods {}` also suppresses the same ID from the legacy settings.

`prepareRunDir` builds the isolated cache: it writes `options.ini`, installs the mods in
that order, enables them in `default.txt`, and writes `pzcore-modlist.txt` with the same
numbered order plus per-source split lists. For each Workshop entry it checks the Steam
library first; if the item is missing it downloads it with SteamCMD (or asks the Steam
client to subscribe), verifies the content, and only then lets `runGame` start the game.
A failed download stops the run instead of launching without the mod. `runGame` starts the
game with the agent, the configured mod paths and, when enabled, the hot-reload classes
directory.

All settings are lazy Gradle properties (`Property`, `ListProperty`, `MapProperty`), so
they can also be supplied from `gradle.properties` or the command line, e.g.
`-Ppzcore.gameDir=...`, `-PpzAgentJar=...`, or `-PpzWorkshopIds=111,222`.

## Mod template

The [PzCoreTemplate](https://github.com/ChaoswareHQ/PzCoreTemplate) repository is a ready-to-build
mod project wired to the PzCore SDK plugin:

```powershell
git clone https://github.com/ChaoswareHQ/PzCoreTemplate
cd PzCoreTemplate
./gradlew jar
```

Copy the built jar into `%USERPROFILE%\Zomboid\mods`, or run `./gradlew deployMod`.
Rename the `com.example` group and the `com.example.pz` package to your own mod id before
publishing.
