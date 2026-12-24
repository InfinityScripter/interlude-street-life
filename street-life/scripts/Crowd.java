package modules.streetlife;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.l2jmobius.commons.threads.ThreadPool;
import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.data.sql.CharInfoTable;
import org.l2jmobius.gameserver.livingpop.LivingPopulationManager;
import org.l2jmobius.gameserver.managers.PhantomManager;
import org.l2jmobius.gameserver.model.World;
import org.l2jmobius.gameserver.model.actor.Player;
import org.l2jmobius.gameserver.model.actor.holders.npc.AggroInfo;
import org.l2jmobius.gameserver.model.actor.instance.Monster;
import org.l2jmobius.gameserver.model.skill.Skill;
import org.l2jmobius.gameserver.model.zone.ZoneId;
import org.l2jmobius.gameserver.network.enums.ChatType;
import org.l2jmobius.gameserver.network.serverpackets.CreatureSay;
import org.l2jmobius.gameserver.network.serverpackets.SocialAction;
import org.l2jmobius.gameserver.network.serverpackets.StopRotation;

/** Small things bots do with each other while a player is near to see them: a buff for a stranger, a dance, a laugh. */
final class Crowd
{
	private static final int COMPANY = 300;
	private static final int EARSHOT = 900;
	private static final int DANCE = 12;
	private static final long TURN_MS = 5 * 60_000L;
	private static final long CLAIM_MS = 20_000L;
	private static final long WARN_MS = 45 * 60_000L;
	private static final long GUEST_MS = 3 * 60_000L;
	private static final long NEWCOMER_MS = 40_000L;
	private static final int GROUND = 3500;
	private static final int HUNTERS_ENOUGH = 5;
	private static final int OUT_OF_SIGHT = 1800;
	private static final int NEWCOMER_WITHIN = 2800;
	private static final int YES = 6;
	private static final int NO = 5;
	private static final int LAUGH = 10;
	/** Yes, no, laugh, applaud, dance, thinking, unaware, waiting. */
	private static final int[] GESTURES =
	{
		YES,
		NO,
		LAUGH,
		11,
		12,
		9,
		4,
		8
	};

	private final Lines _lines;
	private final Aloud _aloud;
	private final Loot _loot;
	private final Map<Integer, Long> _nextTurn = new ConcurrentHashMap<>();
	private final Map<Integer, Long> _nextWord = new ConcurrentHashMap<>();
	private final Map<Integer, Long> _nextClaim = new ConcurrentHashMap<>();
	private final Map<Integer, Long> _nextWarn = new ConcurrentHashMap<>();
	private final Map<Integer, Long> _nextGuest = new ConcurrentHashMap<>();
	private final Map<Integer, Long> _nextNewcomer = new ConcurrentHashMap<>();
	private final Map<String, Integer> _claims = new ConcurrentHashMap<>();
	private final Set<String> _met = ConcurrentHashMap.newKeySet();

	Crowd(Lines lines, Aloud aloud, Loot loot)
	{
		_loot = loot;
		_aloud = aloud;
		_lines = lines;
	}

