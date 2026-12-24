package modules.streetlife;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Stream;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.handler.IVoicedCommandHandler;
import org.l2jmobius.gameserver.livingpop.BotTraits;
import org.l2jmobius.gameserver.livingpop.LivingLines;
import org.l2jmobius.gameserver.livingpop.LivingPopulationManager;
import org.l2jmobius.gameserver.livingpop.LivingSpeech;
import org.l2jmobius.gameserver.livingpop.LivingTrades;
import org.l2jmobius.gameserver.managers.FakePlayerChatManager;
import org.l2jmobius.gameserver.managers.PhantomManager;
import org.l2jmobius.gameserver.model.Location;
import org.l2jmobius.gameserver.model.World;
import org.l2jmobius.gameserver.model.actor.Creature;
import org.l2jmobius.gameserver.model.actor.Npc;
import org.l2jmobius.gameserver.model.actor.Player;
import org.l2jmobius.gameserver.model.events.EventType;
import org.l2jmobius.gameserver.model.events.holders.actor.creature.OnCreatureDeath;
import org.l2jmobius.gameserver.model.events.holders.actor.player.OnPlayerChat;
import org.l2jmobius.gameserver.model.events.holders.actor.player.OnPlayerLevelChanged;
import org.l2jmobius.gameserver.model.events.holders.actor.player.inventory.OnPlayerItemDrop;
import org.l2jmobius.gameserver.model.item.Weapon;
import org.l2jmobius.gameserver.model.item.instance.Item;
import org.l2jmobius.gameserver.model.zone.ZoneId;
import org.l2jmobius.gameserver.modules.GameModule;
import org.l2jmobius.gameserver.modules.ModuleConfig;
import org.l2jmobius.gameserver.modules.ModuleContext;
import org.l2jmobius.gameserver.network.enums.ChatType;
import org.l2jmobius.gameserver.network.serverpackets.CreatureSay;
import org.l2jmobius.gameserver.network.serverpackets.FriendAddRequest;
import org.l2jmobius.gameserver.network.serverpackets.SocialAction;

/** Picks who comes up to whom, with what, and when. The plots are in {@link Deals} and {@link Kindness}, the talk in {@link Talk}. See MODULE.md. */
public class StreetLifeModule implements GameModule
{
	private enum Act
	{
		SELL,
		BUY,
		ENCHANT,
		DROP,
		DOUBLE,
		BUFF,
		BEG,
		WAY,
		WITNESS,
		RESCUE
	}

	private static final int TICK_MS = 5000;
	private static final int NEAR = 900;
	private static final int CALLED = 1200;
	/** "станцуй", "сядь": the number of the gesture follows, 0 is to sit down. */
	private static final String GESTURE = "do:";
	private static final int RESCUED = 2500;
	private static final int REVENGE = 2000;
	private static final int FIGHT_SECONDS = 45;
	private static final int APPLAUD = 11;
	private static final long AD_MS = 60_000L;
	private static final long HELP_PAUSE_MS = 2 * 60_000L;
	private static final long RESCUE_PAUSE_MS = 30_000L;
	private static final long WITNESS_PAUSE_MS = 30 * 60_000L;
	private static final long GIFT_PAUSE_MS = 24 * 3600_000L;

	private ModuleConfig _config;
	private Logger _log;
	private Lines _lines;
	private Loot _loot;
	private Held _held;
	private Past _past;
	private Talk _talk;
	private Aloud _aloud;
	private Crowd _crowd;
	private LivingLines _ownLines;
	private final Map<Integer, Scene> _playing = new ConcurrentHashMap<>();
	/** The earliest time of the next scene, trick, warning and rescue of each player. */
	private final Map<Integer, Long> _nextScene = new ConcurrentHashMap<>();
	private final Map<Integer, Long> _nextTrick = new ConcurrentHashMap<>();
	private final Map<Integer, Long> _nextWitness = new ConcurrentHashMap<>();
	private final Map<Integer, Long> _nextRescue = new ConcurrentHashMap<>();
	private final Map<Integer, Long> _nextPity = new ConcurrentHashMap<>();
	private final Map<Integer, Long> _nextHeal = new ConcurrentHashMap<>();

