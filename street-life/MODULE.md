# Street Life

Living bots come up to a player the way people do. One bot, one player, a minute or two of talk and trade: a *scene*.
In a peace zone a scene comes about every `PauseMinutes`; buffs and resurrection also happen in the field.

| Scene | An honest bot | A cheat |
|---|---|---|
| `SELL` | sells the weapon it shows | shows a +4..+8 one, "lags out", puts a plain or look-alike one into the second window |
| `BUY` | pays what it said | puts in ten times less |
| `ENCHANT` | gives the weapon back with +1 (up to +3, once a day for one player) | runs away with it |
| `DROP` | never | "my trade is broken, drop the money" |
| `DOUBLE` | never | doubles a small sum honestly, runs with the big one |
| `BUFF`, `RESCUE`, `BEG`, `WAY` | buffs, resurrects, asks for some adena, asks the way | never |
| `WITNESS` | tells a robbed player where the cheat is now | never |

Who cheats: a bot with much greed and little loyalty (`BotTraits`), so the same bot is always the same person.

## Rules of the tricks

* Every trick can be seen in the trade window, and the player always presses OK himself. A cheat is a little suspicious to
  look at: too good a price, a hurry, an excuse to open a second window.
* Players below `RogueMinLevel` are left alone, one player is robbed at most once in `RoguePauseMinutes`, and a cheat asks
  for at most `RogueMaxAdena` percent of the purse. One cheat never robs the same player twice while it holds his things.
* Stolen things do not go into the bots' economy. They lie in the table `street_life_loot` until the robbed
  player kills the cheat: then his things fall to the ground, and he may pick them up first for 15 seconds. Without the
  module nobody can win them back: they stay in the table until it is dropped with `sql/remove.sql`.
* After a trick the cheat hides on a hunting ground of its level, not in another town: a `WITNESS` names the place, and
  there it can be killed without karma. Honest bots also warn others by name: "с X не торгуйте, он Y кинул".
* An honest bot that sharpens a weapon writes the owner down in `street_life_held` first (`Held.java`). When the player leaves,
  the bot gives it back at once; when the server dies at that moment, the next start does.
* `Rogues = False` leaves only honest bots.

## Talk

Bots answer whispers, party chat and what is said aloud near them, in the player's own language: rules, no paid model.

```
player's line ─> heard.txt ─> the server's own parsers (orders, trade) ───────────┐
              └> talk.txt + examples.txt + next.txt: topic ─> an answer that fits this bot now ┴> said.txt ─> Latin letters
```

How the topic of a line is found, for every part between commas and full stops:

| Sign | Worth |
|---|---|
| a phrase of `talk.txt` in the line; the same with one wrong letter; the phrase is the whole line | 60; 30; 100 |
| the most alike lines of `examples.txt` | up to 100 |
| what the words mean, learned from all the examples at the start (`Sense.java`, some 15 seconds in the background; 115 MB) | up to 100 |
| the talk is already about this field | 15 |

The best topic wins when it has 100. The talk then stays in the field of that topic (raids, trade, school...): which topics
belong to a field is written at the end of `talk.txt`, `= raid: epic rbdrop ...`; a line that has no topic of its own but
sounds like a field also moves the talk there.

**What is said next** is in `next.txt`: `= raid`, then `@ у него дроп норм | а что с него падает | ...` and the answers.
These lines ("а во сколько", "нас трое всего") mean something only while the talk is about raids, so they are looked for only
then, by a small model of their own per field. This is what keeps a talk of five or six lines on its subject.

