# Donut Market (Fabric, Minecraft 26.4.1)

## Build the jar
On a PC with JDK 25 and Gradle 9.9.4: run `gradle build`. The jar lands in `build/libs/`
(use the one without "-sources"). Or upload this folder to a GitHub repo, open the Actions tab,
and download `donutmarket-jar` when the build finishes.
Put the jar and Fabric API in your `mods` folder.

## The menu
Press **J** in game. Put your key in the Setup tab (change the key bind under Controls).
Scroll the right panel with the mouse wheel.

## First use
Donut disabled its API, so the mod reads the auction pages you open. Type `/ah`, flip through pages, then press J.

## Commands
- `/market seen` shows how much has been read
- `/market rich <name>` adds a player from /baltop
- `/market metas`, `/market price kelp`
- `/market setprice bone_meal 20` for /sell or /order prices (0 removes it)
- `/market farm add kelp1 50000000`
- `/market farm output kelp1 dried_kelp_block 7200`
- `/market farm input kelp1 bone_meal 3000`
- `/market farm check kelp1`  (use your own farm's real rates)
- `/market flips`, `/market crafts`, `/market trends`, `/market rich`

## Limits
- Prices are the low end of auction asking prices you have viewed, not completed sales. Orders and /sell are not read.
- "usual" price needs at least 4 scans.
- `rich` is a guess from visible sales and stats.
- Flips may be gone by the time you look. Check the item yourself before buying.
