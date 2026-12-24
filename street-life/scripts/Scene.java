package modules.streetlife;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.function.BooleanSupplier;

import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.geoengine.GeoEngine;
import org.l2jmobius.gameserver.livingpop.LivingPopulationManager;
import org.l2jmobius.gameserver.managers.PhantomManager;
import org.l2jmobius.gameserver.model.Location;
import org.l2jmobius.gameserver.model.World;
import org.l2jmobius.gameserver.model.actor.Player;
import org.l2jmobius.gameserver.model.actor.instance.Monster;
import org.l2jmobius.gameserver.model.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.model.item.instance.Item;
import org.l2jmobius.gameserver.model.itemcontainer.Inventory;
import org.l2jmobius.gameserver.model.itemcontainer.PlayerInventory;
import org.l2jmobius.gameserver.model.zone.ZoneId;
import org.l2jmobius.gameserver.network.clientpackets.impl.AddTradeItemPacketImplementation;
import org.l2jmobius.gameserver.network.enums.ChatType;
import org.l2jmobius.gameserver.network.holders.TradeItem;
import org.l2jmobius.gameserver.network.serverpackets.CreatureSay;
import org.l2jmobius.gameserver.network.serverpackets.SendTradeRequest;
import org.l2jmobius.gameserver.network.serverpackets.SocialAction;

/**
 * One bot and one player for a minute or two: the bot walks up, talks, listens and trades. A plot is plain code that runs
 * top to bottom on its own virtual thread; every step waits like a person would, and throws {@link Over} when the two can
 * no longer go on (someone died, fights, left).
 */
final class Scene
{
	@SuppressWarnings("serial")
	static final class Over extends RuntimeException
	{
		Over(String why)
		{
			super(why, null, false, false);
		}
	}

	private static final int FAR = 1500;
	/** Where nobody stands close together. */
	private static final int FAR_IN_FIELD = 3000;
	private static final int TRADE_DISTANCE = 100;

	final Player bot;
	final Player player;
	final Lines lines;
	private final Loot _loot;
	private final Held _held;
	private final Talk _talk;
	private final Past _past;
	/** On a hunting ground everybody is always just after a fight, so only a mob on the bot's back ends the scene. */
	private final boolean _inTown;
	private boolean _robbed;
	/** Every word said aloud is for the bot: it has asked something. */
	private volatile boolean _listens;
	private volatile boolean _deal;
	private volatile boolean _asks;
	/** The price on the table and the last one the bot would take; 0 and 0 when there is nothing to haggle about. */
	private volatile int _price;
	private int _limit;
	private boolean _buys;
	private final BlockingQueue<String> _heard = new LinkedBlockingQueue<>();
	private final BlockingQueue<Item> _dropped = new LinkedBlockingQueue<>();
	/** Things made for this scene: what is still in the bot's bag at the end disappears. */
	private final List<Item> _props = new ArrayList<>();
	private int _propAdena;

	Scene(Player bot, Player player, Lines lines, Loot loot, Held held, Past past, Talk talk)
	{
		this.bot = bot;
		this.player = player;
		this.lines = lines;
		_loot = loot;
		_held = held;
		_past = past;
		_talk = talk;
		_inTown = player.isInsideZone(ZoneId.PEACE);
	}

	/** @return whether the scene takes the player's words; a question to everyone near ("кто бафнет?") is not for it */
	boolean hears(String text, boolean aloud)
	{
		if (_listens)
		{
			if (_talk.isAboutSomething(text, false) && !_talk.isAbout(text, "follow") && !_talk.isOf(text, "travel")) // "какой у тебя лвл" is no way to the gatekeeper
			{
				return false;
			}
			_heard.add(text);
			return true;
		}
		if (aloud && _talk.isAboutSomething(text, false) && !_talk.isAbout(text, "deal."))
		{
			return false;
		}
		if (_deal && !_asks && (text.contains("?") || _talk.isAbout(text, "deal.")))
		{
			Thread.ofVirtual().start(() ->
			{
				try
				{
					answersQuestion(text);
				}
				catch (Over e)
				{
					// they have parted, nobody to answer
				}
			});
		}
		_heard.add(text);
		return _deal;
	}

	void playerDropped(Item item)
	{
		_dropped.add(item);
	}

	// Time

	void pause(double seconds)
	{
		await(seconds, () -> false);
	}

