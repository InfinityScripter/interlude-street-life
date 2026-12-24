package modules.streetlife;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;

import org.l2jmobius.commons.database.DatabaseFactory;
import org.l2jmobius.gameserver.model.actor.Player;
import org.l2jmobius.gameserver.model.item.instance.Item;

/** Players' things in an honest bot's hands for a minute. When the server stops at that minute, they return to their owners at the next start. */
final class Held
{
	Held() throws SQLException
	{
		update("UPDATE items JOIN street_life_held USING (object_id) SET items.owner_id = street_life_held.owner_id, items.loc = 'INVENTORY', items.loc_data = 0");
		update("DELETE FROM street_life_held");
	}

	void take(Item thing, Player owner)
	{
		try
		{
			update("REPLACE INTO street_life_held (object_id, owner_id) VALUES (?, ?)", thing.getObjectId(), owner.getObjectId());
		}
		catch (SQLException e)
		{
			throw new IllegalStateException("could not write down that " + thing.getName() + " belongs to " + owner.getName(), e);
		}
	}

	void returned(Item thing)
	{
		try
		{
			update("DELETE FROM street_life_held WHERE object_id = ?", thing.getObjectId());
		}
		catch (SQLException e)
		{
			throw new IllegalStateException("could not write down that " + thing.getName() + " is back", e);
		}
	}

	private static void update(String sql, int... values) throws SQLException
	{
		try (Connection con = DatabaseFactory.getConnection();
			PreparedStatement ps = con.prepareStatement(sql))
		{
			for (int i = 0; i < values.length; i++)
			{
				ps.setInt(i + 1, values[i]);
			}
			ps.executeUpdate();
		}
	}
}
