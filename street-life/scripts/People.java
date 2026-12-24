package modules.streetlife;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.data.sql.CharInfoTable;
import org.l2jmobius.gameserver.data.sql.ClanTable;
import org.l2jmobius.gameserver.data.xml.BuyListData;
import org.l2jmobius.gameserver.livingpop.BotTraits;
import org.l2jmobius.gameserver.livingpop.ColdBot;
import org.l2jmobius.gameserver.livingpop.LivingLines;
import org.l2jmobius.gameserver.livingpop.LivingPopulationManager;
import org.l2jmobius.gameserver.livingpop.LivingSpeech;
import org.l2jmobius.gameserver.livingpop.LivingTrades;
import org.l2jmobius.gameserver.livingpop.LivingVoice;
import org.l2jmobius.gameserver.livingpop.Relationships;
import org.l2jmobius.gameserver.data.xml.ItemData;
import org.l2jmobius.gameserver.managers.FakePlayerChatManager;
import org.l2jmobius.gameserver.managers.PhantomManager;
import org.l2jmobius.gameserver.model.World;
import org.l2jmobius.gameserver.model.actor.Creature;
import org.l2jmobius.gameserver.model.actor.Npc;
import org.l2jmobius.gameserver.model.actor.Player;
import org.l2jmobius.gameserver.model.actor.enums.player.PlayerClass;
import org.l2jmobius.gameserver.model.actor.instance.Merchant;
import org.l2jmobius.gameserver.model.actor.instance.Teleporter;
import org.l2jmobius.gameserver.model.actor.instance.VillageMaster;
import org.l2jmobius.gameserver.model.actor.instance.Warehouse;
import org.l2jmobius.gameserver.model.clan.Clan;
import org.l2jmobius.gameserver.model.item.ItemTemplate;
import org.l2jmobius.gameserver.model.item.Weapon;
import org.l2jmobius.gameserver.model.item.instance.Item;

/** What a bot truly knows when it talks with a player: about itself, about them, and about the town around. */
final class People
{
	private static final int SOULSHOT = 1835;
	private static final Pattern PRICE = Pattern.compile("skolko|skok|pochem|cena|cenu|price|how much");
	private static final int TOWN_SIZE = 5000;
	private static final int UNITS_IN_STEP = 25;
	private static final String[] SIDES =
	{
		"на восток",
		"на юго-восток",
		"на юг",
		"на юго-запад",
		"на запад",
		"на северо-запад",
		"на север",
		"на северо-восток"
	};
	private static final Pattern PLACE = Pattern.compile("(in|near) (?:the )?(.+)");
	/** What {@link org.l2jmobius.gameserver.livingpop.LivingChat} says about the bot = how it says it. */
	private static final String[][] DOINGS =
	{
		{ "hunting in (.+)", "фармлю {1}" },
		{ "hunting", "качаюсь" },
		{ "in a party.*", "с тобой качаюсь" },
		{ "sitting down.* in (.+)", "сижу в {1}, мп жду" },
		{ "sitting down.*", "сижу, мп жду" },
		{ "reading a Scroll.*", "в город тпаюсь, сумка полная" },
		{ "on the way.*sell.*", "топаю в город лут скинуть" },
		{ "on the way to (.+) to hunt", "бегу в {1}" },
		{ "on the way.*|walking to the gatekeeper.*", "бегу на кач" },
		{ "shopping.*", "затариваюсь в городе" },
		{ "afk.*", "сижу в городе, отдыхаю" },
		{ "back in .*", "в городе, сдох только что" },
		{ "doing your class.*", "профу делаю" },
		{ "learning.*", "скилы учу у мастера" },
		{ "getting the Newbie.*", "бафы у гида беру" },
		{ "handing.*", "камни жрецу сдаю" },
		{ ".*Mammon.*", "к маммону бегу" },
		{ ".*Race Track", "на скачках сижу" },
		{ ".*crafting.*|taking the shots.*", "соски кручу на продажу" },
	};

