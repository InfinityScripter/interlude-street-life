package modules.streetlife;

import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.IntStream;

import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.data.xml.BuyListData;
import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.data.xml.RecipeData;
import org.l2jmobius.gameserver.model.actor.Player;
import org.l2jmobius.gameserver.model.item.ItemTemplate;
import org.l2jmobius.gameserver.model.item.Weapon;
import org.l2jmobius.gameserver.model.item.instance.Item;
import org.l2jmobius.gameserver.model.item.type.WeaponType;

/** Which weapons the deals are about, and for how much. */
final class Goods
{
	/** The level from which a player wears D, C, B, A and S grade. */
	private static final int[] GRADE_LEVELS =
	{
		20,
		40,
		52,
		61,
		76
	};

	private static final String GRADES = "dcbas";
	/** How the words for a weapon begin after Words.fold. */
	private static final Map<String, WeaponType> KINDS = Map.of("luk", WeaponType.BOW, "bov", WeaponType.BOW, "dag", WeaponType.DAGGER, "kinzhal", WeaponType.DAGGER, "mech", WeaponType.SWORD, "svord", WeaponType.SWORD, "pik", WeaponType.POLE, "kop", WeaponType.POLE, "dubin", WeaponType.BLUNT, "dual", WeaponType.DUAL);

	/** Weapons people really own: sold by a real merchant or made by dwarves. */
	private static final List<Weapon> WEAPONS = weapons();

	private Goods()
	{
	}

	private static List<Weapon> weapons()
	{
		final Set<Integer> known = new HashSet<>();
		RecipeData.getInstance().getAllRecipes().forEach(recipe -> known.add(recipe.getItemId()));
		BuyListData.getInstance().getBuyLists().stream().filter(list -> list.getNpcsAllowed() != null).forEach(list -> list.getProducts().forEach(product -> known.add(product.getItemId())));
		return known.stream().map(id -> ItemData.getInstance().getTemplate(id)).filter(Weapon.class::isInstance).map(Weapon.class::cast).filter(weapon -> weapon.isTradeable() && (weapon.getReferencePrice() >= 10_000)).toList();
	}

	static boolean isWeapon(int itemId)
	{
		return ItemData.getInstance().getTemplate(itemId) instanceof Weapon;
	}

	/** @return the thing of any kind that a line names, or null */
	static ItemTemplate thing(String line)
	{
		return Arrays.stream(ItemData.getInstance().getAllItems()).filter(thing -> (thing != null) && (thing.getName().length() > 4) && (thing.getReferencePrice() > 0) && line.contains(thing.getName().toLowerCase(Locale.ROOT))).max(Comparator.comparing(thing -> thing.getName().length())).orElse(null);
	}

	/** @return the weapon that a line names, or null */
	static Weapon named(String line)
	{
		return WEAPONS.stream().filter(weapon -> line.contains(weapon.getName().toLowerCase(Locale.ROOT))).max(Comparator.comparing(weapon -> weapon.getName().length())).orElse(null);
	}

	/** "куплю топ д лук", as the player typed it. @return a weapon of the kind and grade that a line wants and this adena buys, or null */
	static Weapon wanted(String line, Player player, int adena)
	{
		final List<String> words = Words.fold(Words.split(line));
		final WeaponType kind = KINDS.entrySet().stream().filter(one -> words.stream().anyMatch(word -> word.startsWith(one.getKey()))).map(Map.Entry::getValue).findFirst().orElse(null);
		final int grade = IntStream.range(0, GRADES.length()).filter(one -> words.contains(GRADES.substring(one, one + 1))).map(one -> one + 1).findFirst().orElse(gradeOf(player));
		return WEAPONS.stream().filter(weapon -> (weapon.getItemType() == kind) && (weapon.getCrystalType().getLevel() == grade) && isAround(weapon, player) && (fair(weapon) <= adena)).max(Comparator.comparing(Weapon::getReferencePrice)).orElse(null);
	}

	/** The least a bot takes for a weapon. More than a shop pays and more than a bot gives, so nobody lives on reselling. */
	static int fair(Weapon weapon)
	{
		return round((int) (weapon.getReferencePrice() * 0.7));
	}

	/** @return the best grade of things a player of this level can wear, as in CrystalType.getLevel() */
	private static int gradeOf(Player player)
	{
		int grade = 0;
		while ((grade < GRADE_LEVELS.length) && (player.getLevel() >= GRADE_LEVELS[grade]))
		{
			grade++;
		}
		return grade;
	}

	/** @return whether people around this player have such a weapon to spare */
	static boolean isAround(Weapon weapon, Player player)
	{
		return weapon.getCrystalType().getLevel() <= gradeOf(player);
	}

	/** @return a weapon this player would like and can pay for with this much adena, or null */
	static Weapon tempting(Player player, int adena)
	{
		final int best = gradeOf(player);
		final Weapon own = player.getActiveWeaponItem();
		final int least = own == null ? 0 : own.getReferencePrice();
		final List<Weapon> better = WEAPONS.stream().filter(weapon -> (weapon.getCrystalType().getLevel() <= best) && (weapon.getReferencePrice() >= least) && (player.getInventory().getItemByItemId(weapon.getId()) == null) && (fair(weapon) <= adena)).toList();
		final List<Weapon> sameKind = better.stream().filter(weapon -> (own != null) && (weapon.getItemType() == own.getItemType()) && (weapon != own)).toList();
		final List<Weapon> choice = sameKind.isEmpty() ? better : sameKind;
		return choice.isEmpty() ? null : choice.get(Rnd.get(choice.size()));
	}

	/** @return the player's most valuable weapon that can be traded, or null */
	static Item bestWeapon(Player player)
	{
		return player.getInventory().getItems().stream().filter(Item::isWeapon).filter(item -> item.isTradeable() && (item.getReferencePrice() >= 10_000)).max(Comparator.comparingInt(Item::getReferencePrice)).orElse(null);
	}

	/** @return a cheaper weapon with the same picture, or null when there is none */
	static Weapon lookAlike(Weapon weapon)
	{
		return WEAPONS.stream().filter(other -> Objects.equals(other.getIcon(), weapon.getIcon()) && ((other.getReferencePrice() * 3) < weapon.getReferencePrice())).findAny().orElse(null);
	}

	static String name(String item, int enchant)
	{
		return enchant > 0 ? item + " +" + enchant : item;
	}

	/** A price between two parts of the usual one, rounded as people round: 1234567 is 1200000. */
	static int price(int usual, double from, double to)
	{
		return round((int) (usual * (from + (Rnd.nextDouble() * (to - from)))));
	}

	static int round(int adena)
	{
		int unit = 1;
		while ((adena / unit) >= 100)
		{
			unit *= 10;
		}
		return (adena / unit) * unit;
	}
}
