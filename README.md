# Desert Rider — Android Kotlin / OpenGL ES 2.0

## Requirements
- Android Studio with Android SDK Platform 35
- JDK 17
- Gradle sync through Android Studio (Gradle wrapper is not included)

## Build
1. Open the `DesertRider` folder in Android Studio.
2. Allow Gradle sync to complete.
3. Run the `app` configuration on an Android device or emulator with OpenGL ES 2.0 support.

## Controls
- Hold LEFT / RIGHT to turn. The horse's head leads the turn before the body follows.
- Tap BOOST for a 2.7-second speed burst. The ability has a 9-second recharge interval.
- The horse runs forward automatically. Hold a direction long enough to turn around.

## Implementation
- Kotlin, one Activity, custom OpenGL ES 2.0 renderer; no third-party game engine or external runtime dependency.
- Landscape orientation with a centered 16:9 render viewport.
- Deterministic block-based desert chunks generated around the player and discarded outside the active region.
- Four cube-built horses and riders are present at the start; additional horse groups are generated across the world.
- Player horse is brown and carries the number 27.
- Solid colors only: no textures, shadows, lighting effects, or post-processing.