	private static Map<String, String> _names = new HashMap<>();
	/** "Recipe: *": names with a changing part. */
	private static Map<Pattern, String> _kinds = new LinkedHashMap<>();
	private static Past _past;

	private People()
	{
	}

	static void past(Past past)
	{
		_past = past;
	}

	static void names(Map<String, String> names)
	{
		_names = names;
		_kinds = new LinkedHashMap<>();
		names.keySet().stream().filter(name -> name.contains("*")).forEach(name -> _kinds.put(Pattern.compile(Pattern.quote(name).replace("*", "\\E(.+)\\Q"), Pattern.CASE_INSENSITIVE), names.get(name)));
	}

	/** "Cleric", "Gludio" and "near Dion" as players say them. */
	static String name(String name)
	{
		for (Map.Entry<Pattern, String> kind : _kinds.entrySet())
		{
			final Matcher matcher = kind.getKey().matcher(name);
			if (matcher.matches())
			{
				return kind.getValue().replace("*", name(matcher.group(1)));
			}
		}
		final Matcher at = PLACE.matcher(name);
		return at.matches() ? (at.group(1).equals("in") ? "в " : "возле ") + name(at.group(2)) : _names.getOrDefault(name, name);
	}

	/** @return a bot and the player it talks with, or null when nobody is played by the server under this name */
	static Pair pair(String name, Player player)
	{
		final ColdBot row = LivingPopulationManager.getInstance().botOfCharacter(CharInfoTable.getInstance().getIdByName(name));
		final Player bot = row != null ? PhantomManager.getInstance().livingPopulationPhantoms().get(row.getId()) : World.getInstance().getPlayer(name);
		return (row == null) && ((bot == null) || (bot.getClient() != null) || !PhantomManager.getInstance().isPhantom(bot)) ? null : new Pair(row, bot, player);
	}

	/** One bot that talks with one player. Everything is looked up when it is asked for. */
	static final class Pair
	{
		/** The bot in the world, or null when it lives as a row only. */
		final Player bot;
		final Player player;
		/** What the server knows about its life, or null for a phantom without one (an Olympiad hero in town). */
		private final ColdBot _row;
		private final String _activity;
		private final Relationships.Memory _memory;
		private final List<Past.Deed> _deeds;
		private LivingPopulationManager.Watched _other;
		private ItemTemplate _goods;
		private Set<String> _traits;
		private final Map<String, String> _facts = new HashMap<>();

		private Pair(ColdBot row, Player bot, Player player)
		{
			_row = row;
			this.bot = bot;
			this.player = player;
			final LivingPopulationManager.Watched now = row == null ? null : LivingPopulationManager.getInstance().watched(row.getName());
			_activity = now == null ? "" : now.doing();
			_deeds = _past.of(CharInfoTable.getInstance().getIdByName(name()), player.getObjectId());
			_memory = row == null ? null : row.getRelationships().memory(player.getObjectId(), System.currentTimeMillis());
		}

		long botId()
		{
			return _row == null ? bot.getObjectId() : _row.getId();
		}

		String key()
		{
			return player.getObjectId() + ":" + botId();
		}

		/** Remembers whom the words name, for the {other} blanks. @return whether they name somebody else on this server */
		boolean asksOf(List<String> words)
		{
			_other = words.stream().filter(word -> (word.length() > 3) && !word.equalsIgnoreCase(name()) && !word.equalsIgnoreCase(player.getName())).map(LivingPopulationManager.getInstance()::watched).filter(Objects::nonNull).findFirst().orElse(null);
			return _other != null;
		}

		/** Remembers which thing the line asks the price of, for the {goods} blanks. @return whether it does */
		boolean asksPrice(String line)
		{
			_goods = PRICE.matcher(Lines.latin(line.toLowerCase(Locale.ROOT))).find() ? Goods.thing(LivingSpeech.heard(line).toLowerCase(Locale.ROOT)) : null;
			return _goods != null;
		}

		/** @return whether the bot has a life of its own and can go hunting with somebody */
		boolean canGo()
		{
			return _row != null;
		}