	@Override
	public void onEnable(ModuleContext context)
	{
		_config = context.config();
		if (!_config.getBoolean("Enabled", false))
		{
			return;
		}
		_log = context.logging();
		try
		{
			final Path data = Path.of("modules/street-life/data");
			_lines = new Lines(data.resolve("lines.txt"));
			_loot = new Loot();
			_held = new Held();
			_past = new Past();
			People.past(_past);
			_talk = new Talk(data.resolve("talk.txt"), data.resolve("examples.txt"), new Errands());
			_aloud = new Aloud(_talk);
			_crowd = new Crowd(_lines, _aloud, _loot);
			LivingSpeech.set(new Speech(data, _talk, _config.getBoolean("Latin", true), _log));
			final List<String> problems = new ArrayList<>();
			_ownLines = LivingLines.load(data.resolve("living").toFile(), problems);
			problems.forEach(problem -> _log.warning("street-life: " + problem));
		}
		catch (IOException | SQLException e)
		{
			throw new IllegalStateException("street-life can not start: " + e.getMessage(), e);
		}
		context.events().onGlobal(EventType.ON_PLAYER_CHAT, this::heard);
		context.events().onGlobal(EventType.ON_PLAYER_ITEM_DROP, this::dropped);
		context.events().onPlayers(EventType.ON_PLAYER_LEVEL_CHANGED, this::levelled);
		context.events().onPlayers(EventType.ON_CREATURE_DEATH, this::died);
		context.handlers().registerVoicedCommand(new SceneCommand());
		ThreadPool.scheduleAtFixedRate(this::tick, TICK_MS, TICK_MS);
	}

	private static boolean isHuman(Creature creature)
	{
		final Player player = creature == null ? null : creature.asPlayer();
		return (player != null) && (player.getClient() != null) && !player.isInOfflineMode() && !PhantomManager.getInstance().isPhantom(player);
	}

	/** @return whether the server leaves whispers to this bot without an answer: an Olympiad hero in town, or an actor of a scene with somebody else */
	private static boolean needsVoice(Player target)
	{
		if ((target == null) || (target.getClient() != null) || !PhantomManager.getInstance().isPhantom(target) || PhantomManager.getInstance().isAutopilot(target))
		{
			return false;
		}
		return PhantomManager.getInstance().isLivingPopulation(target) ? LivingTrades.staged(target.getObjectId()) : target.isNoble();
	}

	private void tick()
	{
		if (LivingLines.get() != _ownLines)
		{
			LivingLines.set(_ownLines); // the server loads its English ones when the world is up
		}
		final List<Player> seen = new ArrayList<>(); // players who stand together see the same bots
		for (Player player : World.getInstance().getPlayers())
		{
			try
			{
				if (!isHuman(player))
				{
					continue;
				}
				if (!player.isDead() && seen.stream().allMatch(other -> other.calculateDistance2D(player) > (2 * NEAR)) && seen.add(player) && (Rnd.get(100) < _config.getInt("CrowdChance", 12)))
				{
					_crowd.live(player);
				}
				if (!player.isInsideZone(ZoneId.PEACE))
				{
					_crowd.share(player, _past);
				}
				_loot.thievesOf(player, REVENGE).stream().filter(thief -> !thief.isInsideZone(ZoneId.PEACE)).forEach(Player::updatePvPStatus); // purple: revenge costs no karma
				if (!_playing.containsKey(player.getObjectId()))
				{
					if (!player.isDead())
					{
						_aloud.greet(player);
					}
					visit(player);
				}
			}
			catch (Exception e)
			{
				_log.log(Level.WARNING, "street-life: " + e.getMessage(), e);
			}
		}
	}

