package modules.streetlife;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.DoubleStream;
import java.util.regex.Pattern;

import org.l2jmobius.commons.util.Rnd;

/** What the bots say (data/lines.txt), and what they make of a player's answer. */
final class Lines
{
	enum Answer
	{
		YES,
		NO,
		OTHER
	}

	private static final String CYRILLIC = "абвгдеёжзийклмнопрстуфхцчшщъыьэюя";
	private static final String[] LATIN = "a b v g d e e zh z i y k l m n o p r s t u f h c ch sh sch  y  e yu ya".split(" ", -1);
	private static final Pattern NO = Pattern.compile("\\b(net|ne|no|nah|nope|otvali|otstan|idi|poshel|nafig|scam|scammer|kidala|razvod|loh)\\b");
	private static final Pattern YES = Pattern.compile("\\+|\\b(da|aga|ugu|ok|okey|davay|davai|go|yes|yep|yeah|sure|kiday|kidai|idet|nado|hochu|beru|prodam|konechno|mozhno|norm|treyd|treid|trade|lan|ladno)\\b");

	private static final Pattern SUM = Pattern.compile("(?<![+\\d.,])(\\d+(?:[.,]\\d+)?) ?(kk|k|m|lyam|tys|mil)?");

	private final Map<String, List<String>> _lines = new HashMap<>();
	private final Map<String, List<String>> _last = new ConcurrentHashMap<>();

	Lines(Path file) throws IOException
	{
		for (String line : Files.readAllLines(file))
		{
			final int bar = line.indexOf('|');
			if (!line.startsWith("#") && (bar > 0))
			{
				_lines.computeIfAbsent(line.substring(0, bar).trim(), key -> new ArrayList<>()).add(line.substring(bar + 1).trim());
			}
		}
	}

	/** @param blanks pairs: the blank's name, its value */
	String pick(String moment, String... blanks)
	{
		final List<String> choice = _lines.get(moment);
		if (choice == null)
		{
			throw new IllegalArgumentException("no lines for " + moment + " in data/lines.txt");
		}
		final List<String> last = _last.computeIfAbsent(moment, key -> new CopyOnWriteArrayList<>());
		final List<String> fresh = choice.stream().filter(one -> !last.contains(one)).toList();
		String line = fresh.isEmpty() ? choice.get(0) : fresh.get(Rnd.get(fresh.size()));
		last.add(line);
		if (last.size() > (choice.size() / 2)) // the same words come back only after half of the others
		{
			last.remove(0);
		}
		for (int i = 0; i < blanks.length; i += 2)
		{
			line = line.replace("{" + blanks[i] + "}", blanks[i + 1]);
		}
		return line;
	}

	/** Reads "да", "ok", "давай", "net" and the like, in either alphabet. */
	static Answer read(String text)
	{
		final String line = latin(text.toLowerCase(Locale.ROOT));
		return NO.matcher(line).find() ? Answer.NO : YES.matcher(line).find() ? Answer.YES : Answer.OTHER;
	}

	/** Reads the sum in "давай за 30к", "1.2кк" or just "30" when the talk is about 34к. @return 0 when no sum is named */
	static int adena(String text, int about)
	{
		final Matcher sum = SUM.matcher(latin(text.toLowerCase(Locale.ROOT)));
		double number = 0;
		while (sum.find())
		{
			number = Double.parseDouble(sum.group(1).replace(',', '.'));
			if (sum.group(2) != null)
			{
				return (int) (number * (sum.group(2).equals("k") || sum.group(2).equals("tys") ? 1_000 : 1_000_000));
			}
		}
		if (number == 0)
		{
			return 0;
		}
		final double plain = number;
		final double close = DoubleStream.of(plain, plain * 1_000, plain * 1_000_000).boxed().min(Comparator.comparingDouble(one -> Math.abs(Math.log(one / about)))).get();
		final double apart = text.trim().contains(" ") ? 4 : 20; // "100" alone is an offer, in a sentence it may be anything
		return ((close * apart) < about) || (close > (about * apart)) ? 0 : (int) close;
	}

	static String latin(String text)
	{
		final StringBuilder result = new StringBuilder();
		for (char letter : text.toCharArray())
		{
			final int at = CYRILLIC.indexOf(Character.toLowerCase(letter));
			final String latin = at < 0 ? String.valueOf(letter) : LATIN[at];
			result.append(Character.isUpperCase(letter) && !latin.isEmpty() ? Character.toUpperCase(latin.charAt(0)) + latin.substring(1) : latin);
		}
		return result.toString();
	}

	/** 1500000 as players write it: 1.5кк. */
	static String price(int adena)
	{
		return adena >= 1_000_000 ? number(adena / 1_000_000.0) + "кк" : adena >= 1_000 ? number(adena / 1_000.0) + "к" : String.valueOf(adena);
	}

	private static String number(double value)
	{
		return String.format(Locale.ROOT, value < 10 ? "%.1f" : "%.0f", value).replace(".0", "");
	}
}