		/** @return the last deed between the two, or an empty string */
		String deed()
		{
			return _deeds.isEmpty() ? "" : _deeds.get(0).what;
		}

		/** @return whether the two did something together, and it was not just now */
		boolean isRested(long ms)
		{
			return !_deeds.isEmpty() && ((System.currentTimeMillis() - _deeds.get(0).at) > ms);
		}

		private String name()
		{
			return _row == null ? bot.getName() : _row.getName();
		}

		private int level()
		{
			return bot == null ? _row.getLevel() : bot.getLevel();
		}

		private PlayerClass playerClass()
		{
			return bot == null ? PlayerClass.getPlayerClass(_row.getClassId()) : bot.getPlayerClass();
		}

		private int clanId()
		{
			return bot == null ? (int) _row.getClanId() : bot.getClanId();
		}

		private BotTraits character()
		{
			final Random random = new Random(botId());
			return _row != null ? _row.getTraits() : new BotTraits(30 + random.nextInt(40), 50, 50, 30 + random.nextInt(40), 50);
		}

		boolean isNear()
		{
			return (bot != null) && (bot.calculateDistance3D(player) < 1200);
		}

		/** @return whether both are in the same town or on the same ground, too far apart to see each other */
		private boolean isAround()
		{
			return (bot != null) && !isNear() && (bot.calculateDistance2D(player) < TOWN_SIZE);
		}

		LivingVoice.Mood mood()
		{
			return LivingVoice.mood(_memory);
		}

		/** The words of the first column in data/talk.txt that hold now. */
		Set<String> traits()
		{
			if (_traits != null)
			{
				return _traits;
			}
			final BotTraits character = character();
			final Set<String> traits = new HashSet<>(LivingLines.styles(character));
			add(traits, character.greed() >= 58, "greedy");
			add(traits, (character.greed() <= 45) && (character.sociability() >= 50), "generous");
			add(traits, character.greed() <= 65, "scroll"); // carries a resurrection scroll for others
			switch (mood())
			{
				case NEW:
					traits.add("new");
					break;
				case FRIENDLY:
					traits.add("friend");
					traits.add("met");
					break;
				case COLD:
					traits.add("cold");
					break;
				case HOSTILE:
					traits.add("hostile");
					break;
				default:
					traits.add("met");
			}
			_deeds.forEach(deed -> traits.add(deed.what));
			add(traits, _deeds.isEmpty(), "nodeed");
			if (!_deeds.isEmpty())
			{
				traits.remove("new"); // the server remembers talks and parties, but no deals
			}
			if (traits.contains("robbed")) // a cheat does not thank for the way it was shown before
			{
				_deeds.stream().filter(deed -> !deed.what.equals("robbed")).forEach(deed -> traits.remove(deed.what));
			}
			add(traits, (_memory != null) && (_memory.parties() > 0), "partied");
			add(traits, (_memory != null) && (_memory.resurrections() > 0), "raised");
			final int gap = level() - player.getLevel();
			traits.add(gap >= 5 ? "older" : gap <= -5 ? "younger" : "equal");
			add(traits, player.isDead(), "fallen");
			final boolean peace = player.isInsideZone(org.l2jmobius.gameserver.model.zone.ZoneId.PEACE);
			add(traits, peace, "peace");
			final boolean danger = !peace && !player.isDead() && (player.isInCombat() || (player.getCurrentHpPercent() < 50));
			add(traits, danger, "danger");
			add(traits, danger && (player.getCurrentHpPercent() < 60), "losing");
			add(traits, (bot != null) && player.getFriendList().contains(bot.getObjectId()), "listed");
			traits.add(isNear() ? "near" : isAround() ? "around" : "far");
			final boolean mate = (bot != null) && bot.isInParty() && (bot.getParty() == player.getParty());
			traits.add(mate ? "party" : (bot != null) && bot.isInParty() ? "taken" : "alone");
			add(traits, (bot != null) && !mate && bot.isInParty() && (character.loyalty() <= 65) && bot.getParty().getMembers().stream().allMatch(PhantomManager.getInstance()::isLivingPopulation), "loose");
			add(traits, (bot != null) && bot.isInCombat(), "fighting");
			add(traits, (bot != null) && player.isDead() && LivingTrades.staged(bot.getObjectId()), "raising");
			add(traits, _activity.startsWith("hunting") || _activity.startsWith("sitting"), "hunt");
			add(traits, _activity.contains("shopping") || _activity.startsWith("afk"), "town");
			add(traits, (bot != null) && !Kindness.buffsFor(bot, player).isEmpty(), "buffer");
			add(traits, (bot != null) && Kindness.knowsBuffs(bot, player), "support");
			add(traits, (bot != null) && Kindness.canResurrect(bot), "healer");
			add(traits, (bot != null) && (playerClass().getId() >= 53) && (playerClass().getId() <= 57), "crafter");
			traits.add(clanId() > 0 ? "clan" : "noclan");
			add(traits, npc("gk") == null, "lost");
			add(traits, _row == null, "busy");
			final int hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
			traits.add(hour < 6 ? "night" : hour < 11 ? "morning" : hour < 18 ? "day" : "evening");
			_traits = traits;
			return traits;
		}