	private void visit(Player player)
	{
		final int id = player.getObjectId();
		if (player.isDead())
		{
			if (player.isReviveRequested())
			{
				return; // somebody has raised him, the box waits for an answer
			}
			PhantomManager.getInstance().livingPopulationPhantoms().values().stream().filter(bot -> isReachable(bot, player, RESCUED) && !isWithPlayers(bot) && !PhantomManager.isLivingUnderAttack(bot)).min(Comparator.comparing((Player bot) -> !Kindness.canResurrect(bot)).thenComparing(bot -> !Kindness.raises(bot, player)).thenComparing(player::calculateDistance2D)).ifPresent(bot ->
			{
				final boolean helps = Kindness.raises(bot, player);
				final Map<Integer, Long> next = helps ? _nextRescue : _nextPity;
				if (isTime(next, id) && (helps || isReachable(bot, player)))
				{
					next.put(id, in(helps ? RESCUE_PAUSE_MS : HELP_PAUSE_MS));
					play(Act.RESCUE.name(), false, bot, player, Kindness::rescue);
				}
			});
			return;
		}
		if (player.isInCombat() && (player.getCurrentHpPercent() < 50) && !player.isInParty() && isTime(_nextHeal, id))
		{
			PhantomManager.getInstance().livingPopulationPhantoms().values().stream().filter(bot -> isReachable(bot, player) && (Kindness.healOf(bot) != null) && !isWithPlayers(bot) && !PhantomManager.isLivingUnderAttack(bot)).min(Comparator.comparingDouble(player::calculateDistance2D)).ifPresent(bot ->
			{
				_nextHeal.put(id, in(HELP_PAUSE_MS));
				play("HEAL", false, bot, player, Kindness::save);
			});
			return;
		}
		if (_nextScene.putIfAbsent(id, in(Rnd.get(pause() / 2))) == null) // a newcomer looks around first
		{
			return;
		}
		if (!isTime(_nextScene, id) || player.isInCombat() || player.isInStoreMode() || player.isProcessingTransaction() || player.isInOlympiadMode())
		{
			return;
		}
		final boolean trick = _config.getBoolean("Rogues", true) && (player.getLevel() >= _config.getInt("RogueMinLevel", 15)) && isTime(_nextTrick, id) && (Rnd.get(100) < _config.getInt("RogueChance", 50));
		final List<Player> bots = near(player).toList();
		final List<Player> rogues = bots.stream().filter(bot -> trick && isRogue(bot) && !_loot.hasRobbed(bot, player)).toList();
		final List<Player> cast = rogues.isEmpty() ? bots.stream().filter(bot -> !isRogue(bot)).toList() : rogues;
		if (cast.isEmpty())
		{
			return;
		}
		final Player bot = cast.get(Rnd.get(cast.size()));
		final List<Act> acts = Stream.of(Act.values()).filter(act -> fits(act, bot, player, !rogues.isEmpty())).toList();
		if (!acts.isEmpty() && LivingTrades.approach(player))
		{
			play(acts.contains(Act.WITNESS) ? Act.WITNESS : acts.get(Rnd.get(acts.size())), bot, player, !rogues.isEmpty());
		}
	}

	/** "Продам Bastard Sword": somebody who stands near comes to buy it, or to cheat. */
	private void answerAd(Player player, String line)
	{
		final String ad = ad(line);
		final Weapon weapon = advertised(player, line);
		if ((weapon == null) || _playing.containsKey(player.getObjectId()))
		{
			return;
		}
		final boolean selling = ad.contains("wts");
		final Item own = player.getInventory().getItemByItemId(weapon.getId());
		_nextScene.put(player.getObjectId(), in(AD_MS)); // nobody else comes up with something of their own meanwhile
		final List<Player> bots = near(player).filter(bot -> !_loot.hasRobbed(bot, player)).toList();
		if (bots.isEmpty())
		{
			return;
		}
		final Player bot = bots.get(Rnd.get(bots.size()));
		final boolean rogue = _config.getBoolean("Rogues", true) && (player.getLevel() >= _config.getInt("RogueMinLevel", 15)) && isTime(_nextTrick, player.getObjectId()) && isRogue(bot);
		final int named = Lines.adena(ad.replace(weapon.getName().toLowerCase(Locale.ROOT), ""), weapon.getReferencePrice());
		final int budget = selling || (named == 0) ? budget(player, rogue) : Math.min(named, budget(player, rogue));
		if (selling)
		{
			play("BUY for an ad", rogue, bot, player, scene -> Deals.buy(scene, rogue, own, rogue ? 0 : named));
		}
		else if (Goods.fair(weapon) <= budget)
		{
			play("SELL for an ad", rogue, bot, player, scene -> Deals.sell(scene, rogue, budget, weapon));
		}
	}