	void live(Player player)
	{
		if (!player.isInsideZone(ZoneId.PEACE))
		{
			hunt(player);
			return;
		}
		final List<Player> idle = StreetLifeModule.near(player).filter(bot -> !bot.isMoving() && !bot.isSitting() && !bot.isCastingNow() && !bot.isInCombat() && StreetLifeModule.isTime(_nextTurn, bot.getObjectId())).toList();
		if (idle.isEmpty())
		{
			return;
		}
		final Player bot = idle.get(Rnd.get(idle.size()));
		_nextTurn.put(bot.getObjectId(), StreetLifeModule.in(TURN_MS));
		final List<Player> company = StreetLifeModule.near(player).filter(mate -> (mate != bot) && !mate.isInCombat() && (mate.calculateDistance2D(bot) < COMPANY)).limit(3).toList();
		final Loot.Thing stolen = _loot.lostByOthers(player);
		final String victim = stolen == null ? null : CharInfoTable.getInstance().getNameById(stolen.victimId);
		if ((victim != null) && (stolen.thiefId != bot.getObjectId()) && StreetLifeModule.isTime(_nextWarn, player.getObjectId()))
		{
			_nextWarn.put(player.getObjectId(), StreetLifeModule.in(WARN_MS));
			say(bot, _lines.pick("crowd.warn", "name", stolen.thief, "victim", victim));
			return;
		}
		final Player asks = company.stream().filter(mate -> !Kindness.buffsFor(bot, mate).isEmpty() && StreetLifeModule.isTime(_nextTurn, mate.getObjectId())).findFirst().orElse(null);
		if (asks != null)
		{
			_nextTurn.put(asks.getObjectId(), StreetLifeModule.in(TURN_MS));
			say(asks, "crowd.ask", 0);
			say(bot, "crowd.buff", 3000);
			final Skill buff = Kindness.buffsFor(bot, asks).get(0);
			ThreadPool.schedule(() ->
			{
				bot.setTarget(asks);
				bot.doCast(buff);
			}, 4500);
			say(asks, "crowd.thanks", 9000);
			return;
		}
		if (!company.isEmpty() && (Rnd.get(2) == 0))
		{
			talk(bot, company.get(0), "crowd.chat");
			return;
		}
		final List<Player> dancers = company.stream().filter(mate -> !mate.isMoving() && !mate.isSitting()).toList();
		if (!dancers.isEmpty() && (Rnd.get(3) == 0))
		{
			say(bot, "crowd.dance", 0);
			gesture(bot, DANCE, 1500);
			dancers.forEach(mate -> gesture(mate, DANCE, Rnd.get(3000, 6000)));
			return;
		}
		gesture(bot, GESTURES[Rnd.get(GESTURES.length)], 0);
	}

	/** A player and a bot beat the same mob: whoever came second hears about it, or is sorry. */
	void share(Player player, Past past)
	{
		if (!player.isInCombat() || !(player.getTarget() instanceof Monster) || !StreetLifeModule.isTime(_nextClaim, player.getObjectId()))
		{
			return;
		}
		final Monster mob = (Monster) player.getTarget();
		final Player bot = Aloud.around(player, EARSHOT).stream().filter(one -> one.isInCombat() && (one.getTarget() == mob) && ((one.getParty() == null) || (one.getParty() != player.getParty()))).findFirst().orElse(null);
		if (bot == null)
		{
			return;
		}
		_nextClaim.put(player.getObjectId(), StreetLifeModule.in(CLAIM_MS));
		if (damage(mob, bot) < damage(mob, player))
		{
			say(bot, "hunt.yours", 800);
			bot.abortAttack();
			bot.setTarget(null);
			return;
		}
		final int times = _claims.merge(player.getObjectId() + ":" + bot.getObjectId(), 1, Integer::sum);
		say(bot, times < 3 ? "hunt.mine" : "hunt.angry", 800);
		if (times == 3)
		{
			past.add(bot, player, "stole", "");
		}
	}

	private static long damage(Monster mob, Player by)
	{
		final AggroInfo info = mob.getAggroList().get(by);
		return info == null ? 0 : info.getDamage();
	}