		void know(String name, String value)
		{
			_facts.put(name, value);
		}

		String fact(String name)
		{
			return _facts.computeIfAbsent(name, this::look);
		}

		private String look(String name)
		{
			switch (name)
			{
				case "me":
					return name();
				case "player":
					return player.getName();
				case "level":
					return String.valueOf(level());
				case "nextlevel":
					return String.valueOf(level() + 1);
				case "plevel":
					return String.valueOf(player.getLevel());
				case "class":
					return traits().contains(Talk.ENGLISH) ? playerClass().name().replace('_', ' ').toLowerCase(Locale.ROOT) : className(playerClass());
				case "pclass":
					return className(player.getPlayerClass());
				case "race":
					return People.name(title(playerClass().getRace().name()));
				case "clan":
					final Clan clan = ClanTable.getInstance().getClan(clanId());
					return clan == null ? null : clan.getName();
				case "backwards":
					return new StringBuilder(name()).reverse().toString().toLowerCase(Locale.ROOT);
				case "time":
					return LocalTime.now().format(DateTimeFormatter.ofPattern("H:mm"));
				case "year":
					return String.valueOf(LocalDate.now().getYear());
				case "pcolor":
					return player.getKarma() > 0 ? "красный" : player.getPvpFlag() > 0 ? "фиолетовый" : "белый";
				case "weekday":
					return LocalDate.now().getDayOfWeek().getDisplayName(TextStyle.FULL, new Locale("ru"));
				case "clanlevel":
					return bot == null || bot.getClan() == null ? null : String.valueOf(bot.getClan().getLevel());
				case "leader":
					final Clan own = ClanTable.getInstance().getClan(clanId());
					return own == null ? null : own.getLeaderName();
				case "doing":
					return doing();
				case "zone":
					final Matcher zone = Pattern.compile("(?:hunting|pulls) in (.+)|on the way to (.+) to hunt").matcher(_activity);
					return zone.find() ? zone.group(1) != null ? zone.group(1) : zone.group(2) : null;
				case "place":
					return People.name(bot == null ? FakePlayerChatManager.nearestLocation(_row.getX(), _row.getY()) : FakePlayerChatManager.nearestLocation(bot));
				case "weapon":
					return weapon(bot);
				case "pweapon":
					return weapon(player);
				case "nextgear":
					final Weapon wish = Goods.tempting(player, Integer.MAX_VALUE);
					return wish == null ? null : wish.getName();
				case "goods":
					return People.name(_goods.getName());
				case "goods.price":
					return Lines.price(Goods.round((int) (_goods.getReferencePrice() * 0.9)));
				case "other":
					return _other.name();
				case "other.level":
					return String.valueOf(_other.level());
				case "other.place":
					return People.name(FakePlayerChatManager.nearestLocation(_other.x(), _other.y()));
				case "other.class":
					return People.pair(_other.name(), player).fact("class");
				case "side":
					return isAround() ? side(bot) : null;
				case "spot":
				case "spot2":
					final List<String> spots = LivingPopulationManager.getInstance().busyGrounds(player.getLevel(), player.getX(), player.getY());
					final int at = name.equals("spot") ? 0 : 1;
					return spots.size() > at ? spots.get(at) : null;
				default:
					if (name.startsWith("thing.") || name.startsWith("when."))
					{
						final Past.Deed deed = _deeds.stream().filter(one -> name.endsWith("." + one.what)).findFirst().orElse(null);
						return deed == null ? null : name.startsWith("when.") ? when(deed.at) : deed.thing;
					}
					final Npc npc = name.startsWith("way.") ? npc(name.substring(4)) : null;
					return npc == null ? null : way(npc);
			}
		}

