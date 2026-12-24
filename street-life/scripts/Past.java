package modules.streetlife;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

import org.l2jmobius.commons.database.DatabaseFactory;
import org.l2jmobius.gameserver.model.actor.Player;

/** What a bot and a player did together, the last time of each kind: "ну как пушка?" a week later. The words are the traits in data/talk.txt. */
final class Past
{
	/** What happened, seen from the bot: it sold a thing, bought one, was given adena... */
	static final class Deed
	{
		final String what;
		final String thing;
		final long at;

		Deed(String what, String thing, long at)
		{
			this.what = what;
			this.thing = thing;
			this.at = at;
		}
	}

	/** The newest first. */
	private final Map<String, List<Deed>> _deeds = new ConcurrentHashMap<>();

	Past() throws SQLException
	{
		try (Connection con = DatabaseFactory.getConnection();
			PreparedStatement ps = con.prepareStatement("SELECT bot_id, player_id, what, thing, at FROM street_life_past ORDER BY at");
			ResultSet rs = ps.executeQuery())
		{
			while (rs.next())
			{
				add(rs.getInt(1), rs.getInt(2), new Deed(rs.getString(3), rs.getString(4), rs.getLong(5)));
			}
		}
	}

	private void add(int botId, int playerId, Deed deed)
	{
		_deeds.merge(botId + ":" + playerId, List.of(deed), (before, now) -> Stream.concat(now.stream(), before.stream().filter(old -> !old.what.equals(deed.what))).toList());
	}

	List<Deed> of(int botId, int playerId)
	{
		return _deeds.getOrDefault(botId + ":" + playerId, List.of());
	}

	/** @return whether any bot has done this for the player within this time */
	boolean isLately(Player player, String what, long ms)
	{
		return _deeds.entrySet().stream().filter(pair -> pair.getKey().endsWith(":" + player.getObjectId())).flatMap(pair -> pair.getValue().stream()).anyMatch(deed -> deed.what.equals(what) && ((System.currentTimeMillis() - deed.at) < ms));
	}

	void add(Player bot, Player player, String what, String thing)
	{
		final Deed deed = new Deed(what, thing, System.currentTimeMillis());
		add(bot.getObjectId(), player.getObjectId(), deed);
		try (Connection con = DatabaseFactory.getConnection();
			PreparedStatement ps = con.prepareStatement("REPLACE INTO street_life_past (bot_id, player_id, what, thing, at) VALUES (?, ?, ?, ?, ?)"))
		{
			ps.setInt(1, bot.getObjectId());
			ps.setInt(2, player.getObjectId());
			ps.setString(3, what);
			ps.setString(4, thing);
			ps.setLong(5, deed.at);
			ps.executeUpdate();
		}
		catch (SQLException e)
		{
			throw new IllegalStateException("could not write down what " + bot.getName() + " did with " + player.getName(), e);
		}
	}
}