	/** @return the weapon of an ad that somebody near may want or have, or null */
	private Weapon advertised(Player player, String line)
	{
		final String ad = ad(line);
		final boolean selling = ad.contains("wts");
		if ((!selling && !ad.contains("wtb")) || !player.isInsideZone(ZoneId.PEACE))
		{
			return null;
		}
		final Weapon named = Goods.named(ad);
		if (selling)
		{
			return (named != null) && (player.getInventory().getItemByItemId(named.getId()) != null) ? named : null;
		}
		return named == null ? Goods.wanted(line, player, budget(player, false)) : Goods.isAround(named, player) ? named : null;
	}

	/** "Xanus кидала!" for the whole town: the cheat answers, and somebody near agrees. */
	private void denounced(Player player, String line)
	{
		final Loot.Thing lost = _loot.named(line, player);
		if ((lost == null) || !isTime(_nextWitness, player.getObjectId()))
		{
			return;
		}
		_nextWitness.put(player.getObjectId(), in(WITNESS_PAUSE_MS));
		final Player thief = World.getInstance().getPlayer(lost.thiefId);
		if (thief != null)
		{
			ThreadPool.schedule(() -> player.sendPacket(new CreatureSay(thief, ChatType.WHISPER, lost.thief, _lines.pick("denounced.thief"))), Rnd.get(5_000, 12_000));
		}
		near(player).filter(bot -> bot.getObjectId() != lost.thiefId).findAny().ifPresent(bot -> ThreadPool.schedule(() -> bot.broadcastPacket(new CreatureSay(bot, ChatType.GENERAL, bot.getName(), _lines.pick("denounced.near", "name", lost.thief))), Rnd.get(8_000, 20_000)));
	}

	private long pause()
	{
		return _config.getInt("PauseMinutes", 6) * 60_000L;
	}

	static long in(long ms)
	{
		return System.currentTimeMillis() + ms;
	}

	static <K> boolean isTime(Map<K, Long> next, K key)
	{
		return System.currentTimeMillis() >= next.getOrDefault(key, 0L);
	}

	/** Live bots around the player that have nothing urgent to do. */
	static Stream<Player> near(Player player)
	{
		return PhantomManager.getInstance().livingPopulationPhantoms().values().stream().filter(bot -> (bot.calculateDistance2D(player) < NEAR) && (bot.getInstanceId() == player.getInstanceId()) && !bot.isDead() && !bot.isInStoreMode() && !bot.isInParty() && !bot.isMounted() && !bot.isFishing() && !bot.isProcessingTransaction() && !PhantomManager.getInstance().isLivingEngaged(bot) && !LivingTrades.staged(bot.getObjectId()));
	}

	/** @return whether a bot can come when the player asks for something, maybe after its fight or from its own party */
	private static boolean isReachable(Player bot, Player player)
	{
		return isReachable(bot, player, CALLED);
	}

	private static boolean isReachable(Player bot, Player player, int distance)
	{
		return (bot != null) && (bot.calculateDistance2D(player) < distance) && (bot.getInstanceId() == player.getInstanceId()) && !bot.isDead() && !bot.isInStoreMode() && !bot.isMounted() && !bot.isFishing() && !bot.isProcessingTransaction() && ((bot.getParty() == null) || (bot.getParty() != player.getParty())) && !LivingTrades.staged(bot.getObjectId());
	}

	/** @return whether the bot is in a party with a real player: nobody else sends it anywhere */
	static boolean isWithPlayers(Player bot)
	{
		return bot.isInParty() && bot.getParty().getMembers().stream().anyMatch(StreetLifeModule::isHuman);
	}

	private boolean isRogue(Player bot)
	{
		final BotTraits traits = LivingPopulationManager.getInstance().traitsOf(PhantomManager.getInstance().livingBotIdOf(bot));
		return (traits != null) && (traits.greed() >= _config.getInt("RogueGreed", 55)) && (traits.loyalty() <= _config.getInt("RogueLoyalty", 45));
	}

