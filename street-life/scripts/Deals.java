package modules.streetlife;

import static modules.streetlife.Lines.price;

import java.util.List;

import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.managers.PhantomManager;
import org.l2jmobius.gameserver.model.actor.Player;
import org.l2jmobius.gameserver.model.item.Weapon;
import org.l2jmobius.gameserver.model.item.instance.Item;
import org.l2jmobius.gameserver.network.holders.TradeItem;

/**
 * Trades a bot offers in town. An honest bot and a cheat ("rogue") start the same way, so the player has to look at what
 * really lies in the window before pressing OK.
 */
final class Deals
{
	/** Up to here a thing is sharpened without a risk, so nobody gets rich on honest bots. */
	private static final int FREE_ENCHANT = 3;

	private Deals()
	{
	}

	/** "Sell you a +7 sword": the cheat shows it, "lags out" and puts a plain one into the second window. */
	static void sell(Scene s, boolean rogue, int budget, Weapon weapon)
	{
		final int enchant = weapon.getCrystalType().getLevel() == 0 ? 0 : rogue ? Rnd.get(4, 8) : Rnd.get(0, 3);
		final Weapon alike = rogue ? Goods.lookAlike(weapon) : null;
		final int worth = Goods.fair(alike == null ? weapon : alike); // what the player really gets from a cheat
		final int asked = Math.max(worth, Math.min(rogue ? Goods.price(weapon.getReferencePrice(), 1.1, 1.6) : Goods.price(weapon.getReferencePrice(), 0.8, 1), budget));
		final int price = s.bargain("sell.pitch", Goods.name(weapon.getName(), enchant), asked, Math.max(worth, Goods.round((int) (asked * (rogue ? 0.7 : 0.85)))), false); // a cheat gives in easily
		if ((price == 0) || !s.openTrade())
		{
			return;
		}
		final Item real = s.prop(weapon.getId(), enchant);
		s.put(real, 1);
		s.say("sell.window");
		if (rogue)
		{
			s.playerConfirms(Rnd.get(6, 12));
			s.closeTrade();
			s.say("sell.lag");
			final Item fake = s.prop(alike == null ? weapon.getId() : alike.getId(), 0);
			if (!s.openTrade())
			{
				return;
			}
			s.put(fake, 1);
			s.say("sell.hurry", "price", price(price));
		}
		final int enough = rogue ? Math.max(worth, price / 2) : price; // a cheat is happy with less
		final String name = weapon.getName();
		final boolean confirmed = s.playerConfirms(90);
		final int paid = s.adenaInWindow();
		if (confirmed && (paid >= enough) && (rogue || (paid == price)))
		{
			final List<TradeItem> given = s.confirm();
			if (given == null)
			{
				return;
			}
			if (rogue)
			{
				s.overcharge(given, worth, name);
				return;
			}
			s.discard(given);
			s.remember("sold", name);
			s.say("sell.done");
			return;
		}
		s.closeTrade();
		if (confirmed)
		{
			s.say("sell.short", "price", price(price));
		}
		else if (rogue)
		{
			s.say("rogue.caught");
		}
		return;
	}

	/** "I'll buy your bow for 5kk": the cheat puts in ten times less. @param asked the price the player named in an ad, or 0 */
	static void buy(Scene s, boolean rogue, Item wanted, int asked)
	{
		final String name = Goods.name(wanted.getName(), wanted.getEnchantLevel());
		final int offered = rogue ? Goods.price(wanted.getReferencePrice(), 0.8, 1.2) : Goods.price(wanted.getReferencePrice(), 0.5, 0.58);
		final int most = Goods.round((int) (offered * (rogue ? 2 : 1.1)));
		final int price = (asked > 0) && (asked <= most) ? s.bargain("buy.asked", name, asked, asked, true) : s.bargain("buy.pitch", name, offered, most, true);
		if ((price == 0) || !s.openTrade())
		{
			return;
		}
		s.putAdena(rogue ? price / 10 : price);
		s.say("buy.window", "item", name);
		if (!s.playerConfirms(40) && s.isTrading() && !s.isInWindow(wanted))
		{
			s.say("buy.nothing", "item", name);
		}
		if (!s.playerConfirms(60))
		{
			if (rogue)
			{
				s.say("rogue.caught");
			}
			return;
		}
		if (!s.isInWindow(wanted))
		{
			s.closeTrade();
			s.say("buy.wrong", "item", name);
			return;
		}
		final List<TradeItem> given = s.confirm();
		if (given == null)
		{
			return;
		}
		s.adenaPaid();
		if (rogue)
		{
			s.steal(given);
			return;
		}
		s.discard(given);
		s.remember("bought", wanted.getName());
		s.say("buy.done");
	}

