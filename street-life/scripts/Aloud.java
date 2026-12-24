package modules.streetlife;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.regex.Pattern;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.livingpop.LivingPopulationManager;
import org.l2jmobius.gameserver.livingpop.LivingSpeech;
import org.l2jmobius.gameserver.livingpop.LivingTrades;
import org.l2jmobius.gameserver.livingpop.LivingVoice.Mood;
import org.l2jmobius.gameserver.managers.FakePlayerChatManager;
import org.l2jmobius.gameserver.managers.PhantomManager;
import org.l2jmobius.gameserver.model.actor.Player;
import org.l2jmobius.gameserver.model.zone.ZoneId;
import org.l2jmobius.gameserver.network.enums.ChatType;
import org.l2jmobius.gameserver.network.serverpackets.CreatureSay;
import org.l2jmobius.gameserver.network.serverpackets.SocialAction;
import org.l2jmobius.gameserver.network.serverpackets.StopRotation;

/** Talk with the bots that stand near: they answer what is said out loud, and greet a player they know. */
final class Aloud
{
	private static final int EARSHOT = 400;
	private static final int LONG_TALK = 300;
	private static final int HEARD_AT = 1200;
	private static final int CALLED_FROM = 6000;
	private static final int GREETING = 2;
	private static final long TALK_MS = 60_000L;
	private static final long ANSWER_PAUSE_MS = 4_000L;
	private static final long REST_MS = 5 * 60_000L;
	private static final long HELLO_PAUSE_MS = 4 * 60_000L;
	private static final long HELLO_AGAIN_MS = 3 * 3600_000L;

	/** Said to everybody: whoever answered last lets the others speak. */
	private static final Pattern TO_ALL = Pattern.compile("(?<!\\p{L})(?:народ|всем|ребят\\p{L}*|люди|пацаны|(?:кто|хто)[ -]?(?:нибудь|нить|то|может)|narod|vsem|rebyat\\p{L}*|lyudi|pacany|kto[ -]?(?:nibud|nit|to|mozhet))(?!\\p{L})");
	private static final int NEXT_TO = 150;
	private static final long WAIT_MS = 14_000L;
	private static final long WALK_MS = 60_000L;
	/** Until when a bot waits for the next line. */
	private static final Map<Integer, Long> _stayUntil = new ConcurrentHashMap<>();

	private final Talk _talk;
	/** Who answered each player last, and until when they go on talking. */
	private final Map<Integer, Integer> _partner = new ConcurrentHashMap<>();
	private final Map<Integer, Long> _partnerUntil = new ConcurrentHashMap<>();
	private final Map<Integer, String> _unread = new ConcurrentHashMap<>();
	private final Map<Integer, Long> _nextAnswer = new ConcurrentHashMap<>();
	private final Map<Integer, Long> _nextHello = new ConcurrentHashMap<>();
	private final Map<Integer, Long> _nextHelloBy = new ConcurrentHashMap<>();
	private final Map<String, Long> _nextHelloOf = new ConcurrentHashMap<>();

	Aloud(Talk talk)
	{
		_talk = talk;
	}

	/** Live bots within this distance, the nearest first. */
	static List<Player> around(Player player, int distance)
	{
		return PhantomManager.getInstance().livingPopulationPhantoms().values().stream().filter(bot -> (bot.calculateDistance2D(player) < distance) && (bot.getInstanceId() == player.getInstanceId()) && !bot.isDead() && !bot.isInStoreMode()).sorted(Comparator.comparingDouble(player::calculateDistance2D)).toList();
	}

	/** Collects what a player says in one breath, so a flood of lines gets one answer. */
	void heard(Player player, String text)
	{
		if (_unread.merge(player.getObjectId(), text, (before, more) -> before.length() > LONG_TALK ? before : before + ". " + more).equals(text))
		{
			ThreadPool.schedule(() -> read(player, _unread.remove(player.getObjectId())), Math.max(1000, _nextAnswer.getOrDefault(player.getObjectId(), 0L) - System.currentTimeMillis()));
		}
	}