	/** @return whether it came true within the time */
	boolean await(double seconds, BooleanSupplier done)
	{
		final long until = System.currentTimeMillis() + (long) (seconds * 1000);
		while (!done.getAsBoolean())
		{
			if (player.isDead()) // mobs leave a helper alone, or nobody could ever be raised where he fell
			{
				World.getInstance().getVisibleObjectsInRange(bot, Monster.class, 1000, mob -> mob.getAggroList().containsKey(bot)).forEach(mob -> mob.stopHating(bot));
			}
			if (!player.isOnline() || bot.isDead() || (bot.calculateDistance2D(player) > (_inTown ? FAR : FAR_IN_FIELD)) || (_inTown ? (player.isInCombat() && !player.isDead()) || bot.isInCombat() : !player.isDead() && PhantomManager.isLivingUnderAttack(bot)))
			{
				throw new Over("they parted");
			}
			if (System.currentTimeMillis() > until)
			{
				return false;
			}
			sleep(200);
		}
		return true;
	}

	static void sleep(long ms)
	{
		try
		{
			Thread.sleep(ms);
		}
		catch (InterruptedException e)
		{
			throw new Over("the server stops");
		}
	}

	// Talk

	/** Whispers a line after the time it takes to type it. */
	void say(String moment, String... blanks)
	{
		speak(ChatType.WHISPER, moment, blanks);
	}

	/** The same, out loud for everyone near. */
	void sayAloud(String moment, String... blanks)
	{
		speak(ChatType.GENERAL, moment, blanks);
	}

	private void speak(ChatType type, String moment, String... blanks)
	{
		speak(type, lines.pick(moment, blanks));
	}

	private void speak(ChatType type, String line)
	{
		pause(1 + (line.length() * 0.06));
		final CreatureSay packet = new CreatureSay(bot, type, bot.getName(), line);
		if (type == ChatType.WHISPER)
		{
			player.sendPacket(packet);
		}
		else
		{
			bot.broadcastPacket(packet);
		}
	}

	/** Offers something and waits for a yes in chat, or for the player to open the trade. Asks twice at most. */
	boolean agrees(String moment, String... blanks)
	{
		_deal = true;
		_asks = true;
		try
		{
			return asks(moment, blanks);
		}
		finally
		{
			_asks = false;
		}
	}

	/** Offers a price and haggles about it. @param limit the last price the bot agrees to @param buys whether the bot pays it @return the price they agreed on, or 0 */
	int bargain(String moment, String item, int price, int limit, boolean buys)
	{
		_buys = buys;
		_price = price;
		_limit = limit;
		final boolean agreed = agrees(moment, "item", item, "price", Lines.price(price));
		_limit = 0;
		return agreed ? _price : 0;
	}

	private boolean asks(String moment, String... blanks)
	{
		_heard.clear();
		say(moment, blanks);
		boolean talks = false;
		boolean nudged = false;
		for (int i = 0; i < 6; i++)
		{
			await(talks ? 30 : 60, () -> !_heard.isEmpty() || isTrading() || !_dropped.isEmpty());
			final String heard = _heard.poll();
			talks |= heard != null;
			pause(Rnd.get(10, 30) / 10.0); // reads it first
			if (isTrading() || !_dropped.isEmpty()) // deeds are an answer too
			{
				return true;
			}
			final int sum = (heard == null) || (_limit == 0) ? 0 : Lines.adena(heard, _price);
			if ((sum != 0) && (sum != _price))
			{
				if (_buys ? sum <= _limit : sum >= _limit)
				{
					_price = sum;
					say("haggle.ok", "price", Lines.price(sum));
					return true;
				}
				say(_price == _limit ? "haggle.no" : "haggle.last", "price", Lines.price(_limit));
				_price = _limit;
				continue;
			}
			if ((heard != null) && (_limit != 0) && (_price != _limit) && _talk.isAbout(heard, _buys ? "deal.more" : "deal.cheaper"))
			{
				_price = Goods.round((_price + _limit) / 2);
				_limit = _price;
				say("haggle.less", "price", Lines.price(_price));
				continue;
			}
			final Lines.Answer answer = heard == null ? Lines.Answer.OTHER : Lines.read(heard);
			if (answer == Lines.Answer.YES)
			{
				return true;
			}
			if (answer == Lines.Answer.NO)
			{
				say("refused");
				return false;
			}
			if ((heard == null) || !answersQuestion(heard))
			{
				if (nudged || !talks) // nobody asks "афк?" somebody who has not said a word
				{
					return false;
				}
				nudged = true;
				say("nudge");
			}
		}
		return false;
	}

