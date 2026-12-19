Microbots - Fabric mod for Minecraft 1.21.11 (Java)

BUILD (needs JDK 21):
  1) Easiest: generate a fresh template from https://fabricmc.net/develop (1.21.11),
     copy the folder "src" from this project over the template's "src", then run:
         ./gradlew build
  2) Or, if you already have Gradle 9 installed, run "gradle build" here.
  The playable jar appears in build/libs/microbots-1.0.0.jar  (NOT the -sources one).
  Put it in .minecraft/mods/ next to Fabric API.

PLAY:
  /mb give                 -> Neuro-Transmitter helmet + Neuro-Pen
  type in chat: wall, wings, bridge, attack, tornado, shield, cloud
  Right-click with the Neuro-Pen (or type "draw") -> pen appears, look around to draw.
  Right-click again -> stop. Type "clear" to erase.
