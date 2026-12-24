package modules.streetlife;

import static modules.streetlife.Lines.price;

import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.ai.Intention;
import org.l2jmobius.gameserver.data.xml.SkillData;
import org.l2jmobius.gameserver.managers.PhantomBuffs;
import org.l2jmobius.gameserver.managers.PhantomManager;
import org.l2jmobius.gameserver.model.World;
import org.l2jmobius.gameserver.model.actor.Npc;
import org.l2jmobius.gameserver.model.actor.Player;
import org.l2jmobius.gameserver.model.actor.instance.Monster;
import org.l2jmobius.gameserver.model.actor.instance.Teleporter;
import org.l2jmobius.gameserver.model.skill.Skill;
import org.l2jmobius.gameserver.network.holders.TradeItem;

/** What decent people do on the way: resurrect, buff, ask for a coin or the way, warn about a cheat. */
final class Kindness
{
	private static final int RESURRECTION = 1016;
	/** Scroll of Resurrection */
	private static final int SCROLL = 737;
	private static final int SCROLL_SKILL = 2014;
	private static final int[] HEALS =
	{
		1217, // Greater Heal
		1015, // Battle Heal
		1011 // Heal
	};
	private static final int BOW = 7;
	/** "пошли покажу", "за мной", "иди сюда" */
	private static final Pattern LEADS = Pattern.compile("za mnoy|pokazhu|provozhu|provedu|dovedu|poshli|poydem|poidem|pashli|idem|idi suda|syuda|\\bgo\\b|follow");
	private static final int BEHIND = 500;
	private static final int CAUGHT_UP = 200;
	private static final long PATIENCE_MS = 40_000L;
	private static final long GUIDE_MS = 4 * 60_000L;

	private Kindness()
	{
	}

	static boolean canResurrect(Player bot)
	{
		return ready(bot, bot.getKnownSkill(RESURRECTION));
	}

	private static boolean ready(Player bot, Skill skill)
	{
		return (skill != null) && !bot.isSkillDisabled(skill) && (bot.getCurrentMp() >= skill.getMpConsume()) && PhantomBuffs.canAffordReagent(bot, skill);
	}

	/** @return whether the bot has the spell, or is kind enough to spend a scroll on this player */
	static boolean raises(Player bot, Player player)
	{
		final People.Pair pair = People.pair(bot.getName(), player);
		return canResurrect(bot) || ((pair != null) && pair.traits().contains("scroll"));
	}

	static void rescue(Scene s)
	{
		if (!raises(s.bot, s.player))
		{
			s.sayAloud("rescue.pity");
			return;
		}
		s.sayAloud("rescue.come");
		for (int i = 0; (i < 3) && s.comeTo(200) && s.player.isDead(); i++)
		{
			if (canResurrect(s.bot))
			{
				cast(s, s.bot.getKnownSkill(RESURRECTION));
			}
			else
			{
				s.prop(SCROLL, 0);
				cast(s, SkillData.getInstance().getSkill(SCROLL_SKILL, 1));
			}
			if (s.await(s.player.isReviveRequested() ? 20 : 1, () -> !s.player.isDead()))
			{
				s.remember("rescued", "");
				s.sayAloud("rescue.done");
				guard(s);
				return;
			}
			if (!s.player.isReviveRequested() && (i < 2))
			{
				s.sayAloud("rescue.again");
			}
		}
	}

	/** Comes to somebody who cries for help and beats the mobs off. */
	static void defend(Scene s)
	{
		if (s.comeTo(400) && guard(s))
		{
			s.sayAloud("defend.done");
		}
	}

