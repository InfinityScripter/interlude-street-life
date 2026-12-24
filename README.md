# Street Life

Bots that behave like people for the [Living Worlds](https://github.com/Teravibes/L2-Living-Worlds) Lineage 2 Interlude server.
They come up to you, talk, trade, buff, call you into a party, and some of them try to cheat you, like in the old days.

[Описание на русском](README.ru.md)

**The bots speak Russian** (in Latin letters by default, because the English client has no Russian font). They understand
Russian in any spelling and only a little English.

| What happens | An honest bot | A cheat |
|---|---|---|
| sells you a weapon | gives what it showed | "lags out" and puts a plain one into the second trade window |
| buys your weapon | pays the price | puts in ten times less |
| enchants your weapon for free | gives it back with +1 | runs away with it |
| "my trade is broken, drop the money" | never | takes it and leaves |
| buffs, resurrection, a party, the way to a shop | yes | |

A stolen thing is not lost: find the cheat on its hunting ground and kill it, and your things fall to the ground.
Cheats can be switched off with one setting.

## Install

You need Living Worlds **v0.5.25**, and it has to be **stopped**. If your server has no `jre` folder, you also need JDK 25.
Make a copy of your database first, as before any change of the server.

1. [Download this repository](https://github.com/InfinityScripter/interlude-street-life/archive/refs/heads/main.zip) and unpack it anywhere.
2. **Windows:** drag your server folder onto `install.bat`. **Linux, macOS:** `./install.sh /path/to/server`
3. Start the server. Bots begin to come up to you within several minutes.

The installer compiles everything aside first. If anything does not fit your server, it stops and changes nothing.
The old files are kept in `before-street-life` inside the server folder. A second install keeps Street Life's `module.ini` and puts
your old phrases there too. Every install sets `TownTalk`, `LivingTradeAdIntervalSeconds` and `LivingTradeAdBotCooldownMinutes` of the
Living Population module.

**Remove:** `install.bat C:\path\to\server undo` or `./install.sh /path/to/server undo`. The server gets its own files and settings
back. Things that cheats still hold are lost then, so win them back first. If the server has crashed, start and stop it once
before: an honest bot may still hold a weapon it was enchanting. Three tables `street_life_*` stay in the database;
[remove.sql](street-life/sql/remove.sql) drops them.

**After an update of the server** its own `GameServer.jar` is back, and Street Life does not work until you install a version made for it.
What the cheats hold waits in the database. If there is no such version yet, remove Street Life.

## Settings

`game/modules/street-life/config/module.ini`, read at the start of the server.

| Setting | Default | What it does |
|---|---|---|
| `Rogues` | `True` | `False` leaves only honest bots |
| `PauseMinutes` | `6` | how often somebody comes up to you |
| `RogueMinLevel` | `15` | players below this level are never cheated |
| `RogueMaxAdena` | `50` | the largest part of your adena a cheat asks for, in percent |
| `Latin` | `True` | `False` writes in Cyrillic, for a client with a Russian font |

A game master can start a scene at once: `.scene sell`, `.scene sell rogue`, `.scene enchant`, `.scene drop rogue`.

## How it is made

* `street-life/`: the module, see [MODULE.md](street-life/MODULE.md). Phrases are plain text files in `data/`, add your own.
* `core/`: 15 server files with small hooks the module needs. [changes.patch](core/changes.patch) shows the difference from v0.5.25
  (commit `1df4c1f6`). If you build the server from source, apply this patch and copy `street-life/` into `dist/game/modules/`.
* No language model and no internet: the bots answer by rules and a small classifier trained on the phrases at every start.

Free talk is the weak side: about one unexpected question in five gets an answer beside the point.

## Checks

Every change is installed on Windows and Linux by GitHub Actions. On Linux the official v0.5.25 pack is started with the bots,
and a test player has to get an answer from one of them. The scenes themselves were played on macOS with v0.5.24.

## License

[GPL-3.0](LICENSE), the same as Living Worlds and [L2J Mobius](https://l2jmobius.org/), whose files in `core/java` were changed in December 2026.
A fan project without any game files, not affiliated with NCSOFT.
