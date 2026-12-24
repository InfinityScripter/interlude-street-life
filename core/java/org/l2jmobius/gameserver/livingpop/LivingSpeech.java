/*
 * This file is part of the L2J Mobius project.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU
 * General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program. If not, see <http://www.gnu.org/licenses/>.
 */
package org.l2jmobius.gameserver.livingpop;

import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.l2jmobius.gameserver.managers.PhantomManager;
import org.l2jmobius.gameserver.model.actor.Creature;
import org.l2jmobius.gameserver.model.actor.Player;

/** Lets a module speak for the bots in the players' language. Without a module every line passes unchanged. */
public final class LivingSpeech
{
	/** An answer that means the bot keeps silent. */
	public static final String SILENCE = "[[SILENCE]]";
	/** The brain's party tag from a module: the bot means it, so the party forms without a check of the words. */
	public static final String PARTY_YES = "[[PARTY:sure]]";

	/** What the chat brain is asked, see FakePlayerChatManager.callBridge. */
	public record Ask(String bot, String mode, String player, String speaker, String body, String location, String kind, boolean human, String activity)
	{
	}

	public interface Voice
	{
		/** @return the bot's line, with the brain's tags, or null to ask the brain */
		String answer(Ask ask);

		/** @return a player's line in the English words that the server's own parsers read */
		String heard(String line);

		/** @return whether a line with a word like "how much" asks about something that is not for sale: a teleport, a buff */
		boolean isElse(String line);

		/** @return a bot's line as the players should see it */
		String said(String line);
	}

	private static final Logger LOGGER = Logger.getLogger(LivingSpeech.class.getName());
	private static volatile Voice _voice;

	private LivingSpeech()
	{
	}

	public static void set(Voice voice)
	{
		_voice = voice;
	}

	/** @return whether a module speaks for the bots: then a party forms only by its {@link #PARTY_YES}, not by the words of its line */
	public static boolean isSpoken()
	{
		return _voice != null;
	}

	public static String answer(Ask ask)
	{
		return use(voice -> voice.answer(ask), null);
	}

	public static String heard(String line)
	{
		return line == null ? null : use(voice -> voice.heard(line), line);
	}

	public static boolean isElse(String line)
	{
		return use(voice -> voice.isElse(line), false);
	}

	/** @param sender who says it, or null for a bot that is not in the world */
	public static String said(Creature sender, String line)
	{
		return (line == null) || !isBot(sender) ? line : use(voice -> voice.said(line), line);
	}

	private static boolean isBot(Creature sender)
	{
		final Player player = sender == null ? null : sender.asPlayer();
		return (sender == null) || ((player != null) && (player.getClient() == null) && PhantomManager.getInstance().isPhantom(player));
	}

	private static <T> T use(Function<Voice, T> action, T otherwise)
	{
		final Voice voice = _voice;
		if (voice != null)
		{
			try
			{
				return action.apply(voice);
			}
			catch (Exception e)
			{
				LOGGER.log(Level.WARNING, "LivingSpeech: " + e.getMessage(), e);
			}
		}
		return otherwise;
	}
}
