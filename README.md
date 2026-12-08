# BR Bridger

A client-side Fabric mod for Minecraft Java 26.3 that speedbridges for you.

## Use

1. Stand on a block with placeable blocks anywhere in your hotbar.
2. Look in the direction **opposite** to where you want the bridge to go.
3. Press `G`.

The mod snaps your view to the nearest of 8 directions (so straight and diagonal bridges both work), tilts your view down, and walks you backwards. It places a block under each column before you step onto it. It switches to another hotbar stack when the current one runs out.

Bridging stops when you:

- press `G` again
- open any screen (inventory, chat, pause menu, ...)
- run out of blocks in your hotbar
- fall off the bridge, die, or start flying

Change the key under **Options > Controls > Key Binds > BR Bridger**.

> Many multiplayer servers treat automated bridging as cheating. Use it in single-player or where it's allowed.

## Build

You need a Java 25 JDK.

```sh
./gradlew build
```

The JAR is written to `build/libs/br-bridger-2.0.0.jar`. Install it in a Fabric 26.3 profile together with Fabric API.