	private int budget(Player player, boolean rogue)
	{
		return Goods.round((int) (player.getAdena() * (rogue ? _config.getInt("RogueMaxAdena", 50) / 100.0 : 0.6)));
	}

	/** What the thing on offer may be worth: a cheat asks more for it. */
	private int worth(Player player, boolean rogue)
	{
		return (int) (budget(player, rogue) * (rogue ? 0.6 : 1));
	}

	private boolean fits(Act act, Player bot, Player player, boolean rogue)
	{
		final int budget = budget(player, rogue);
		if (act == Act.BUFF)
		{
			return !rogue && !Kindness.buffsFor(bot, player).isEmpty();
		}
		if (!player.isInsideZone(ZoneId.PEACE))
		{
			return false;
		}
		switch (act)
		{
			case SELL:
				return Deals.canSell(player, worth(player, rogue));
			case BUY:
				return Deals.canBuy(player);
			case ENCHANT:
				return Deals.canEnchant(player) && (rogue || !_past.isLately(player, "sharpened", GIFT_PAUSE_MS)); // once a day, or honest bots are a free smithy
			case DROP:
				return rogue && Deals.canSell(player, budget);
			case DOUBLE:
				return rogue && (budget >= 20_000);
			case BEG:
				return !rogue && (bot.getLevel() <= player.getLevel()) && (player.getAdena() >= 20_000);
			case WAY:
				return !rogue && (bot.getLevel() <= 25);
			case WITNESS:
				return !rogue && (_loot.lostBy(player) != null) && isTime(_nextWitness, player.getObjectId());
			default:
				return false;
		}
	}

	private boolean play(Act act, Player bot, Player player, boolean rogue)
	{
		return play(act.name(), rogue, bot, player, scene -> perform(act, scene, rogue));
	}

	/** Starts a scene. @return whether the bot was free for it */
	private boolean play(String deed, boolean rogue, Player bot, Player player, Consumer<Scene> plot)
	{
		final String name = deed + (rogue ? " (rogue)" : "");
		final Scene scene = new Scene(bot, player, _lines, _loot, _held, _past, _talk);
		final LivingPopulationManager population = LivingPopulationManager.getInstance();
		if ((_playing.putIfAbsent(player.getObjectId(), scene) != null) || !LivingTrades.stage(bot))
		{
			_playing.remove(player.getObjectId(), scene);
			return false;
		}
		if (!population.holdForWar(bot))
		{
			LivingTrades.unstage(bot);
			_playing.remove(player.getObjectId(), scene);
			return false;
		}
		PhantomManager.getInstance().setLivingIdle(bot, true);
		Thread.ofVirtual().name("street-life " + name).start(() ->
		{
			String end = "done";
			try
			{
				plot.accept(scene);
			}
			catch (Scene.Over e)
			{
				end = e.getMessage();
			}
			catch (Exception e)
			{
				end = "failed";
				_log.log(Level.WARNING, "street-life: " + name + " failed: " + e.getMessage(), e);
			}
			finally
			{
				try
				{
					scene.cleanUp();
					if (scene.isRobbed())
					{
						scene.flee();
					}
				}
				catch (Exception e)
				{
					_log.log(Level.WARNING, "street-life: " + name + " did not end well: " + e.getMessage(), e);
				}
				if (scene.isRobbed())
				{
					end += ", robbed";
				}
				if (rogue)
				{
					_nextTrick.put(player.getObjectId(), in(_config.getInt("RoguePauseMinutes", 40) * 60_000L));
				}
				LivingTrades.unstage(bot);
				population.releaseWar(bot);
				_nextScene.put(player.getObjectId(), in((pause() / 2) + Rnd.get(pause())));
				_playing.remove(player.getObjectId(), scene);
				if ((deed.equals(Act.RESCUE.name()) || deed.equals("res")) && !player.isDead() && LivingTrades.approach(player))
				{
					_aloud.speakFirst(bot, player, "?raised");
				}
				_log.info("street-life: " + name + " " + bot.getName() + " -> " + player.getName() + ": " + end);
			}
		});
		return true;
	}