	/** "а сколько просишь", "это развод?": answers and goes on waiting. */
	private boolean answersQuestion(String heard)
	{
		if (!_talk.isAboutSomething(heard, true))
		{
			return false;
		}
		final People.Pair pair = People.pair(bot.getName(), player);
		pair.traits().add("deal");
		if (_price > 0)
		{
			pair.know("price", Lines.price(_price));
		}
		speak(ChatType.WHISPER, _talk.answer(pair, heard));
		return true;
	}

	/** Asks something aloud. @return what the player said to it, or null */
	String asksAloud(String moment, int seconds)
	{
		_heard.clear();
		_listens = true;
		try
		{
			sayAloud(moment);
			await(seconds, () -> !_heard.isEmpty());
			return _heard.poll();
		}
		finally
		{
			_listens = false;
		}
	}

	void gesture(int action)
	{
		bot.broadcastPacket(new SocialAction(bot.getObjectId(), action));
	}

	// Moves

	boolean comeTo(int distance)
	{
		for (int i = 0; i < 15; i++)
		{
			if (isAt(distance))
			{
				bot.stopMove(null);
				return true;
			}
			final double angle = Rnd.nextDouble() * 2 * Math.PI;
			PhantomManager.getInstance().livingMoveTo(bot, player.getX() + (int) (50 * Math.cos(angle)), player.getY() + (int) (50 * Math.sin(angle)), player.getZ());
			await(2, () -> isAt(distance));
		}
		return false;
	}

	/** Near and with nothing between them: a scroll cast from behind a rock does not work. */
	private boolean isAt(int distance)
	{
		return (bot.calculateDistance2D(player) <= distance) && GeoEngine.getInstance().canSeeTarget(bot, player);
	}

	/** Runs away from the player and is gone to a hunting ground. */
	void flee()
	{
		if (Rnd.nextBoolean())
		{
			sleep(1500);
			player.sendPacket(new CreatureSay(bot, ChatType.WHISPER, bot.getName(), lines.pick("rogue.flee")));
		}
		final double angle = Math.atan2(bot.getY() - player.getY(), bot.getX() - player.getX());
		PhantomManager.getInstance().livingMoveTo(bot, bot.getX() + (int) (900 * Math.cos(angle)), bot.getY() + (int) (900 * Math.sin(angle)), bot.getZ());
		sleep(6000);
		if (!bot.isDead())
		{
			final Location away = Towns.hideout(bot);
			PhantomManager.getInstance().livingTeleport(bot, away.getX(), away.getY(), away.getZ());
			LivingPopulationManager.getInstance().sendHunting(bot, away);
		}
	}

	// Trade

	boolean isTrading()
	{
		return (bot.getActiveTradeList() != null) && (bot.getActiveTradeList().getPartner() == player);
	}

	boolean openTrade()
	{
		if (isTrading() || requestsTrade())
		{
			return true;
		}
		say("trade.again");
		return requestsTrade();
	}

	/** @return whether the player took the request */
	private boolean requestsTrade()
	{
		comeTo(TRADE_DISTANCE);
		if (!await(10, () -> isTrading() || !player.isProcessingTransaction()))
		{
			return false;
		}
		if (!isTrading())
		{
			bot.onTransactionRequest(player);
			player.sendPacket(new SendTradeRequest(bot.getObjectId()));
		}
		return await(14, this::isTrading);
	}

	void closeTrade()
	{
		bot.cancelActiveTrade();
	}

	/** Waits for the player to press OK. @return false when the player closed the window or thinks for too long */
	boolean playerConfirms(int seconds)
	{
		await(seconds, () -> !isTrading() || player.getActiveTradeList().isConfirmed());
		return isTrading() && player.getActiveTradeList().isConfirmed();
	}

	int adenaInWindow()
	{
		return isTrading() && player.getActiveTradeList().getItems().stream().allMatch(thing -> thing.getItem().getId() == Inventory.ADENA_ID) ? adena(player.getActiveTradeList().getItems()) : 0;
	}

	/** @return whether the player put in this very thing and nothing else */
	boolean isInWindow(Item thing)
	{
		return isTrading() && (player.getActiveTradeList().getItemCount() == 1) && (player.getActiveTradeList().getItems().iterator().next().getObjectId() == thing.getObjectId());
	}

