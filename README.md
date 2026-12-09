## Requirements

&nbsp;&nbsp;&nbsp;&nbsp;<sub><img src="https://cdn.simpleicons.org/openjdk/007396" height="16" alt="OpenJDK"></sub> **Java 25** (JDK) - used by the agent and the stub tool<br>
&nbsp;&nbsp;&nbsp;&nbsp;<sub><img src="https://cdn.simpleicons.org/rust/CE422B" height="16" alt="Rust"></sub> **Rust** stable - see `rust-toolchain.toml`<br>
&nbsp;&nbsp;&nbsp;&nbsp;<sub><img src="https://cdn.simpleicons.org/git/F05032" height="16" alt="Git"></sub> **Git** 2.30+ - SHA-256 repository support

## Mod hooks

The agent scans jars in `~/Zomboid/PzCore/mods` and binds hook methods by name. Mods do not
declare targets, annotations, or manifest entries.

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