	private void perform(Act act, Scene scene, boolean rogue)
	{
		final int budget = budget(scene.player, rogue);
		switch (act)
		{
			case SELL:
				Deals.sell(scene, rogue, budget, Goods.tempting(scene.player, worth(scene.player, rogue)));
				break;
			case BUY:
				Deals.buy(scene, rogue, Goods.bestWeapon(scene.player), 0);
				break;
			case ENCHANT:
				Deals.enchant(scene, rogue);
				break;
			case DROP:
				Deals.drop(scene, budget);
				break;
			case DOUBLE:
				Deals.doubled(scene, budget);
				break;
			case BUFF:
				Kindness.buff(scene);
				break;
			case BEG:
				Kindness.beg(scene);
				break;
			case WAY:
				Kindness.askWay(scene);
				break;
			case RESCUE:
				Kindness.rescue(scene);
				break;
			case WITNESS:
				_nextWitness.put(scene.player.getObjectId(), in(WITNESS_PAUSE_MS));
				final Loot.Thing lost = _loot.lostBy(scene.player);
				final Player thief = World.getInstance().getPlayer(lost.thiefId);
				final Location at = thief != null ? thief.getLocation() : LivingPopulationManager.getInstance().coldPosition(lost.thiefId);
				if (at != null)
				{
					final String zone = People.pair(lost.thief, scene.player).fact("zone");
					Kindness.witness(scene, lost.thief, zone != null ? "в " + zone : "возле " + People.name(FakePlayerChatManager.nearestLocation(at.getX(), at.getY())).replaceFirst("^(в|возле) ", ""));
				}
				break;
		}
	}

	// What happens around

	private void heard(OnPlayerChat event)
	{
		final Scene scene = _playing.get(event.getPlayer().getObjectId());
		if ((scene != null) && ((event.getChatType() == ChatType.GENERAL) || ((event.getChatType() == ChatType.WHISPER) && (event.getTarget() == scene.bot))) && scene.hears(event.getText(), event.getChatType() == ChatType.GENERAL))
		{
			return;
		}
		if (((event.getChatType() == ChatType.TRADE) || (event.getChatType() == ChatType.SHOUT)) && isHuman(event.getPlayer()))
		{
			denounced(event.getPlayer(), event.getText());
			ThreadPool.schedule(() -> answerAd(event.getPlayer(), event.getText()), Rnd.get(8_000, 25_000));
		}
		else if ((event.getChatType() == ChatType.GENERAL) && !event.getText().startsWith(".") && isHuman(event.getPlayer()))
		{
			if (advertised(event.getPlayer(), event.getText()) != null)
			{
				ThreadPool.schedule(() -> answerAd(event.getPlayer(), event.getText()), Rnd.get(3_000, 8_000));
				return;
			}
			_aloud.heard(event.getPlayer(), event.getText());
		}
		else if ((event.getChatType() == ChatType.WHISPER) && isHuman(event.getPlayer()) && needsVoice(event.getTarget()))
		{
			_aloud.whispered(event.getTarget(), event.getPlayer(), event.getText());
		}
	}

	private static String ad(String line)
	{
		return LivingSpeech.heard(line).toLowerCase(Locale.ROOT);
	}

	private void dropped(OnPlayerItemDrop event)
	{
		final Scene scene = event.getPlayer() == null ? null : _playing.get(event.getPlayer().getObjectId());
		if (scene != null)
		{
			scene.playerDropped(event.getItem());
		}
	}

	private void levelled(OnPlayerLevelChanged event)
	{
		final Player player = event.getPlayer();
		if ((event.getNewLevel() <= event.getOldLevel()) || !isHuman(player))
		{
			return;
		}
		near(player).limit(Rnd.get(1, 2)).forEach(bot -> ThreadPool.schedule(() ->
		{
			bot.broadcastPacket(new CreatureSay(bot, ChatType.GENERAL, bot.getName(), _lines.pick("grats")));
			if (!bot.isMoving())
			{
				bot.broadcastPacket(new SocialAction(bot.getObjectId(), APPLAUD));
			}
		}, Rnd.get(1500, 6000)));
	}

