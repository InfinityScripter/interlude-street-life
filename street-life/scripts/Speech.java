package modules.streetlife;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.livingpop.LivingSpeech;
import org.l2jmobius.gameserver.managers.FakePlayerChatManager;
import org.l2jmobius.gameserver.model.World;
import org.l2jmobius.gameserver.model.actor.Player;

/** The bots' voice: answers players through {@link Talk}, puts the server's English lines into Russian, and players' Russian into the words the server reads. */
final class Speech implements LivingSpeech.Voice
{
	private static final Set<String> TALKS = Set.of("WHISPER", "FRIEND", "PARTY");
	private static final Pattern RUSSIAN = Pattern.compile("[а-яёА-ЯЁ]");
	/** Words that Russians typing in Latin letters do not use. */
	private static final Pattern ENGLISH = Pattern.compile("(?i)\\b(you|hey|man|dont|does|did|was|will|she|they|we|here|now|too|but|much|many|more|im|ur|the|me|my|is|are|want|wanna|any|anyone|where|what|how|who|need|follow|hold|lets|can|come|invite|party|buff|heal|attack|assist|with|for|from|only|very|have|this|that|sorry|thank|thanks|hello|buy|sell|and|not|there|why|when|good|please)\\b");

	/** Fields of talk where "сколько стоит" is not about what a bot sells or buys. */
	private static final Set<String> NOT_FOR_SALE = Set.of("travel", "buff", "class", "hunt", "raid", "quest", "clan", "siege", "bot", "job", "life");
	private static final String LOOKING = "looking for party";
	private static final Pattern OWN_LEVEL = Pattern.compile("\\b[1-8]?\\d\\b");

	private final Talk _talk;
	private final boolean _latin;
	private final Logger _log;
	/** The server's line = the ways to say it. */
	private final Map<Pattern, String[]> _said = new LinkedHashMap<>();
	private final Map<Words.Phrase, String> _heard = new LinkedHashMap<>();
	private final Set<String> _unknown = ConcurrentHashMap.newKeySet();

	Speech(Path data, Talk talk, boolean latin, Logger log) throws IOException
	{
		_talk = talk;
		_latin = latin;
		_log = log;
		for (String[] pair : pairs(data.resolve("said.txt")))
		{
			_said.put(Pattern.compile("(?:" + pair[0] + ")", Pattern.CASE_INSENSITIVE), pair[1].split("\\s*\\|\\s*"));
		}
		for (String[] pair : pairs(data.resolve("heard.txt")))
		{
			Words.phrases(pair[0]).forEach(phrase -> _heard.put(phrase, pair[1]));
		}
		final Map<String, String> names = new HashMap<>();
		pairs(data.resolve("names.txt")).forEach(pair -> names.put(pair[0], pair[1]));
		People.names(names);
	}

	private static List<String[]> pairs(Path file) throws IOException
	{
		final List<String[]> pairs = new ArrayList<>();
		for (String line : Files.readAllLines(file))
		{
			final int equals = line.lastIndexOf(" = ");
			if (!line.startsWith("#") && (equals > 0))
			{
				pairs.add(new String[]
				{
					line.substring(0, equals).trim(),
					line.substring(equals + 3).trim()
				});
			}
		}
		return pairs;
	}

	@Override
	public String answer(LivingSpeech.Ask ask)
	{
		final Player player = World.getInstance().getPlayer(ask.player());
		if (ask.mode().equals("LIVINGTRADE") && ask.kind().equals("AD"))
		{
			return "ad"; // not a real ad, so the server writes a plain one from the facts
		}
		final People.Pair pair = TALKS.contains(ask.mode()) && (player != null) ? People.pair(ask.bot(), player) : null;
		if (pair == null)
		{
			return null; // the server has its own words for the rest: shouts, ads, party news
		}
		if (ask.body().equals(FakePlayerChatManager.PARTY_OFFER_OPEN))
		{
			return _talk.opens(pair, "?offer");
		}
		if (ask.body().equals(FakePlayerChatManager.INVITE_OUT_OF_BLUE))
		{
			return _talk.opens(pair, "?inviteblue");
		}
		final String line = _talk.answer(pair, ask.body());
		return line.isEmpty() ? LivingSpeech.SILENCE : line;
	}

	/** @param before whether they spoke English a moment ago */
	static boolean isEnglish(String line, boolean before)
	{
		return !RUSSIAN.matcher(line).find() && (before || ENGLISH.matcher(line).find());
	}

	@Override
	public String heard(String line)
	{
		if (isEnglish(line, false))
		{
			return line;
		}
		final List<String> typed = Words.split(line);
		final List<String> words = Words.fold(typed);
		final StringBuilder english = new StringBuilder();
		int at = 0;
		while (at < words.size())
		{
			String meaning = null;
			int end = at + 1;
			for (Map.Entry<Words.Phrase, String> phrase : _heard.entrySet())
			{
				final int last = phrase.getKey().end(words, at);
				if ((last > end) || ((last == end) && (meaning == null)))
				{
					meaning = phrase.getValue();
					end = last;
				}
			}
			final String word = meaning == null ? Lines.latin(typed.get(at)) : meaning;
			english.append((at == 0) || word.matches("[?!.,;]") ? "" : " ").append(word);
			at = end;
		}
		final Matcher level = OWN_LEVEL.matcher(english);
		return english.indexOf(LOOKING) < 0 ? english.toString() : LOOKING + (level.find() ? " lvl " + level.group() : ""); // "ищу пати, 25 глад": their own class is not a wish
	}

	@Override
	public boolean isElse(String line)
	{
		return NOT_FOR_SALE.stream().anyMatch(field -> _talk.isOf(line, field));
	}

	@Override
	public String said(String line)
	{
		final String russian = RUSSIAN.matcher(line).find() ? line : translate(line);
		return _latin ? Lines.latin(russian) : russian;
	}

	private String translate(String line)
	{
		for (Map.Entry<Pattern, String[]> known : _said.entrySet())
		{
			final Matcher matcher = known.getKey().matcher(line);
			if (matcher.matches())
			{
				String text = known.getValue()[Rnd.get(known.getValue().length)];
				int blank = 1;
				for (int group = 1; group <= matcher.groupCount(); group++)
				{
					if (matcher.group(group) != null)
					{
						text = text.replace("{" + blank++ + "}", People.name(matcher.group(group)));
					}
				}
				return text;
			}
		}
		if (line.matches(".*[A-Za-z].*") && (_unknown.size() < 300) && _unknown.add(line.replaceAll("\\d+", "#")))
		{
			_log.info("street-life: no Russian for \"" + line + "\"");
		}
		return line;
	}
}
