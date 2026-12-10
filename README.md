# BR Bridger

A client-side Fabric mod for Minecraft Java 26.3 that speedbridges for you.

## Use

1. Stand on a block with placeable blocks anywhere in your hotbar.
2. Look in the direction **opposite** to where you want the bridge to go.
3. Press `G`.

The mod only presses keys and moves the camera, the same as a player would. It smoothly turns your view to the nearest straight direction (north, south, east or west) and down toward the bridge, then holds the back key.

Near each edge it taps sneak, so vanilla's sneak-at-edge keeps you from falling off. When your crosshair lands on the side of the edge block, it right-clicks, and vanilla places the block normally. It clicks at most 10 times a second.

When a stack runs out, it presses the hotbar key for the next stack of blocks.

Bridging stops when you:

- press `G` again
- open any screen (inventory, chat, pause menu, ...)
- run out of blocks in your hotbar
- fall off the bridge, die, or start flying

Change the key under **Options > Controls > Key Binds > BR Bridger**.

> Many multiplayer servers treat automated bridging as cheating. Use it in single-player or where it's allowed. I am not responsable for any crap you get in for using this.

## Build

You need a Java 25 JDK.

```sh
./gradlew build
```

The JAR is written to `build/libs/br-bridger-2.0.0.jar`. Install it in a Fabric 26.3 profile together with Fabric API.