	/** The bot that was named, targeted or just talked with answers. Otherwise the nearest one does, when it has something to say. */
	private void read(Player player, String text)
	{
		_nextAnswer.put(player.getObjectId(), StreetLifeModule.in(ANSWER_PAUSE_MS));
		final List<Player> hear = around(player, HEARD_AT);
		final List<Player> close = around(player, EARSHOT);
		final List<Player> around = close.isEmpty() ? hear : close; // a hunting ground is not as crowded as a town
		final String line = text.toLowerCase(Locale.ROOT);
		final int before = _partner.getOrDefault(player.getObjectId(), 0);
		final int last = StreetLifeModule.isTime(_partnerUntil, player.getObjectId()) || TO_ALL.matcher(line).find() ? 0 : before;
		final Predicate<People.Pair> helps = _talk.whoHelps(text);
		final Predicate<Player> canHelp = bot -> helps.test(People.pair(bot.getName(), player));
		final Optional<Player> partner = hear.stream().filter(bot -> bot.getObjectId() == last).findFirst();
		final Player meant = hear.stream().filter(bot -> line.contains(bot.getName().toLowerCase(Locale.ROOT))).findFirst() //
			.or(() -> hear.stream().filter(bot -> bot == player.getTarget()).findFirst()) //
			.or(() -> hear.stream().filter(bot -> player.isDead() && LivingTrades.staged(bot.getObjectId())).findFirst()) // on its way to raise the player
			.or(() -> partner.filter(canHelp)) //
			.or(() -> hear.stream().filter(canHelp).findFirst()) // "бафните кто нибудь"
			.or(() -> partner).orElse(null);
		if (meant != null)
		{
			answer(meant, player, text);
		}
		else if (hear.isEmpty() && !player.isInsideZone(ZoneId.PEACE)) // nobody is near: whoever hunts closest comes and answers then
		{
			answerOnceNear(player, text, false, 15);
		}
		else if (_talk.isAboutSomething(text, false))
		{
			if (_talk.isHello(text))
			{
				around.stream().limit(Rnd.get(1, 3)).forEach(bot -> answer(bot, player, text));
				return;
			}
			around.stream().filter(bot -> bot.getObjectId() != before).findFirst().or(() -> around.stream().findFirst()).ifPresent(bot -> answer(bot, player, text));
		}
	}

	/** A phantom without a life of its own (an Olympiad hero in town) hears no whispers from the server, so it answers here. */
	void whispered(Player bot, Player player, String text)
	{
		final String line = _talk.answer(People.pair(bot.getName(), player), text).replace(LivingSpeech.PARTY_YES, "").trim();
		if (!line.isEmpty())
		{
			ThreadPool.schedule(() -> player.sendPacket(new CreatureSay(bot, ChatType.WHISPER, bot.getName(), line)), typing(line));
		}
	}

	private static long typing(String line)
	{
		return Rnd.get(1200, 2500) + (line.length() * 60L);
	}

	private void answer(Player bot, Player player, String text)
	{
		_partner.put(player.getObjectId(), bot.getObjectId());
		_partnerUntil.put(player.getObjectId(), StreetLifeModule.in(TALK_MS));
		final People.Pair pair = People.pair(bot.getName(), player);
		String line = _talk.answer(pair, text);
		final boolean agreed = line.contains(LivingSpeech.PARTY_YES);
		final String refusal = agreed ? FakePlayerChatManager.livingPartyRefusal(player, bot.getName()) : null;
		if (refusal != null)
		{
			line = refusal;
		}
		say(bot, player, line.replace(LivingSpeech.PARTY_YES, "").trim(), _talk.isHello(text), () ->
		{
			if (agreed && (refusal == null))
			{
				FakePlayerChatManager.livingPartyYes(player, bot.getName(), false);
			}
			else
			{
				stay(bot, player);
			}
		}, () -> answerOnceNear(player, text, player.isInsideZone(ZoneId.PEACE), 15));
	}

	/** Somebody who knows the player says hello when they meet again. */
	void greet(Player player)
	{
		if (!StreetLifeModule.isTime(_nextHello, player.getObjectId()))
		{
			return;
		}
		for (Player bot : around(player, EARSHOT))
		{
			final People.Pair pair = People.pair(bot.getName(), player);
			final String after = pair.key() + pair.deed(); // something happened between them since: worth a new hello
			if (((pair.mood() == Mood.NEUTRAL) || (pair.mood() == Mood.FRIENDLY) || pair.isRested(REST_MS)) && !bot.isInCombat() && !_talk.hasTalked(pair, REST_MS) && StreetLifeModule.isTime(_nextHelloOf, after) && StreetLifeModule.isTime(_nextHelloBy, bot.getObjectId()))
			{
				_nextHello.put(player.getObjectId(), StreetLifeModule.in(HELLO_PAUSE_MS));
				_nextHelloBy.put(bot.getObjectId(), StreetLifeModule.in(TALK_MS));
				_nextHelloOf.put(after, StreetLifeModule.in(HELLO_AGAIN_MS));
				speakFirst(bot, player, "?seen");
				return;
			}
		}
	}