	private void died(OnCreatureDeath event)
	{
		if ((event.getAttacker() == null) || !isHuman(event.getAttacker().asPlayer()) || !PhantomManager.getInstance().isLivingPopulation(event.getTarget().asPlayer()))
		{
			return;
		}
		try
		{
			_loot.spill(event.getTarget().asPlayer(), event.getAttacker().asPlayer());
		}
		catch (SQLException e)
		{
			_log.log(Level.WARNING, "street-life: could not drop the loot: " + e.getMessage(), e);
		}
	}

	/** What a bot does because the talk came to it: "покажи где гк" and it walks there with the player. */
	private class Errands implements Talk.Deeds
	{
		@Override
		public boolean can(String deed, People.Pair pair)
		{
			final Scene scene = _playing.get(pair.player.getObjectId());
			if ((scene != null) || deed.equals("walking")) // "веди" once more, when they are already on the way
			{
				return (scene != null) && deed.equals("walking") && (scene.bot == pair.bot);
			}
			if ((pair.bot != null) && isWithPlayers(pair.bot))
			{
				return false;
			}
			if (deed.equals("party"))
			{
				return pair.canGo() && !LivingTrades.staged(pair.bot == null ? 0 : pair.bot.getObjectId());
			}
			if (deed.equals("offer")) // "го в пати?", said only when it can come true
			{
				return can("party", pair) && !pair.player.isInParty() && (FakePlayerChatManager.livingPartyRefusal(pair.player, pair.fact("me")) == null);
			}
			if (!isReachable(pair.bot, pair.player))
			{
				return false;
			}
			if (deed.startsWith(GESTURE))
			{
				return !pair.bot.isInCombat() && !pair.bot.isSitting() && !pair.bot.isCastingNow();
			}
			switch (deed)
			{
				case "buff":
					return !pair.player.isDead() && !Kindness.buffsFor(pair.bot, pair.player).isEmpty();
				case "heal":
					return !pair.player.isDead() && (Kindness.healOf(pair.bot) != null);
				case "res":
					return pair.player.isDead() && Kindness.raises(pair.bot, pair.player);
				case "come":
					return true;
				case "defend":
					return !pair.player.isDead() && !pair.player.isInsideZone(ZoneId.PEACE) && !PhantomManager.isLivingUnderAttack(pair.bot);
				case "friend":
					return !pair.player.getFriendList().contains(pair.bot.getObjectId()) && !pair.player.isProcessingRequest() && !pair.bot.isProcessingRequest();
				case "yield":
					return pair.bot.isInCombat();
				case "gift":
					return !pair.player.isDead() && !pair.bot.isInCombat() && !_past.isLately(pair.player, "gave", GIFT_PAUSE_MS);
				default:
					return pair.npc(deed.substring(deed.indexOf(':') + 1)) != null;
			}
		}

		@Override
		public void run(String deed, People.Pair pair)
		{
			if (deed.startsWith(GESTURE))
			{
				Crowd.show(pair.bot, Integer.parseInt(deed.substring(GESTURE.length())));
				return;
			}
			switch (deed)
			{
				case "walking":
					break;
				case "party":
					if ((pair.bot != null) && pair.bot.isInParty() && ((pair.player.getParty() == null) || pair.player.getParty().isLeader(pair.player)))
					{
						LivingPopulationManager.getInstance().leaveBotParty(pair.bot); // it goes from its own party to the player's, which the answer's tag makes the server form
					}
					break;
				case "yield":
					pair.bot.abortAttack();
					pair.bot.setTarget(null);
					break;
				case "buff":
					start(deed, pair, Kindness::buffAsked);
					break;
				case "come":
					start(deed, pair, Kindness::come);
					break;
				case "defend":
					start(deed, pair, Kindness::defend);
					break;
				case "friend":
					ThreadPool.schedule(() -> // the window opens after the words
					{
						pair.bot.onTransactionRequest(pair.player);
						pair.player.sendPacket(new FriendAddRequest(pair.bot.getName()));
					}, 5000);
					break;
				case "heal":
					start(deed, pair, Kindness::heal);
					break;
				case "res":
					start(deed, pair, Kindness::rescue);
					break;
				case "gift":
					start(deed, pair, Kindness::gift);
					break;
				default:
					final Npc goal = pair.npc(deed.substring(deed.indexOf(':') + 1));
					start(deed, pair, scene -> Kindness.guide(scene, goal));
			}
		}