	/** Stays by the player for half a minute, heals and beats off the mobs that fall on them. @return whether it came to a fight */
	private static boolean guard(Scene s)
	{
		boolean fought = false;
		for (int i = 0; (i < 30) && !s.player.isDead() && !s.bot.isDead() && (s.bot.calculateDistance2D(s.player) < BEHIND); i++)
		{
			final Skill heal = s.player.getCurrentHpPercent() < 70 ? healOf(s.bot) : null;
			final Monster mob = World.getInstance().getVisibleObjectsInRange(s.player, Monster.class, BEHIND, one -> !one.isDead() && (one.getTarget() == s.player)).stream().min(Comparator.comparingDouble(s.bot::calculateDistance2D)).orElse(null);
			if ((heal != null) && !s.bot.isCastingNow())
			{
				s.bot.setTarget(s.player);
				s.bot.doCast(heal);
			}
			else if ((heal == null) && (mob != null) && (s.bot.getTarget() != mob))
			{
				fought = true;
				s.bot.setTarget(mob);
				s.bot.getAI().setIntention(Intention.ATTACK, mob);
			}
			Scene.sleep(1000);
		}
		return fought;
	}

	private static void cast(Scene s, Skill skill)
	{
		s.bot.setTarget(s.player);
		s.bot.doCast(skill);
		s.pause(0.5);
		s.await(20, () -> !s.bot.isCastingNow());
	}

	private static Stream<Skill> known(Player bot, Player player)
	{
		final boolean caster = PhantomBuffs.isCaster(player);
		return bot.getAllSkills().stream().filter(skill -> PhantomBuffs.wanted(skill.getId(), caster, PhantomBuffs.Tier.MEMBER));
	}

	static boolean knowsBuffs(Player bot, Player player)
	{
		return known(bot, player).findAny().isPresent();
	}

	/** The buffs the bot can give this player right now. */
	static List<Skill> buffsFor(Player bot, Player player)
	{
		return known(bot, player).filter(skill -> ready(bot, skill) && PhantomBuffs.needsBuff(player, skill, 60)).limit(4).toList();
	}

	static void buff(Scene s)
	{
		s.sayAloud("buff.come");
		buffAsked(s);
	}

	/** The player asked for it, so the bot has already answered. */
	static void buffAsked(Scene s)
	{
		final List<Skill> buffs = buffsFor(s.bot, s.player);
		if (!s.comeTo(200))
		{
			return;
		}
		for (Skill skill : buffs)
		{
			if (ready(s.bot, skill))
			{
				cast(s, skill);
			}
		}
		s.remember("buffed", "");
		s.sayAloud("buff.done");
	}

	static Skill healOf(Player bot)
	{
		return Arrays.stream(HEALS).mapToObj(bot::getKnownSkill).filter(skill -> ready(bot, skill)).findFirst().orElse(null);
	}

	static void heal(Scene s)
	{
		s.pause(2);
		while (s.comeTo(400) && (s.player.getCurrentHpPercent() < 90) && (healOf(s.bot) != null))
		{
			cast(s, healOf(s.bot));
		}
	}

	/** A healer sees somebody losing a fight. */
	static void save(Scene s)
	{
		heal(s);
		s.sayAloud("heal.done");
	}

	static void come(Scene s)
	{
		s.pause(1);
		if (s.comeTo(80))
		{
			s.pause(2);
			s.sayAloud("come.here");
		}
	}

	/** Walks the player to somebody in town and waits when they fall behind. */
	static void guide(Scene s, Npc goal)
	{
		s.pause(2);
		final long until = System.currentTimeMillis() + GUIDE_MS;
		long waitsSince = 0;
		boolean lost = false;
		while (!lost && (s.bot.calculateDistance2D(goal) > 150) && (System.currentTimeMillis() < until))
		{
			if (s.bot.calculateDistance2D(s.player) < (waitsSince == 0 ? BEHIND : CAUGHT_UP))
			{
				waitsSince = 0;
				lost = !s.bot.isMoving() && !walk(s.bot, goal);
			}
			else if (waitsSince == 0)
			{
				waitsSince = System.currentTimeMillis();
				s.bot.stopMove(null);
				s.sayAloud("guide.wait");
			}
			else if ((System.currentTimeMillis() - waitsSince) > PATIENCE_MS)
			{
				s.sayAloud("guide.alone", "name", goal.getName());
				return;
			}
			s.pause(1);
		}
		if (s.bot.calculateDistance2D(goal) > 150)
		{
			s.sayAloud("guide.lost", "name", goal.getName());
			return;
		}
		s.await(15, () -> s.bot.calculateDistance2D(s.player) < 200);
		s.remember("guided", goal.getName());
		s.sayAloud("guide.done", "name", goal.getName());
	}

