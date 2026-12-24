/*
 * Copyright (c) 2013 L2jMobius
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be
 * included in all copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY,
 * WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR
 * IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
 */
package org.l2jmobius.gameserver.livingpop;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.l2jmobius.gameserver.model.actor.Player;
import org.l2jmobius.gameserver.model.item.instance.Item;
import org.l2jmobius.gameserver.network.SystemMessageId;
import org.l2jmobius.gameserver.network.holders.TradeItem;
import org.l2jmobius.gameserver.network.holders.TradeList;
import org.l2jmobius.gameserver.network.serverpackets.SystemMessage;
import org.l2jmobius.gameserver.taskmanagers.AttackStanceTaskManager;

/**
 * A real player trades with a living bot (FPC-686, module.ini BotsAcceptTrades). The bot has no client to answer the trade
 * window, so it answers here: it accepts a trade request at once unless it is dead or fighting, puts nothing in, and
 * confirms as soon as the player confirms. What the player gave lands in its bag; gear is a gift (LivingGifts) that it
 * puts on or keeps and never sells, as a dropped gift. While the window is open the live bot stands still; a fight or
 * {@link #TRADE_MS} without the player confirming closes it.
 * Hooks: TradeRequest (the answer), TradeDone (the confirm), HotColdHandoff.live (standing still).
 * shortcut: the bot only takes, it never offers items or asks for adena in the window; upgrade with a price talk (LivingTrade).
 */
public final class LivingTrades
{
	/** How long the bot keeps a trade window open waiting for the player to confirm. */
	static final long TRADE_MS = 3L * 60_000L;

	private static volatile boolean _enabled = true;
	/** When each bot's open trade started, by the bot's object id. */
	private static final Map<Integer, Long> STARTED = new ConcurrentHashMap<>();
	/** Bots a module plays a scene with (street-life), by object id: the module confirms their trades and answers their whispers. */
	private static final Set<Integer> STAGED = ConcurrentHashMap.newKeySet();
	/** When a bot last spoke to each player on its own, by the player's object id. */
	private static final Map<Integer, Long> APPROACHED = new ConcurrentHashMap<>();
	private static final long APPROACH_MS = 4L * 60_000L;

	private LivingTrades()
	{
	}

	/** @param on module.ini BotsAcceptTrades: living bots accept trades from real players (True, the default) */
	public static void setEnabled(boolean on)
	{
		_enabled = on;
	}

	/** @return whether living bots accept trades */
	public static boolean enabled()
	{
		return _enabled;
	}

	/**
	 * A module answers for the bot from now on.
	 * @param bot a living bot's character
	 * @return false when one already does
	 */
	public static boolean stage(Player bot)
	{
		return STAGED.add(bot.getObjectId());
	}

	/** @param bot a living bot's character that answers for itself again */
	public static void unstage(Player bot)
	{
		STAGED.remove(bot.getObjectId());
	}

	/**
	 * A bot is about to speak to a player it has no answer to give: an offer, a request.
	 * @param player who is spoken to
	 * @return false when another bot did so in the last minutes, so this one keeps silent
	 */
	public static boolean approach(Player player)
	{
		final long now = System.currentTimeMillis();
		return APPROACHED.merge(player.getObjectId(), now, (before, asked) -> (asked - before) < APPROACH_MS ? before : asked) == now;
	}

	/**
	 * @param objectId a character's object id
	 * @return whether a module answers for this bot now
	 */
	public static boolean staged(int objectId)
	{
		return STAGED.contains(objectId);
	}

	private static boolean isLivingBot(Player player)
	{
		return (player != null) && LivingPopulationManager.getInstance().isLivingBot(player.getObjectId());
	}

	/**
	 * A real player asked a character to trade (TradeRequest, after the stock checks and onTransactionRequest). A living bot
	 * answers at once: it opens the trade, or refuses when it is dead or fighting.
	 * @param requester the player who asked
	 * @param partner the character asked
	 * @return true when a living bot answered (the request is not sent to a client), false to go on as stock
	 */
	public static boolean answer(Player requester, Player partner)
	{
		if (!_enabled || (requester == null) || (partner == null) || isLivingBot(requester) || !isLivingBot(partner))
		{
			return false;
		}
		if (partner.isDead() || AttackStanceTaskManager.getInstance().hasAttackStanceTask(partner))
		{
			final SystemMessage msg = new SystemMessage(SystemMessageId.S1_HAS_DENIED_YOUR_REQUEST_TO_TRADE);
			msg.addString(partner.getName());
			requester.sendPacket(msg);
		}
		else
		{
			partner.stopMove(null);
			partner.startTrade(requester);
			STARTED.put(partner.getObjectId(), System.currentTimeMillis());
		}
		partner.setActiveRequester(null);
		requester.onTransactionResponse();
		return true;
	}

	/**
	 * A real player confirmed a trade (TradeDone, after trade.confirm()). When the partner is a living bot that has not
	 * confirmed yet, the gear the player put in is noted as gifts and the bot confirms, which makes the exchange.
	 * @param player the player who confirmed
	 * @param trade the player's trade list
	 */
	public static void confirmed(Player player, TradeList trade)
	{
		if (!_enabled || (player == null) || (trade == null) || !trade.isConfirmed())
		{
			return;
		}
		final Player bot = trade.getPartner();
		if (isLivingBot(player) || !isLivingBot(bot) || staged(bot.getObjectId()))
		{
			return;
		}
		final TradeList botTrade = bot.getActiveTradeList();
		if ((botTrade == null) || botTrade.isConfirmed() || (botTrade.getPartner() != player))
		{
			return;
		}
		final java.util.List<Integer> whole = new java.util.ArrayList<>();
		for (TradeItem tradeItem : trade.getItems())
		{
			final Item item = player.getInventory().getItemByObjectId(tradeItem.getObjectId());
			if ((item != null) && (item.getCount() == tradeItem.getCount()))
			{
				whole.add(item.getObjectId()); // the whole piece changes hands and keeps its object id
			}
		}
		STARTED.remove(bot.getObjectId());
		botTrade.confirm();
		for (int objectId : whole)
		{
			final Item item = bot.getInventory().getItemByObjectId(objectId);
			if (item != null)
			{
				LivingGifts.traded(player, item); // noted only once it is in the bot's bag: a refused trade notes nothing
			}
		}
	}

	/**
	 * The live bot's step (HotColdHandoff.live): while a trade window is open it stands still and does nothing else. A fight,
	 * or the player not confirming within {@link #TRADE_MS}, closes the window.
	 * @param bot the bot's character
	 * @return true when it is trading and this step is spent standing still
	 */
	public static boolean holds(Player bot)
	{
		final TradeList trade = bot.getActiveTradeList();
		if (trade == null)
		{
			STARTED.remove(bot.getObjectId());
			return false;
		}
		final Long started = STARTED.computeIfAbsent(bot.getObjectId(), id -> System.currentTimeMillis());
		if (bot.isDead() || AttackStanceTaskManager.getInstance().hasAttackStanceTask(bot) || ((System.currentTimeMillis() - started) > TRADE_MS))
		{
			STARTED.remove(bot.getObjectId());
			bot.cancelActiveTrade();
			return false;
		}
		if (bot.isMoving())
		{
			bot.stopMove(null);
		}
		return true;
	}
}
