package modules.streetlife;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;

import org.l2jmobius.commons.database.DatabaseFactory;
import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.managers.ItemManager;
import org.l2jmobius.gameserver.model.World;
import org.l2jmobius.gameserver.model.actor.Player;
import org.l2jmobius.gameserver.model.item.enums.ItemProcessType;
import org.l2jmobius.gameserver.model.item.instance.Item;
import org.l2jmobius.gameserver.network.holders.TradeItem;

/** What cheats took from players. It is kept here, not in the cheat's bag, until the victim kills the cheat: then it falls to the ground. */
final class Loot
{
	static final class Thing
	{
		final int thiefId;
		final String thief;
		final int victimId;
		final int itemId;
		final int enchant;
		final int count;

		Thing(int thiefId, String thief, int victimId, int itemId, int enchant, int count)
		{
			this.thiefId = thiefId;
			this.thief = thief;
			this.victimId = victimId;
			this.itemId = itemId;
			this.enchant = enchant;
			this.count = count;
		}
	}

	private final List<Thing> _things = new CopyOnWriteArrayList<>();

	Loot() throws SQLException
	{
		try (Connection con = DatabaseFactory.getConnection();
			PreparedStatement ps = con.prepareStatement("SELECT thief_id, thief, victim_id, item_id, enchant, amount FROM street_life_loot");
			ResultSet rs = ps.executeQuery())
		{
			while (rs.next())
			{
				_things.add(new Thing(rs.getInt(1), rs.getString(2), rs.getInt(3), rs.getInt(4), rs.getInt(5), rs.getInt(6)));
			}
		}
	}

	/** @return something this player lost, or null */
	Thing lostBy(Player victim)
	{
		return _things.stream().filter(thing -> thing.victimId == victim.getObjectId()).findAny().orElse(null);
	}

	/** @return something another player lost, or null */
	Thing lostByOthers(Player player)
	{
		return _things.stream().filter(thing -> thing.victimId != player.getObjectId()).findAny().orElse(null);
	}

	/** @return the cheat this line names, among those who robbed this player, or null */
	Thing named(String line, Player victim)
	{
		return _things.stream().filter(thing -> (thing.victimId == victim.getObjectId()) && line.toLowerCase(Locale.ROOT).contains(thing.thief.toLowerCase(Locale.ROOT))).findAny().orElse(null);
	}

	boolean hasRobbed(Player thief, Player victim)
	{
		return _things.stream().anyMatch(thing -> (thing.thiefId == thief.getObjectId()) && (thing.victimId == victim.getObjectId()));
	}

	void add(Player thief, Player victim, Collection<TradeItem> taken)
	{
		for (TradeItem item : taken)
		{
			add(thief, victim, item.getItem().getId(), item.getEnchant(), item.getCount());
		}
	}

	void add(Player thief, Player victim, int itemId, int enchant, int count)
	{
		add(new Thing(thief.getObjectId(), thief.getName(), victim.getObjectId(), itemId, enchant, count));
	}

	private void add(Thing thing)
	{
		_things.add(thing);
		try (Connection con = DatabaseFactory.getConnection();
			PreparedStatement ps = con.prepareStatement("INSERT INTO street_life_loot (thief_id, thief, victim_id, item_id, enchant, amount) VALUES (?, ?, ?, ?, ?, ?)"))
		{
			ps.setInt(1, thing.thiefId);
			ps.setString(2, thing.thief);
			ps.setInt(3, thing.victimId);
			ps.setInt(4, thing.itemId);
			ps.setInt(5, thing.enchant);
			ps.setInt(6, thing.count);
			ps.executeUpdate();
		}
		catch (SQLException e)
		{
			throw new IllegalStateException("could not write down " + thing.count + " of item " + thing.itemId + " taken by " + thing.thief, e);
		}
	}

	/** @return whether this player has a score to settle with somebody near, and with whom */
	List<Player> thievesOf(Player victim, int distance)
	{
		return _things.stream().filter(thing -> thing.victimId == victim.getObjectId()).map(thing -> World.getInstance().getPlayer(thing.thiefId)).filter(thief -> (thief != null) && !thief.isDead() && (thief.calculateDistance2D(victim) < distance)).distinct().toList();
	}

	/** The victim killed the cheat: all that it took from them lies around its body, and only they may pick it up at first. */
	synchronized void spill(Player thief, Player victim) throws SQLException
	{
		final List<Thing> his = _things.stream().filter(thing -> (thing.thiefId == thief.getObjectId()) && (thing.victimId == victim.getObjectId())).toList();
		if (his.isEmpty())
		{
			return;
		}
		_things.removeAll(his);
		try (Connection con = DatabaseFactory.getConnection();
			PreparedStatement ps = con.prepareStatement("DELETE FROM street_life_loot WHERE thief_id = ? AND victim_id = ?"))
		{
			ps.setInt(1, thief.getObjectId());
			ps.setInt(2, victim.getObjectId());
			ps.executeUpdate();
		}
		for (Thing thing : his)
		{
			final Item item = ItemManager.createItem(ItemProcessType.LOOT, thing.itemId, thing.count, victim);
			item.setEnchantLevel(thing.enchant);
			item.dropMe(thief, thief.getX() + Rnd.get(-60, 60), thief.getY() + Rnd.get(-60, 60), thief.getZ());
			item.getDropProtection().protect(victim);
		}
	}
}