		private static String when(long at)
		{
			final long days = ChronoUnit.DAYS.between(LocalDateTime.ofInstant(Instant.ofEpochMilli(at), ZoneId.systemDefault()).toLocalDate(), LocalDate.now());
			return days == 0 ? (System.currentTimeMillis() - at) < 3600_000L ? "только что" : "сегодня" : days == 1 ? "вчера" : days < 6 ? "на днях" : days < 21 ? "недавно" : "давно еще";
		}

		private String doing()
		{
			if ((bot != null) && bot.isInStoreMode())
			{
				return "торгую";
			}
			if ((bot != null) && bot.isInCombat())
			{
				return "моба бью";
			}
			if (_activity.isEmpty() && bot.isNoble())
			{
				return "олимпа жду";
			}
			for (String[] doing : DOINGS)
			{
				final Matcher matcher = Pattern.compile(doing[0]).matcher(_activity);
				if (matcher.matches())
				{
					return doing[1].contains("{1}") ? doing[1].replace("{1}", matcher.group(1)) : doing[1];
				}
			}
			return "гуляю";
		}

		/** @return who in the player's town sells this or does this, the nearest one */
		Npc npc(String kind)
		{
			final Predicate<Npc> fits;
			switch (kind)
			{
				case "gk":
					fits = Teleporter.class::isInstance;
					break;
				case "wh":
					fits = Warehouse.class::isInstance;
					break;
				case "master":
					fits = VillageMaster.class::isInstance;
					break;
				case "grocery":
					fits = npc -> sells(npc, id -> id == SOULSHOT);
					break;
				case "magic":
					fits = npc -> sells(npc, id -> ItemData.getInstance().getTemplate(id).getName().startsWith("Spellbook"));
					break;
				default:
					fits = npc -> sells(npc, Goods::isWeapon);
			}
			return World.getInstance().getVisibleObjectsInRange(player, Npc.class, TOWN_SIZE).stream().filter(fits).min(Comparator.comparingDouble(player::calculateDistance2D)).orElse(null);
		}

		private String way(Npc npc)
		{
			if (!isNear())
			{
				return People.name(FakePlayerChatManager.nearestLocation(npc)) + ", спроси " + npc.getName();
			}
			return player.calculateDistance2D(npc) < (12 * UNITS_IN_STEP) ? npc.getName() + " рядом с тобой стоит" : side(npc) + ", зовут " + npc.getName();
		}

		/** "на юг от тебя, шагов 40" */
		private String side(Creature goal)
		{
			final double angle = Math.atan2(goal.getY() - player.getY(), goal.getX() - player.getX());
			final int steps = (int) (player.calculateDistance2D(goal) / UNITS_IN_STEP);
			return SIDES[(int) Math.round((angle / (Math.PI / 4)) + 8) % 8] + " от тебя, шагов " + (((steps + 5) / 10) * 10);
		}
	}

	private static void add(Set<String> traits, boolean holds, String trait)
	{
		if (holds)
		{
			traits.add(trait);
		}
	}

