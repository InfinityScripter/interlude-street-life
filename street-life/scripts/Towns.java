package modules.streetlife;

import java.util.List;

import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.livingpop.LivingPopulationManager;
import org.l2jmobius.gameserver.model.Location;
import org.l2jmobius.gameserver.model.actor.Player;

/** Where a cheat runs to. */
final class Towns
{
	private static final List<Location> SQUARES = List.of(new Location(-80826, 149775, -3043), new Location(-12672, 122776, -3116), new Location(15670, 142983, -2705), new Location(83400, 147943, -3404), new Location(82956, 53162, -1495), new Location(146331, 25762, -2018));

	private Towns()
	{
	}

	/** A hunting ground, where the robbed player can find and kill it, or another town. */
	static Location hideout(Player bot)
	{
		final Location ground = LivingPopulationManager.getInstance().huntingSpot(bot.getLevel(), bot.getX(), bot.getY());
		if (ground != null)
		{
			return ground;
		}
		final List<Location> far = SQUARES.stream().filter(square -> bot.calculateDistance2D(square) > 10_000).toList();
		return far.get(Rnd.get(far.size()));
	}
}
