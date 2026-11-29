# AI Baritone (Fabric, client-side)

Type in chat (press T) and an AI (Google Gemini) does it for you using **Baritone**.

    ai get me 20 oak logs
    ai go to 100 64 -200 then mine some iron
    ai follow Steve
    ai stop

## Setup
1. Upload this whole folder to a GitHub repo -> Actions tab -> the `build` run -> download the jar from "Artifacts".
2. Put in `.minecraft/mods`: this jar + Fabric API + a **Baritone jar that matches your Minecraft version**.
3. Join a world, press T and type: `ai key YOUR_GOOGLE_AI_STUDIO_KEY` (stays on your PC, never sent to the server).
4. Then: `ai <anything you want>`.

## Chat controls
| Say | Does |
|---|---|
| `ai <request>` | AI plans it and Baritone does it |
| `ai key <key>` | save your Google AI Studio key |
| `ai stop` | cancel everything |
| `ai listen on/off` | AI hears all your chat (no need to say "ai") |
| `ai clear` | forget the conversation |
| `ai model <name>` | change Gemini model (default gemini-2.5-flash) |

Settings file: `.minecraft/config/aibaritone.json`

## Limits (honest)
- Baritone can walk, mine, farm, follow, explore. It cannot craft, fight, place blocks or use menus, so "do anything" really means "anything Baritone can do".
- Baritone is not officially released for the newest Minecraft versions. Use a community build that matches yours, or the mod will say "Baritone is not installed".
- If the build fails, copy `minecraft_version`, `loader_version`, `fabric_api_version`, `loom_version` from your working Kartik SMP mod's `gradle.properties`.