		private void start(String deed, People.Pair pair, Consumer<Scene> plot)
		{
			start(deed, pair, plot, FIGHT_SECONDS);
		}

		/** Kills its mob first. */
		private void start(String deed, People.Pair pair, Consumer<Scene> plot, int seconds)
		{
			if (!PhantomManager.isLivingUnderAttack(pair.bot))
			{
				play(deed, false, pair.bot, pair.player, plot);
			}
			else if (seconds > 0)
			{
				ThreadPool.schedule(() -> start(deed, pair, plot, seconds - 1), 1000);
			}
		}
	}

	/** Says what the errands would do and does nothing, for checks of the words. */
	private class Rehearsal extends Errands
	{
		@Override
		public void run(String deed, People.Pair pair)
		{
		}
	}

	/** {@code .scene sell rogue}: a scene at once with the nearest bot. */
	private class SceneCommand implements IVoicedCommandHandler
	{
		private volatile Talk _rehearsal;
		private volatile boolean _isReading;
		private Player _partner;

		@Override
		public boolean onCommand(String command, Player player, String params)
		{
			if (!player.isGM() && !_config.getBoolean("SceneCommandForAll", false))
			{
				return false;
			}
			if ((params != null) && params.startsWith("talk"))
			{
				rehearse(player, params.substring(4).trim());
				return true;
			}
			final String[] words = (params == null ? "" : params).trim().toUpperCase(Locale.ROOT).split(" +");
			final boolean rogue = (words.length > 1) && words[1].equals("ROGUE");
			final Act act = Stream.of(Act.values()).filter(one -> one.name().equals(words[0])).findAny().orElse(null);
			LivingTrades.approach(player); // nobody else whispers an offer meanwhile
			final Player bot = act == null ? null : near(player).filter(one -> (act == Act.RESCUE) || fits(act, one, player, rogue)).sorted(Comparator.comparingDouble(player::calculateDistance2D)).filter(one -> play(act, one, player, rogue)).findFirst().orElse(null);
			player.sendMessage(act == null ? "Usage: .scene " + List.of(Act.values()) + " [rogue]" : bot != null ? bot.getName() + " is coming." : _playing.containsKey(player.getObjectId()) ? "Another scene with you is still going on, try again soon." : "No bot near can play this now.");
			return true;
		}

		/** "{@code talk read}" reads the words anew, "{@code talk new}" takes the next bot around, "{@code talk <line>}" shows what that bot would say. */
		private void rehearse(Player player, String line)
		{
			if (_rehearsal == null)
			{
				_rehearsal = new Talk(_talk, new Rehearsal());
			}
			if (line.equals("read") && !_isReading)
			{
				_isReading = true;
				Thread.ofVirtual().start(() -> read(player));
			}
			else if (line.equals("new"))
			{
				final List<Player> bots = Aloud.around(player, REVENGE);
				_partner = bots.isEmpty() ? null : bots.get(Rnd.get(bots.size()));
				_rehearsal.forget();
			}
			else if (_partner != null)
			{
				final People.Pair pair = People.pair(_partner.getName(), player);
				player.sendMessage(_rehearsal.about(line) + " " + _rehearsal.answer(pair, line).replace('\n', ' '));
			}
		}

		private void read(Player player)
		{
			try
			{
				final Talk talk = new Talk(Path.of("modules/street-life/data/talk.txt"), Path.of("modules/street-life/data/examples.txt"), new Rehearsal());
				while (!talk.isReady())
				{
					Thread.sleep(500);
				}
				_rehearsal = talk;
				player.sendMessage("The words are read.");
			}
			catch (IOException | InterruptedException e)
			{
				player.sendMessage(e.getMessage());
			}
			finally
			{
				_isReading = false;
			}
		}

		@Override
		public String[] getCommandList()
		{
			return new String[]
			{
				"scene"
			};
		}
	}
}