	/** Somebody who hunts near by says a word about the fight, or about the player's manners. */
	private void hunt(Player player)
	{
		if (StreetLifeModule.isTime(_nextNewcomer, player.getObjectId()) && (Aloud.around(player, GROUND).size() < HUNTERS_ENOUGH))
		{
			_nextNewcomer.put(player.getObjectId(), StreetLifeModule.in(NEWCOMER_MS));
			final List<Monster> mobs = World.getInstance().getVisibleObjectsInRange(player, Monster.class, NEWCOMER_WITHIN, mob -> mob.calculateDistance2D(player) > OUT_OF_SIGHT);
			if (!mobs.isEmpty())
			{
				LivingPopulationManager.getInstance().bringHunter(player, mobs.get(Rnd.get(mobs.size())).getLocation());
			}
		}
		final List<Player> hunters = Aloud.around(player, EARSHOT);
		if (hunters.isEmpty() && StreetLifeModule.isTime(_nextGuest, player.getObjectId()))
		{
			_nextGuest.put(player.getObjectId(), StreetLifeModule.in(GUEST_MS));
			Aloud.call(player);
		}
		if (hunters.isEmpty() || _aloud.isTalking(player) || !StreetLifeModule.isTime(_nextWord, player.getObjectId()))
		{
			return;
		}
		_nextWord.put(player.getObjectId(), StreetLifeModule.in(Rnd.get(60_000, 150_000)));
		final Player bot = hunters.get(Rnd.get(hunters.size()));
		if (_met.add(player.getObjectId() + ":" + bot.getObjectId()) && !_aloud.hasTalked(bot, player) && !(bot.isInParty() && (bot.getParty() == player.getParty())))
		{
			_aloud.speakFirst(bot, player, "?hunt");
			return;
		}
		final Player mate = hunters.stream().filter(one -> (one != bot) && (one.calculateDistance2D(bot) < COMPANY) && StreetLifeModule.isTime(_nextTurn, one.getObjectId())).findFirst().orElse(null);
		if ((mate != null) && (Rnd.get(2) == 0))
		{
			talk(bot, mate, bot.isInParty() && (bot.getParty() == mate.getParty()) ? "hunt.mates" : "hunt.chat");
			return;
		}
		final String moment = bot.getCurrentHpPercent() < 45 ? "hunt.hp" : bot.getCurrentMpPercent() < 25 ? "hunt.mp" : bot.isInCombat() ? "hunt.fight" : null;
		if (moment != null)
		{
			say(bot, moment, 0);
		}
	}

	/** A few words between two bots, line by line. */
	private void talk(Player one, Player other, String moment)
	{
		_nextTurn.put(other.getObjectId(), StreetLifeModule.in(TURN_MS));
		long at = 0;
		Player speaker = one;
		for (String line : _lines.pick(moment).split(" / "))
		{
			final Player says = speaker;
			at += 2000 + Rnd.get(2500) + (line.length() * 60L);
			ThreadPool.schedule(() ->
			{
				says.setHeading(says.calculateHeadingTo(says == one ? other : one));
				says.broadcastPacket(new StopRotation(says.getObjectId(), says.getHeading(), 0));
				say(says, line);
			}, at);
			final int gesture = gestureOf(line);
			if (gesture > 0)
			{
				gesture(says, gesture, at + 700);
			}
			speaker = speaker == one ? other : one;
		}
	}

	/** What goes with these words, or 0. */
	static int gestureOf(String line)
	{
		final Lines.Answer answer = Lines.read(line);
		return line.contains("))") || line.contains("ахах") ? LAUGH : line.contains("?") ? 0 : answer == Lines.Answer.YES ? YES : answer == Lines.Answer.NO ? NO : 0;
	}

	private void say(Player bot, String moment, long delay)
	{
		ThreadPool.schedule(() -> say(bot, _lines.pick(moment)), delay);
	}

	private static void say(Player bot, String line)
	{
		if (PhantomManager.getInstance().isPhantom(bot)) // still in the world
		{
			bot.broadcastPacket(new CreatureSay(bot, ChatType.GENERAL, bot.getName(), line));
		}
	}

	/** Does what a player asked for after the words are typed. @param action a gesture, or 0 to sit down for a while */
	static void show(Player bot, int action)
	{
		ThreadPool.schedule(() ->
		{
			if (bot.isInCombat())
			{
				return;
			}
			bot.stopMove(null);
			if (action > 0)
			{
				bot.broadcastPacket(new SocialAction(bot.getObjectId(), action));
			}
			else
			{
				bot.sitDown();
			}
		}, 4500);
		ThreadPool.schedule(() ->
		{
			if (bot.isSitting())
			{
				bot.standUp();
			}
		}, 16_000);
	}

	private static void gesture(Player bot, int action, long delay)
	{
		ThreadPool.schedule(() ->
		{
			if (!bot.isMoving() && !bot.isInCombat())
			{
				bot.broadcastPacket(new SocialAction(bot.getObjectId(), action));
			}
		}, delay);
	}
}