	/** "Let me enchant it for free": an honest bot gives it back one better, a cheat runs with it. */
	static void enchant(Scene s, boolean rogue)
	{
		final Item weapon = s.player.getActiveWeaponInstance();
		if (!s.agrees("enchant.pitch", "item", weapon.getName()) || !s.openTrade())
		{
			return;
		}
		s.say("enchant.window", "item", weapon.getName());
		if (!s.playerConfirms(90))
		{
			return;
		}
		if (!s.isInWindow(weapon) || (weapon.getEnchantLevel() >= FREE_ENCHANT))
		{
			s.closeTrade();
			s.say("enchant.wrong", "item", weapon.getName());
			return;
		}
		if (rogue)
		{
			final List<TradeItem> given = s.confirm();
			if (given != null)
			{
				s.steal(given);
				s.say("enchant.wait");
			}
			return;
		}
		s.borrows(weapon);
		try
		{
			if (s.confirm() == null)
			{
				return;
			}
			s.say("enchant.wait");
			s.pause(3);
			weapon.setEnchantLevel(weapon.getEnchantLevel() + 1);
			s.say("enchant.back", "plus", String.valueOf(weapon.getEnchantLevel()));
			for (int i = 0; (i < 3) && s.openTrade(); i++)
			{
				s.put(weapon, 1);
				if (s.playerConfirms(40) && (s.confirm() != null))
				{
					s.remember("sharpened", weapon.getName());
					s.say("enchant.done");
					return;
				}
				s.closeTrade();
			}
			return;
		}
		finally
		{
			s.giveBack(weapon); // whatever went wrong, an honest bot never keeps the player's thing
		}
	}

	/** "My trade is broken, drop the money, I'll drop the sword." Only cheats do this. */
	private static final int PILES = 5;

	static void drop(Scene s, int budget)
	{
		final Weapon weapon = Goods.tempting(s.player, budget);
		final String price = price(Math.min(Goods.price(weapon.getReferencePrice(), 0.4, 0.6), budget));
		if (!s.agrees("drop.pitch", "item", Goods.name(weapon.getName(), weapon.getCrystalType().getLevel() == 0 ? 0 : Rnd.get(4, 8)), "price", price))
		{
			return;
		}
		s.closeTrade();
		s.comeTo(80);
		s.say("drop.how", "price", price);
		Item bait = s.waitForDrop(30);
		if (bait == null)
		{
			s.say("drop.wait");
			bait = s.waitForDrop(40);
		}
		if (bait == null)
		{
			s.say("rogue.caught");
			return;
		}
		s.pause(0.5);
		Item pile = bait;
		for (int i = 0; (i < PILES) && (pile != null) && picks(s, pile); i++, pile = s.waitForDrop(5)) // "а еще?": all that is thrown down
		{
			s.pause(0.5);
		}
		if (s.isRobbed())
		{
			s.say("drop.bye");
		}
	}

	private static boolean picks(Scene s, Item bait)
	{
		for (int i = 0; (i < 5) && bait.isSpawned(); i++)
		{
			PhantomManager.getInstance().livingMoveTo(s.bot, bait.getX(), bait.getY(), bait.getZ());
			s.pause(1);
			if (bait.isSpawned() && (s.bot.calculateDistance2D(bait) < 60))
			{
				synchronized (bait) // nobody changes it between the count and the pickup
				{
					final TradeItem taken = new TradeItem(bait, bait.getCount(), 0);
					if (bait.isSpawned())
					{
						s.bot.doPickupItem(bait);
						if (!bait.isSpawned())
						{
							s.steal(List.of(taken));
							return true;
						}
					}
				}
				return false;
			}
		}
		return false;
	}

	/** "I double adena, try with 10k": the first time it really does. Only cheats do this. */
	static void doubled(Scene s, int budget)
	{
		final int small = Goods.round(Math.min(Math.max(1_000, budget / 20), 5_000));
		if (!s.agrees("double.pitch", "price", price(small)) || !s.openTrade())
		{
			return;
		}
		s.say("double.first", "price", price(small));
		if (!s.playerConfirms(60) || (s.adenaInWindow() == 0))
		{
			return;
		}
		final List<TradeItem> first = s.confirm();
		if (first == null)
		{
			return;
		}
		if ((Scene.adena(first) > small) || !paysDouble(s, first)) // more than asked for is too good to give back
		{
			s.steal(first);
			return;
		}
		if (!s.agrees("double.big", "price", price(budget)) || !s.openTrade() || !s.playerConfirms(60) || (s.adenaInWindow() == 0))
		{
			return;
		}
		final List<TradeItem> second = s.confirm();
		if (second != null)
		{
			s.steal(second);
			s.say("double.wait");
		}
	}

	private static boolean paysDouble(Scene s, List<TradeItem> first)
	{
		try
		{
			s.pause(2);
			if (!s.openTrade())
			{
				return false;
			}
			s.putAdena(Scene.adena(first) * 2);
			s.say("double.back");
			if (!s.playerConfirms(60) || (s.confirm() == null))
			{
				return false;
			}
		}
		catch (Scene.Over e)
		{
			return false;
		}
		s.adenaPaid();
		s.discard(first);
		return true;
	}

	static boolean canSell(Player player, int budget)
	{
		return Goods.tempting(player, budget) != null;
	}

	static boolean canBuy(Player player)
	{
		return Goods.bestWeapon(player) != null;
	}

	static boolean canEnchant(Player player)
	{
		final Item weapon = player.getActiveWeaponInstance();
		return (weapon != null) && weapon.isTradeable() && (weapon.getTemplate().getCrystalType().getLevel() > 0) && (weapon.getEnchantLevel() < FREE_ENCHANT);
	}
}