	/** Starts a talk; the player's next lines are for this bot. */
	void speakFirst(Player bot, Player player, String topic)
	{
		_partner.put(player.getObjectId(), bot.getObjectId());
		_partnerUntil.put(player.getObjectId(), StreetLifeModule.in(TALK_MS));
		say(bot, player, _talk.opens(People.pair(bot.getName(), player), topic), true, () -> stay(bot, player), () ->
		{
		});
	}

	/** Turns to the player, waits as long as typing takes, and says it; "gone" runs when the bot has died or left meanwhile. */
	private static void say(Player bot, Player player, String line, boolean waves, Runnable then, Runnable gone)
	{
		if (line.isEmpty())
		{
			return;
		}
		ThreadPool.schedule(() ->
		{
			if (bot.isDead() || !PhantomManager.getInstance().isPhantom(bot) || (bot.calculateDistance2D(player) > (HEARD_AT + EARSHOT)))
			{
				gone.run();
				return;
			}
			final boolean stands = !bot.isMoving() && !bot.isInCombat() && !bot.isSitting() && !bot.isCastingNow();
			if (stands)
			{
				bot.setHeading(bot.calculateHeadingTo(player));
				bot.broadcastPacket(new StopRotation(bot.getObjectId(), bot.getHeading(), 0));
			}
			bot.broadcastPacket(new CreatureSay(bot, ChatType.GENERAL, bot.getName(), line));
			final int gesture = waves ? GREETING : Crowd.gestureOf(line);
			if (stands && (gesture > 0))
			{
				bot.broadcastPacket(new SocialAction(bot.getObjectId(), gesture));
			}
			then.run();
		}, typing(line));
	}

	/** Nobody walks off in the middle of a talk: the bot comes closer and waits a little for the next line. */
	private static void stay(Player bot, Player player)
	{
		if (bot.isInCombat() || LivingTrades.staged(bot.getObjectId()) || StreetLifeModule.isWithPlayers(bot) || !LivingPopulationManager.getInstance().holdForWar(bot))
		{
			return;
		}
		PhantomManager.getInstance().setLivingIdle(bot, true);
		if (bot.calculateDistance2D(player) > EARSHOT)
		{
			PhantomManager.getInstance().livingMoveTo(bot, player.getX() + Rnd.get(-NEXT_TO, NEXT_TO), player.getY() + Rnd.get(-NEXT_TO, NEXT_TO), player.getZ());
		}
		release(bot, WAIT_MS);
	}

	/** The nearest free bot comes to hunt near a player who is alone on a hunting ground. */
	static Optional<Player> call(Player player)
	{
		final Optional<Player> guest = around(player, CALLED_FROM).stream().filter(bot -> !bot.isInParty() && !bot.isInCombat() && !bot.isSitting() && !bot.isInsideZone(ZoneId.PEACE) && !LivingTrades.staged(bot.getObjectId())).filter(bot -> LivingPopulationManager.getInstance().holdForWar(bot)).findFirst();
		guest.ifPresent(bot ->
		{
			PhantomManager.getInstance().setLivingIdle(bot, true);
			PhantomManager.getInstance().livingMoveTo(bot, player.getX() + Rnd.get(-EARSHOT, EARSHOT), player.getY() + Rnd.get(-EARSHOT, EARSHOT), player.getZ());
			release(bot, WALK_MS);
		});
		return guest;
	}

	/** Calls somebody, if nobody is free yet then a little later, and the first one near enough answers. */
	private void answerOnceNear(Player player, String text, boolean called, int tries)
	{
		final boolean comes = called || call(player).isPresent();
		ThreadPool.schedule(() ->
		{
			final Optional<Player> near = around(player, HEARD_AT).stream().findFirst();
			if (near.isPresent())
			{
				answer(near.get(), player, text);
			}
			else if (tries > 0)
			{
				answerOnceNear(player, text, comes, tries - 1);
			}
		}, 3000);
	}

	/** Whether this bot has spoken with the player lately: no "прив, спот свободен?" then. */
	boolean hasTalked(Player bot, Player player)
	{
		return _talk.hasTalked(People.pair(bot.getName(), player), REST_MS);
	}

	/** Whether somebody is in the middle of a talk with the player. */
	boolean isTalking(Player player)
	{
		return !StreetLifeModule.isTime(_partnerUntil, player.getObjectId());
	}

	/** Lets the bot go back to its own life after this time. */
	private static void release(Player bot, long after)
	{
		final long until = StreetLifeModule.in(after);
		_stayUntil.put(bot.getObjectId(), until);
		ThreadPool.schedule(() ->
		{
			if (_stayUntil.remove(bot.getObjectId(), until) && !LivingTrades.staged(bot.getObjectId()))
			{
				LivingPopulationManager.getInstance().releaseWar(bot);
			}
		}, after);
	}
}