	private static boolean sells(Npc npc, Predicate<Integer> thing)
	{
		return (npc instanceof Merchant) && BuyListData.getInstance().getBuyLists().stream().filter(list -> (list.getNpcsAllowed() != null) && list.isNpcAllowed(npc.getId())).anyMatch(list -> list.getProducts().stream().anyMatch(product -> thing.test(product.getItemId())));
	}

	private static String weapon(Player owner)
	{
		final Item weapon = owner == null ? null : owner.getActiveWeaponInstance();
		return weapon == null ? null : Goods.name(weapon.getName(), weapon.getEnchantLevel());
	}

	static String className(PlayerClass playerClass)
	{
		return name(title(playerClass.name()));
	}

	/** "DARK_ELF" is "Dark Elf". */
	private static String title(String constant)
	{
		final List<String> words = new ArrayList<>();
		for (String word : constant.split("_"))
		{
			words.add(word.charAt(0) + word.substring(1).toLowerCase());
		}
		return String.join(" ", words);
	}

	// How this one writes

	private static final String[] SMILES =
	{
		")",
		")",
		")",
		"))",
		"))",
		" :)",
		" =)",
		"",
		""
	};
	private static final String[][] SLANG =
	{
		{ "сейчас", "щас", "ща" },
		{ "щас", "ща", "щас" },
		{ "нормально", "норм", "нормас" },
		{ "что", "че", "чо" },
		{ "вообще", "ваще", "вобще" },
		{ "пожалуйста", "пжл", "плз" },
		{ "спасибо", "спс", "пасиб" },
		{ "только", "тока", "только" },
		{ "сколько", "скока", "сколько" },
		{ "конечно", "канеш", "конечно" },
		{ "привет", "прив", "ку" },
		{ "тебе", "те", "тебе" },
	};

	/** Gives a line the bot's own hand: its smile, its slang, its commas, and now and then a typo. The same bot always writes the same way. A hello and an answer are two rows. */
	static String manner(Pair pair, String line)
	{
		final int rows = line.indexOf('\n');
		if (rows > 0)
		{
			final String hello = manner(pair, line.substring(0, rows));
			return hello + (Character.isLetter(hello.charAt(hello.length() - 1)) ? ". " : " ") + manner(pair, line.substring(rows + 1));
		}
		final Random hand = new Random(pair.botId() * 7919);
		final int look = hand.nextInt(SMILES.length);
		final String smile = SMILES[line.trim().matches("\\)+") ? 0 : look]; // somebody who never smiles still laughs at a joke
		final int slang = hand.nextInt(3);
		final boolean noCommas = hand.nextInt(100) < 45;
		final boolean capital = hand.nextInt(100) < 15;
		final boolean sloppy = hand.nextInt(100) < 35;
		String text = line.replaceAll("(?<![:=(])\\)+", Matcher.quoteReplacement(smile));
		if ((slang > 0) && !pair.traits().contains("polite"))
		{
			for (String[] word : SLANG)
			{
				text = text.replaceAll("(?<![\\p{L}{])" + word[0] + "(?!\\p{L})", word[slang]);
			}
		}
		if (noCommas)
		{
			text = text.replaceAll(",(?= (?:но|а|и|что|если|чтоб|там|где|когда|пока)(?!\\p{L}))", "");
		}
		if (capital && !text.isEmpty())
		{
			text = Character.toUpperCase(text.charAt(0)) + text.substring(1);
		}
		return sloppy && (Rnd.get(100) < 8) ? typo(text) : text;
	}

	/** Swaps two letters in the middle of one long word. */
	private static String typo(String text)
	{
		final Matcher word = Pattern.compile("(?<!\\p{L})[а-я]{6,}(?!\\p{L})").matcher(text);
		if (!word.find())
		{
			return text;
		}
		final int at = word.start() + 1 + Rnd.get(word.group().length() - 3);
		return text.substring(0, at) + text.charAt(at + 1) + text.charAt(at) + text.substring(at + 2);
	}
}