	/** One stretch towards a far goal: straight on, or a little to the side when a wall is in the way. @return whether there was a way */
	private static boolean walk(Player bot, Npc goal)
	{
		final double distance = bot.calculateDistance2D(goal);
		final double angle = Math.atan2(goal.getY() - bot.getY(), goal.getX() - bot.getX());
		for (double stretch : new double[]
		{
			Math.min(distance - 60, 2000),
			1000,
			500
		})
		{
			for (double turn : new double[]
			{
				0,
				0.5,
				-0.5,
				1.1,
				-1.1
			})
			{
				if (PhantomManager.getInstance().livingMoveTo(bot, bot.getX() + (int) (stretch * Math.cos(angle + turn)), bot.getY() + (int) (stretch * Math.sin(angle + turn)), goal.getZ()))
				{
					return true;
				}
			}
		}
		return false;
	}

	/** A few coins for shots to somebody who asked nicely. */
	static void gift(Scene s)
	{
		s.pause(3);
		if (!s.openTrade())
		{
			return;
		}
		s.putAdena(Goods.round(Rnd.get(1_000, 4_000)));
		if (s.playerConfirms(60) && (s.confirm() != null))
		{
			s.adenaPaid();
			s.remember("gave", "");
			s.say("gift.done");
		}
	}

	/** Asks for some adena; thanks and keeps it for its own shots. */
	static void beg(Scene s)
	{
		final int sum = Goods.round(Rnd.get(2_000, 8_000));
		if (!s.agrees("beg.pitch", "price", price(sum)))
		{
			s.say("beg.refused");
			return;
		}
		if (!s.openTrade() || !s.playerConfirms(60))
		{
			return;
		}
		final List<TradeItem> given = s.confirm();
		if (given == null)
		{
			return;
		}
		if (given.isEmpty())
		{
			s.say("beg.refused");
			return;
		}
		s.gesture(BOW);
		s.remember("begged", "");
		s.say(Rnd.nextBoolean() ? "beg.thanks" : "beg.more");
	}

	static Teleporter gatekeeperNear(Player bot)
	{
		return World.getInstance().getVisibleObjectsInRange(bot, Teleporter.class, 3000).stream().min(Comparator.comparingDouble(bot::calculateDistance2D)).orElse(null);
	}

	/** Asks where the gatekeeper is: thanks for the way, or walks after a player who shows it. */
	static void askWay(Scene s)
	{
		s.comeTo(120);
		final String told = s.asksAloud("way.pitch", Rnd.get(25, 35));
		final Teleporter gatekeeper = gatekeeperNear(s.bot);
		if (told == null)
		{
			s.sayAloud("way.found");
		}
		else if (LEADS.matcher(Lines.latin(told.toLowerCase(Locale.ROOT))).find())
		{
			s.sayAloud("way.follow");
			for (int i = 0; (i < 30) && ((gatekeeper == null) || (s.bot.calculateDistance2D(gatekeeper) > 250)); i++)
			{
				s.comeTo(150);
				s.pause(2);
			}
			final boolean there = (gatekeeper != null) && (s.bot.calculateDistance2D(gatekeeper) <= 250);
			s.remember(there ? "led" : "asked", "");
			s.sayAloud(there ? "way.there" : "way.enough");
			s.gesture(BOW);
			return;
		}
		else if (Lines.read(told) == Lines.Answer.NO)
		{
			s.sayAloud("way.unknown");
		}
		else
		{
			s.remember("asked", "");
			s.sayAloud("way.thanks");
			s.gesture(BOW);
		}
		if (gatekeeper != null)
		{
			PhantomManager.getInstance().livingMoveTo(s.bot, gatekeeper.getX() + 60, gatekeeper.getY(), gatekeeper.getZ());
			s.pause(8);
		}
	}

	static void witness(Scene s, String thief, String place)
	{
		s.say("witness", "name", thief, "place", place);
		s.pause(2);
		s.say("witness.done");
	}
}
