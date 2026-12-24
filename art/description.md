# NeroLink

**Check your colony from the couch, claim a quest reward on the bus, and see your world map on your phone.** NeroLink is a Minecraft companion app and server mod: the mod goes on your server, the free Android app goes in your pocket, and your Nero mods show up on it.

The app talks to the world you really play in, so what you see is live. When you do something in the app, such as claiming a reward or placing a waypoint, it happens in the game. Get it on [Google Play](https://play.google.com/store/apps/details?id=za.co.neroland.nerolink): no account, no ads, and a demo mode if you want to look around first.

## Why you'll want it

- 🗺️ **Your map in your pocket.** With NeroMaps, browse the land you have explored in 2D or 3D and place waypoints for your next session.
- 📜 **Quests that keep going.** With NeroQuests, watch objectives tick up live and claim rewards from your phone.
- 🏘️ **Look in on your colony.** With NeroColonies, see how your people are doing, what they need, and choose what comes first.
- 🔍 **"Do we have any iron?"** With NeroLogistics, search the storage near you and follow drones and shipments.
- ⚙️ **A second screen for your factory.** With NeroTech, keep an eye on nearby machines and see which ones are raising an alarm.
- 📖 **Mod wikis within reach.** Look things up on your phone without leaving the game.
- 🔐 **Pairing takes a minute.** One command gives you a code, you type it in, done. No port forwarding.

## Your first hour

1. Put NeroLink and Neroland Core on your server or in your singleplayer mods folder, and start the world.
2. An operator runs `/nerolink setup` once and agrees to the connection service. This is what saves you from port forwarding.
3. Install the app from Google Play.
4. In game, run `/nerolink pair`. You get a link code that works once and lasts five minutes.
5. Type the code into the app. Your server appears, with a section for each supported Nero mod you play with.

## Even better together

Each of these is optional and adds its own section to the app:

- **[NeroMaps](https://www.curseforge.com/minecraft/mc-mods/neromaps)**: your explored map and waypoints.
- **[NeroQuests](https://www.curseforge.com/minecraft/mc-mods/neroquests)**: live objectives and rewards.
- **[NeroColonies](https://www.curseforge.com/minecraft/mc-mods/nerocolonies)**: your colony's people, needs and progress.
- **[NeroLogistics](https://www.curseforge.com/minecraft/mc-mods/nerologistics)**: storage search, drones and deliveries.
- **[NeroTech](https://www.curseforge.com/minecraft/mc-mods/nerotech)**: machines near you, their alarms and a production planner.

## Good to know

- **Minecraft 1.20 to 26.4.1** on NeoForge (1.20.2 and up), Forge (every version except 1.20.5) and Fabric.
- **Required:** [Neroland Core](https://www.curseforge.com/minecraft/mc-mods/neroland-core), plus Fabric API on Fabric.
- **Bring at least one other Nero mod.** With only Neroland Core, the app shows progress, alerts and your mod list, and not much else.
- **Only the server needs it.** Other players can join without NeroLink, and it adds no blocks or items to the world.
- **It is not remote play.** You cannot walk around or build from the app, and it can only do what you could do in game yourself.
- **Prefer to stay local?** The app can connect straight over your home network. Singleplayer worlds open no port unless you allow it.
- **Server owners** can make it read-only, set rate limits and choose what actions are allowed. Players see their phones with `/nerolink devices` and remove them with `/nerolink revoke`.
- **Modpacks are welcome.** No need to ask, just credit "NeroLink by Neroland" and link this page and the [GitHub repository](https://github.com/Neroland/nerolink).

## Links

- [NeroLink on nerolandmc.net](https://nerolandmc.net/mods/nerolink/)
- [Wiki](https://github.com/Neroland/nerolink/wiki)
- [Discord](https://discord.gg/ArPXvYUzJG)
- [Issues](https://github.com/Neroland/nerolink/issues)
- [Changelog](https://github.com/Neroland/nerolink/blob/main/CHANGELOG.md)
- [NeroLink app](https://nerolandmc.net/nerolink/): everything about the app.

**Privacy:** NeroLink sends anonymous crash reports: the error and the mod, game, loader, Java and system versions, never names, IPs, pairing codes or world data. Turn them off with `telemetryEnabled=false` in `config/nerolink.properties`. The server stores your player ID, the paired device's name, a scrambled access key, pairing and last-connected times, notification choices and a few milestones; unused devices are removed after 90 days. The connection service passes data along without storing it, but it is not end-to-end encrypted. Use "Delete my NeroLink data" in the app or `/neroland data eraseme` to erase your data. The app itself can send basic usage statistics, which you can switch off. Details: [PRIVACY.md](https://github.com/Neroland/nerolink/blob/main/PRIVACY.md).

*Created by Neroland. The project logo was made with the help of AI image tools.*