	/** The bot presses OK too. @return what the player gave (maybe nothing), or null when the exchange failed */
	List<TradeItem> confirm()
	{
		if (!isTrading())
		{
			return null;
		}
		final List<TradeItem> given = List.copyOf(player.getActiveTradeList().getItems());
		final List<TradeItem> mine = List.copyOf(bot.getActiveTradeList().getItems());
		final int before = bot.getAdena();
		bot.getActiveTradeList().confirm();
		final boolean done = !isTrading() && ((bot.getAdena() - before) == (adena(given) - adena(mine))) && given.stream().allMatch(this::holds) && mine.stream().noneMatch(item -> !item.getItem().isStackable() && holds(item));
		return done ? given : null;
	}

	private boolean holds(TradeItem item)
	{
		return item.getItem().isStackable() || (bot.getInventory().getItemByObjectId(item.getObjectId()) != null);
	}

	static int adena(Collection<TradeItem> items)
	{
		return items.stream().filter(item -> item.getItem().getId() == Inventory.ADENA_ID).mapToInt(TradeItem::getCount).sum();
	}

	void put(Item item, int count)
	{
		if (isTrading())
		{
			AddTradeItemPacketImplementation.runImplementation(bot, player.getObjectId(), item.getObjectId(), count);
		}
	}

	void putAdena(int count)
	{
		bot.getInventory().addAdena(ItemProcessType.REWARD, count, bot, null);
		_propAdena += count;
		put(bot.getInventory().getAdenaInstance(), count);
	}

	Item prop(int itemId, int enchant)
	{
		final Item item = bot.getInventory().addItem(ItemProcessType.REWARD, itemId, 1, bot, null);
		item.setEnchantLevel(enchant);
		_props.add(item);
		return item;
	}

	/** The adena made for this scene has gone to the player. */
	void adenaPaid()
	{
		_propAdena = 0;
	}

	/** The bot will know the player by this. */
	void remember(String what, String thing)
	{
		_past.add(bot, player, what, thing);
	}

	/** The bot keeps what the player gave for something else. Written down at once: the player may leave the next second. */
	void steal(List<TradeItem> things)
	{
		_robbed = true;
		remember("robbed", things.isEmpty() ? "" : things.get(0).getItem().getName());
		discard(things);
		_loot.add(bot, player, things);
	}

	/** The same for a price paid for a worse thing: the player keeps the thing, so only the rest was stolen. */
	void overcharge(List<TradeItem> given, int worth, String promised)
	{
		_robbed = true;
		remember("robbed", promised);
		discard(given);
		_loot.add(bot, player, Inventory.ADENA_ID, 0, Math.max(1, adena(given) - worth));
	}

	boolean isRobbed()
	{
		return _robbed;
	}

	/** Takes things out of the bot's bag: it spent them, or {@link Loot} keeps them. */
	void discard(List<TradeItem> things)
	{
		final PlayerInventory bag = bot.getInventory();
		for (TradeItem thing : things)
		{
			if (thing.getItem().isStackable())
			{
				bag.destroyItemByItemId(ItemProcessType.DESTROY, thing.getItem().getId(), thing.getCount(), bot, null);
			}
			else
			{
				bag.destroyItem(ItemProcessType.DESTROY, thing.getObjectId(), 1, bot, null);
			}
		}
	}

	/** Puts a thing the bot still has back into the player's bag without a trade. */
	void giveBack(Item thing)
	{
		if (bot.getInventory().getItemByObjectId(thing.getObjectId()) != null)
		{
			closeTrade();
			bot.getInventory().transferItem(ItemProcessType.TRANSFER, thing.getObjectId(), thing.getCount(), player.getInventory(), bot, null);
			player.sendItemList(false);
		}
		if (player.getInventory().getItemByObjectId(thing.getObjectId()) != null)
		{
			_held.returned(thing);
		}
	}

	/** The next trade gives the bot a thing it has to return. */
	void borrows(Item thing)
	{
		_held.take(thing, player);
	}

	Item waitForDrop(int seconds)
	{
		await(seconds, () -> !_dropped.isEmpty());
		return _dropped.poll();
	}

	/** The end, however it came: the window closes and what was only for show disappears. */
	void cleanUp()
	{
		closeTrade();
		for (Item prop : _props)
		{
			if (bot.getInventory().getItemByObjectId(prop.getObjectId()) != null)
			{
				bot.getInventory().destroyItem(ItemProcessType.DESTROY, prop, bot, null);
			}
		}
		if (_propAdena > 0)
		{
			bot.reduceAdena(ItemProcessType.DESTROY, Math.min(_propAdena, bot.getAdena()), null, false);
		}
	}
}