Below 100 the answer comes from the field: `?ask.trade` (a question), `?number.trade` ("5кк"). Without a field the bot says
something that fits anything: `?question`, `?yesno`, `?story`, `?invite`, `?you`, `?number`, `?short`, `?english`, `?talk`.
When it understood but cannot do it now (no such buff, somebody else's party), it says so from `?cannot`.
So a wrong answer is mended by five or ten lines in `examples.txt` (a talk begins so) or `next.txt` (a talk goes on so), without code. Phrases are for what must always work.

* `examples.txt`: `@ topic`, then lines as players type them. Every topic should have about thirty.
* `talk.txt`: `@ topic | how players ask it`, then `who it fits | the answer`. Facts are looked up when they are needed:
  `{level}`, `{zone}`, `{way.gk}`. An answer with a blank nobody can fill is not used. `>topic` means the bot asked
  something, `!deed` means it does something: `!buff`, `!heal`, `!come`, `!party`, `!gift`, `!guide:gk`, `!defend` (comes and
  beats the mobs off), `!friend` (sends a friend request).
  Answers with `fallen`, `danger` (a fight on a hunting ground), `losing` (with little health) or `peace` (a peace zone) come before all the others.
  `@ ~topic` is a weak one ("yes", "why"), used when nothing better is found; `@ drop.where?` is a "where?" right after
  `drop`; `>topic` answers what the bot has asked. The head of the file lists all the fits.
* Who a bot is (warm, quiet, blunt, polite, greedy, generous) comes from its traits and never changes. Whom it knows,
  likes or hates comes from the server's own memory of players. What the two did together is in `street_life_past`, one row
  of each kind with its day: the fits `sold`, `buffed`, `partied`..., the blanks `{thing.sold}` and `{when.sold}`.
* `heard.txt` turns players' Russian (any spelling) into the words the server's parsers know, `said.txt` turns the
  server's English lines into Russian, `names.txt` holds classes and places as players call them, `living/` the
  server's own line files in Russian. A server line without Russian is logged once as `no Russian for`.
* Aloud: the bot that was named, targeted or talked with last answers; otherwise the nearest one that can help.
  `Crowd.java` is what bots do with each other near a player: buffs, dances, a word on a hunting ground.
* After an answer the bot stays a while and comes closer, it does not walk away in the middle of a talk. Two neighbours do
  not give the same answer within a minute and a half.
* Unasked, bots whisper to one player at most once in four minutes, scenes and the server's own party offers together
  (`LivingTrades.approach`). A bot does not offer a party for ten minutes after it left one with this player.
* On a hunting ground a line said aloud always finds somebody: the bot in earshot, else the nearest free hunter walks up and
  answers when it is near (`Aloud.answerOnceNear`). While fewer than five hunt around, a hunter of the right level that nobody
  sees now gets a place some 2000 away and comes alive there (`Crowd.hunt`, `LivingPopulationManager.bringHunter`).
* A dead player is raised from as far as 2500, by a spell or a kind bot's scroll (trait `scroll`), up to three casts. The bot
  first comes to where it sees the player, and the mobs forget it meanwhile. Then it stands by for half a minute, heals,
  beats off what attacks the player, and offers a party.
* The gifts of a day (a free enchant, a few coins) are counted by `street_life_past`, so a restart does not renew them.
* What is said to everybody ("народ", "кто нибудь") goes to a bot that can help, else to one that did not answer last.
* "Сядь", "станцуй", "помаши": deeds `!do:<gesture>`, the usual test for a bot.
* A line in English gets only answers with the fit `english`, else one from `?english`.
* A bot in a party with a real player takes no orders from strangers.
* Haggling: a player may name another price or ask for a better one. An honest seller goes down by a fifth at most.
* "WTS Bastard Sword 100k" in the trade chat or aloud brings somebody who wants it, for that price when it is fair;
  "куплю топ д лук" brings the best bow of the grade that the purse allows.

Good settings of `living-population` next to it: `TownTalk = True`, `LivingTradeAdIntervalSeconds = 75`,
`LivingTradeAdBotCooldownMinutes = 45`.

## Files

* `data/lines.txt`: what the bots say in scenes and in the crowd. Several lines per moment, add your own. Restart to load them.
* `config/module.ini`: all the settings.
* `data/examples.txt`, `data/talk.txt`, `data/next.txt`: what the bots understand and answer, see Talk.
* `scripts/StreetLifeModule.java` picks who, whom and when. `Deals.java` and `Kindness.java` hold the plots, one method each,
  read from top to bottom. `Scene.java` is what a plot can do: say, listen, haggle, walk, trade.
* `Speech.java` is the voice the server asks (`LivingSpeech`), `Talk.java` picks the answers, `People.java` knows the facts.

The module needs small hooks in the server: `LivingPopulationManager.huntingSpot` (a place for a cheat to hide),
`LivingPopulationManager.bringHunter(player, place)` (one more hunter near a lonely player),
`LivingPopulationManager.sendHunting(bot, place)` (a cheat hunts at its hideout and keeps out of town for
20 minutes),
`LivingPopulationManager.leaveBotParty(bot)` (out of its own party for good, to join a player's),
`LivingTrades.approach(player)`, `LivingTrades.stage(bot)` (false: somebody else has this bot) makes the server leave the bot's trades and
whispers to the module, `LivingSpeech` lets it read and write the bots' lines (`isSpoken`: a module speaks, so the server does
not guess words like "come" itself; `isElse`: "how much is a teleport" is not about the bot's ad), `LivingTrade.tradeTalk` tells talk about an advertised thing from other talk.

`.scene sell rogue` starts a scene with the nearest free bot at once (game masters, or everyone with `SceneCommandForAll`).
`.scene talk read` reads the talk files anew for a rehearsal, `.scene talk new` takes a bot nearby, `.scene talk <line>` shows
the topics found and what that bot would say. The world itself reads the files at its start.

Scripts of modules are compiled as Java 8: no records, no switch expressions, no text blocks.
