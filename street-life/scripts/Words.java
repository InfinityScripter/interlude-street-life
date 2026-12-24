package modules.streetlife;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Reads words as players type them: in Russian or English letters ("привет", "privet", "prived"), and finds phrases in a line. */
final class Words
{
	private static final Pattern TOKEN = Pattern.compile("\\d+[.,]\\d+\\p{L}*|\\d+\\+|[\\p{L}\\p{N}_'`-]+|\\+\\d*|[?!.,;]");
	private static final Pattern NOUN = Pattern.compile("[а-яё]{5,14}");
	/** Endings of verbs, adjectives and adverbs, and small words. */
	private static final Pattern NOT_A_NOUN = Pattern.compile(".*(?:[тч]ь|ться|[еёи]шь?|[еиуюая]т|[аияуе]ла?|[аияуе]л[ио]|нул[аи]?|сь|ся|[аеиоу]й|но|го|му|ых|их|ым|им|ая|яя|ое|ее|ые|ие|ую|юю|[аеиу]ю|ски|ан[ао]?|ен[ао]?|ше|йте|ом|ем|ами|ями)|когда|тогда|всегда|никогда|иногда|также|чтобы|чтоли|чтото|больше|меньше|завтра|вчера|потом|сейчас|опять|тебя|тебе|меня|почти|теперь|самому|никак|своими?|перед|после|через|вроде|просто|вообще|очень|сразу|снова|среди|возле|около|против|такие?|какие?|кстати|короче|кароче|блин|спасибо|привет|прикинь|серьезно");
	private static final int GAP = 3;
	private static final int LONG_WORD = 6;

	/** "как .. дела*": plain words, a word with any ending, and a gap of up to three words. */
	static final class Phrase
	{
		private final List<String> _words;
		final int weight;

		private Phrase(String text)
		{
			_words = Pattern.compile("\\s+").splitAsStream(text.trim()).map(word -> word.equals("..") ? word : word.endsWith("*") ? fold(word.substring(0, word.length() - 1)) + "*" : fold(word)).collect(Collectors.toList());
			weight = _words.stream().mapToInt(word -> word.equals("..") ? 0 : word.replace("*", "").length() + 1).sum();
		}

		/** @return where the phrase that starts at this word ends, or -1 when it is not there */
		int end(List<String> line, int from)
		{
			return end(line, from, 0, false);
		}

		/** The same for a line typed in a hurry: long words may have one wrong letter. */
		boolean isAlmostIn(List<String> line, int from)
		{
			return end(line, from, 0, true) >= 0;
		}

		private int end(List<String> line, int at, int index, boolean hurry)
		{
			if (index == _words.size())
			{
				return at;
			}
			final String word = _words.get(index);
			if (word.equals(".."))
			{
				for (int skip = 0; skip <= GAP; skip++)
				{
					final int end = (at + skip) > line.size() ? -1 : end(line, at + skip, index + 1, hurry);
					if (end >= 0)
					{
						return end;
					}
				}
				return -1;
			}
			return (at < line.size()) && fits(word, line.get(at), hurry) ? end(line, at + 1, index + 1, hurry) : -1;
		}

		private static boolean fits(String word, String typed, boolean hurry)
		{
			final boolean open = word.endsWith("*");
			final String known = open ? word.substring(0, word.length() - 1) : word;
			if (open ? typed.startsWith(known) : typed.equals(known))
			{
				return true;
			}
			if (!hurry || (known.length() < LONG_WORD))
			{
				return false;
			}
			for (int length = known.length() - 1; open && (length <= Math.min(typed.length(), known.length() + 1)); length++)
			{
				if (isTypo(known, typed.substring(0, length)))
				{
					return true;
				}
			}
			return !open && isTypo(known, typed);
		}
	}

	private Words()
	{
	}

	/** @return whether the words differ by one letter: a wrong, a missing, an extra one, or two swapped; the first and the last are right, another end is another word */
	private static boolean isTypo(String word, String typed)
	{
		int from = 0;
		while ((from < word.length()) && (from < typed.length()) && (word.charAt(from) == typed.charAt(from)))
		{
			from++;
		}
		int end = word.length();
		int typedEnd = typed.length();
		while ((end > from) && (typedEnd > from) && (word.charAt(end - 1) == typed.charAt(typedEnd - 1)))
		{
			end--;
			typedEnd--;
		}
		final String wrong = word.substring(from, end);
		final String instead = typed.substring(from, typedEnd);
		return (from > 0) && (end < word.length()) && (((wrong.length() <= 1) && (instead.length() <= 1)) || ((wrong.length() == 2) && new StringBuilder(wrong).reverse().toString().equals(instead)));
	}

	static List<Phrase> phrases(String text)
	{
		return Pattern.compile("\\|").splitAsStream(text).filter(phrase -> !phrase.trim().isEmpty()).map(Phrase::new).collect(Collectors.toList());
	}

	/** @return the words, numbers and marks of a line, as they were typed */
	static List<String> split(String line)
	{
		final List<String> tokens = new ArrayList<>();
		final Matcher matcher = TOKEN.matcher(line);
		while (matcher.find())
		{
			tokens.add(matcher.group());
		}
		return tokens;
	}

	/** @return the thing a line is about, as it was typed, or an empty string: "татушки уже набил?" is about "татушки" */
	static String subject(String line)
	{
		return split(line.toLowerCase(Locale.ROOT)).stream().filter(word -> NOUN.matcher(word).matches() && !NOT_A_NOUN.matcher(word).matches()).max(Comparator.comparingInt(String::length)).orElse("");
	}

	static List<String> fold(List<String> tokens)
	{
		return tokens.stream().map(Words::fold).collect(Collectors.toList());
	}

	/** One spelling for all the ways to type a word: "что", "chto", "4to" and "shto" are the same. */
	static String fold(String word)
	{
		return Lines.latin(word.toLowerCase(Locale.ROOT)).replaceAll("['`_-]", "") //
			.replaceAll("^([tmv])i$", "$1y").replaceAll("^4(?=[a-z])", "ch").replace("shto", "chto").replaceAll("shch|sch", "sh").replace("kh", "h").replaceAll("x(?=[aeiouy])", "h") //
			.replaceAll("ts|tz", "c").replace('w', 'v').replaceAll("(?<=[aeiou])j", "y").replaceAll("(?<!z)j", "zh").replaceAll("yu|iu", "u").replaceAll("yo|ye", "e").replaceAll("(?<=[aeou])i", "y") //
			.replaceAll("(.)\\1+", "$1");
	}
}
