package modules.streetlife;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.l2jmobius.commons.util.Rnd;
import org.l2jmobius.gameserver.livingpop.LivingSpeech;

/** Finds what a player's line is about and picks the bot's answer from data/talk.txt. Remembers each talk, so an answer is not said twice. */
final class Talk
{
	/** What a chosen answer does besides being said: "!guide:gk" in the data. */
	interface Deeds
	{
		boolean can(String deed, People.Pair pair);

		void run(String deed, People.Pair pair);
	}

	private static final class Answer
	{
		final List<String> fits;
		final String text;
		final String asks;
		final String deed;

		Answer(String fits, String line)
		{
			this.fits = Arrays.asList(fits.trim().split("\\s+"));
			final Matcher mark = Pattern.compile("([>!])([\\w:]+)").matcher(line);
			String asked = null;
			String done = null;
			while (mark.find())
			{
				if (mark.group(1).equals(">"))
				{
					asked = mark.group(2);
				}
				else
				{
					done = mark.group(2);
				}
			}
			asks = asked;
			deed = done;
			text = mark.replaceAll("").trim();
		}

		/** "-buffer" fits everybody but a buffer. */
		boolean isFor(Set<String> facts)
		{
			return fits.stream().allMatch(fit -> fit.startsWith("-") ? !facts.contains(fit.substring(1)) : facts.contains(fit));
		}
	}

	private static final class Topic
	{
		final String name;
		final boolean weak;
		final boolean fixed;
		/** What players say next in a talk of its field, from next.txt: "hunt/а там народу много". */
		final boolean next;
		final List<Words.Phrase> phrases;
		final List<Answer> answers = new ArrayList<>();

		/** @return how surely the words are about this topic by its phrases alone */
		private double worth(List<String> words)
		{
			double worth = 0;
			final int whole = words.size() - (words.lastIndexOf("?") == (words.size() - 1) ? 1 : 0); // "ты как?" is all of "ты как"
			for (Words.Phrase phrase : phrases)
			{
				if (IntStream.range(0, words.size()).anyMatch(from -> phrase.end(words, from) >= 0))
				{
					worth = Math.max(worth, weak ? phrase.weight : name.startsWith(DEAL) ? SURE + ALIKE : phrase.end(words, 0) >= whole ? SURE : PHRASE);
				}
				else if (!weak && !name.startsWith(DEAL) && IntStream.range(0, words.size()).anyMatch(from -> phrase.isAlmostIn(words, from))) // "где качатся", "прафа": typed in a hurry
				{
					worth = Math.max(worth, HURRY);
				}
			}
			return worth;
		}

		Topic(String name, String phrases)
		{
			weak = name.startsWith("~");
			fixed = name.startsWith("=");
			next = name.contains(NEXT_IN);
			this.name = weak || fixed ? name.substring(1) : name;
			this.phrases = Words.phrases(phrases);
		}
	}

	/** One player's talk with one bot. */
	private static final class Chat
	{
		long at;
		String asked;
		/** The first word of the player's line. */
		String heard = "";
		String last;
		/** What the talk has been about lately: "raid". */
		String field;
		boolean english;
		int count;
		int rude;
		long ignoredUntil;
		/** How often the player has said each line. */
		final Map<String, Integer> lines = new HashMap<>();
		boolean again;
		final Deque<String> said = new ArrayDeque<>();
	}

	/** Topics that make sense only while the bot offers a deal. */
	private static final String DEAL = "deal.";
	private static final String NEXT_IN = "/";
	/** Topic of the lines that belong to other fields. */
	private static final String ELSEWHERE = "";
	/** Where the player is or lies: an answer made for it comes before all the others. */
	private static final Set<String> PLACES = Set.of("fallen", "danger", "losing", "peace");
	private static final String SILENCE = "";
	private static final String AT_LEVEL = "at";
	private static final String YES = "yes";
	private static final String NO = "no";
	static final String ENGLISH = "english";
	private static final long BREAK_MS = 20 * 60_000L;
	private static final long IGNORE_MS = 30 * 60_000L;
	private static final long KEEP_MS = 24 * 3600_000L;
	private static final int SAID_KEPT = 40;
	private static final long LATELY_MS = 5 * 60_000L;
	/** How surely a line is about a topic: PHRASE by its phrases, HURRY by phrases with typos, a "~" topic by the letters of its phrase; examples add up to twice ALIKE. Below ENOUGH it is about nothing known. */
	private static final int PHRASE = 60;
	private static final int HURRY = 30;
	private static final int ALIKE = 100;
	private static final int SURE = 100;
	private static final int ENOUGH = 100;
	/** So much surer is a topic that goes on with the talk. */
	private static final int NEXT = 15;
	/** So many lines of other fields against one of its own a field learns. */
	private static final int OTHERS = 1;
	private static final double HALF = 0.5;
	/** Topics of a bare question ("а где?", "почему"): about the last thing they spoke of, or about anything. */
	private static final Set<String> QUESTIONS = Set.of("why", "can", "where?", "when", "howmany", "who?", "how?", "which", "need", "solo?", "far?");
	private static final Set<String> ASKS = Set.of("?question", "?yesno", "?you");
	/** "5кк", "ну 500", "200 штук" */
	private static final Pattern SUM = Pattern.compile("\\s*(?:[\\p{L}]+ )?\\d+ ?(?:к+|k+|шт\\p{L}*|sht\\p{L}*|%|лвл|lvl)?[ ?!.)]*(?:норм|norm|идет|пойдет|ок|ok)?[ ?!.)]*", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
	private static final Pattern MATHS = Pattern.compile("(\\d{1,4}) ?([-+*xх]) ?(\\d{1,4})(?!\\d)");
	private static final Pattern LEVEL = Pattern.compile("(?<![\\d+])[2-8]\\d(?![\\dкk%])");
	private static final Pattern ASKS_SUM = Pattern.compile("скол|скок|буд|счит|skol|skok|bud|=");
	private static final Pattern WORD = Pattern.compile("(?:напиши|скажи|napishi|skazhi)(?: слово| slovo)? ([\\p{L}\\d]{3,20})(?: задом.*| наоборот| zadom.*| naoborot)?\\s*$");
	private static final Pattern BACKWARDS = Pattern.compile("задом|наоборот|zadom|naoborot");
	private static final Pattern BLANK = Pattern.compile("\\{([\\w.]+)\\}");
	private static final Pattern CLAUSES = Pattern.compile("[.!,;]");
	private static final Set<String> QUESTION_WORDS = new HashSet<>(Words.fold(Words.split("кто кого кому кем где куда откуда когда почему зачем сколько как какой какая какие какое чей можно who where when why how what")));
	private static final Set<String> YESNO_WORDS = new HashSet<>(Words.fold(Words.split("? есть ли разве неужели нужен нужна нужно is are do can have")));
	private static final Set<String> YOU_WORDS = new HashSet<>(Words.fold(Words.split("ты тебя тебе твой твоя твое твои тобой you your")));
	private static final Set<String> I_WORDS = new HashSet<>(Words.fold(Words.split("я мне меня мной мой моя мое мои мы нас нам i my me")));
	private static final Set<String> INVITE_WORDS = new HashSet<>(Words.fold(Words.split("го давай пошли пойдем айда погнали lets")));
	/** Fits that only add a way to say it. Any other makes the answer the closest one. */
	private static final Set<String> STYLES = Set.of("any", "warm", "quiet", "blunt", "polite", "greedy", "generous", "night", "morning", "day", "evening", "town", "hunt");

	private final Map<String, Topic> _topics = new LinkedHashMap<>();
	/** What each topic belongs to: "epic" to "raid". Lines that only go on with the talk are answered by this. */
	private final Map<String, String> _fields = new HashMap<>();
	private final Map<String, Chat> _chats = new ConcurrentHashMap<>();
	/** What any bot has said a moment ago: two neighbours do not say the same. */
	private final Map<String, Long> _lately = new ConcurrentHashMap<>();
	private final Examples _examples;
	/** By field: what players say next there. */
	private final Map<String, Examples> _next = new HashMap<>();
	private final Deeds _deeds;

	Talk(Path file, Path examples, Deeds deeds) throws IOException
	{
		_deeds = deeds;
		final List<String[]> phrases = new ArrayList<>();
		Topic topic = null;
		for (String line : Files.readAllLines(file))
		{
			final int bar = line.indexOf('|');
			if (line.startsWith("@"))
			{
				final String name = line.substring(1, bar < 0 ? line.length() : bar).trim();
				topic = new Topic(name, bar < 0 ? "" : line.substring(bar + 1));
				_topics.put(topic.name, topic);
				final String about = topic.name;
				Stream.of(line.substring(bar < 0 ? line.length() : bar).split("\\|")).map(phrase -> phrase.replaceAll("\\.\\.|\\*", "").trim()).filter(phrase -> !phrase.isEmpty()).forEach(phrase -> phrases.add(new String[]
				{
					about,
					phrase
				}));
			}
			else if (line.startsWith("="))
			{
				final String[] field = line.substring(1).split(":");
				Stream.of(field[1].trim().split(" ")).forEach(name -> _fields.put(name, field[0].trim()));
			}
			else if (!line.startsWith("#") && (bar > 0) && (topic != null))
			{
				topic.answers.add(new Answer(line.substring(0, bar), line.substring(bar + 1)));
			}
		}
		final List<String[]> said = Examples.read(examples);
		_examples = new Examples(said, phrases);
		readNext(file.resolveSibling("next.txt"), said);
	}

	/** The words of another talk with other deeds. */
	Talk(Talk words, Deeds deeds)
	{
		_deeds = deeds;
		_topics.putAll(words._topics);
		_fields.putAll(words._fields);
		_examples = words._examples;
		_next.putAll(words._next);
	}

	/** Each field learns to tell its own lines from each other and from those of other fields. */
	private void readNext(Path file, List<String[]> elsewhere) throws IOException
	{
		final Map<String, List<String[]>> fields = new LinkedHashMap<>();
		String field = "";
		Topic topic = null;
		for (String line : Files.readAllLines(file))
		{
			final int bar = line.indexOf('|');
			if (line.startsWith("="))
			{
				field = line.substring(1).trim();
			}
			else if (line.startsWith("@"))
			{
				final String[] wordings = line.substring(1).trim().split(" *\\| *");
				topic = new Topic(field + NEXT_IN + wordings[0], "");
				_topics.put(topic.name, topic);
				for (String wording : wordings)
				{
					fields.computeIfAbsent(field, key -> new ArrayList<>()).add(new String[]
					{
						topic.name,
						wording
					});
				}
			}
			else if ((bar > 0) && (topic != null))
			{
				topic.answers.add(new Answer(line.substring(0, bar), line.substring(bar + 1)));
			}
		}
		final Random random = new Random(1);
		fields.forEach((name, lines) ->
		{
			random.ints(lines.size() * OTHERS, 0, elsewhere.size()).mapToObj(elsewhere::get).filter(one -> !name.equals(_fields.get(one[0]))).forEach(one -> lines.add(new String[]
			{
				ELSEWHERE,
				one[1]
			}));
			_next.put(name, new Examples(lines, List.of()));
		});
	}

	/** Starts all the talks anew. */
	void forget()
	{
		_chats.clear();
	}

	/** @return whether the examples are learned, some seconds after the start; the bots talk before it too, only not so well */
	boolean isReady()
	{
		return _examples.isReady();
	}

	/** @return the bot's answer to a player's line, an empty one when it does not want to talk */
	String answer(People.Pair pair, String line)
	{
		final long now = System.currentTimeMillis();
		_chats.values().removeIf(chat -> (now - chat.at) > KEEP_MS);
		final Chat chat = _chats.computeIfAbsent(pair.key(), key -> new Chat());
		synchronized (chat)
		{
			if (now < chat.ignoredUntil)
			{
				return SILENCE;
			}
			final boolean back = (chat.at > 0) && ((now - chat.at) > BREAK_MS);
			final String before = chat.last;
			if (back)
			{
				chat.lines.clear();
				chat.asked = null;
				chat.field = null;
				chat.count = 0;
			}
			chat.at = now;
			chat.count++;
			final List<String> tokens = Words.fold(Words.split(line));
			chat.heard = tokens.isEmpty() ? "" : tokens.get(0);
			chat.again = chat.lines.merge(String.join(" ", tokens), 1, Integer::sum) > 1;
			chat.english = Speech.isEnglish(line, chat.english);
			if (chat.english)
			{
				pair.traits().add(ENGLISH);
			}
			final Matcher level = LEVEL.matcher(line);
			if (level.find() && (Math.abs(Integer.parseInt(level.group()) - pair.player.getLevel()) > 4)) // "где кач на 40?": not about their own level
			{
				pair.traits().add(AT_LEVEL + (Math.min(level.group().charAt(0), '7') - '0') + "0");
			}
			final List<Topic> about = topicsOf(line, pair.traits().contains("deal"), chat.english ? null : chat.field == null ? "smalltalk" : chat.field);
			final Topic main = about.stream().filter(topic -> !topic.weak).findFirst().orElse(null);
			if ((main == null) && _next.containsKey(fieldOf(line)))
			{
				chat.field = fieldOf(line);
			}
			pair.know("word", Words.subject(line));
			String reply;
			if (!pair.traits().contains("deal") && pair.asksPrice(line))
			{
				reply = say(pair, chat, "?goods", Set.of());
			}
			else if ((main == null) && back && (before != null) && _topics.containsKey("?back." + before))
			{
				reply = say(pair, chat, "?back." + before, Set.of());
			}
			else if (((main == null) || main.name.equals("maths") || main.name.equals("sayword")) && isPuzzle(pair, line.toLowerCase(Locale.ROOT)))
			{
				reply = about(pair, chat, _topics.get(pair.fact("sum") != null ? "maths" : "sayword"));
			}
			else if ((main == null) && asks(line, tokens) && about.stream().anyMatch(topic -> QUESTIONS.contains(topic.name)))
			{
				reply = about(pair, chat, about.stream().filter(topic -> QUESTIONS.contains(topic.name)).findFirst().get());
			}
			else if ((main == null) && (chat.asked != null) && !asks(line, tokens) && about.stream().noneMatch(topic -> topic.name.equals("echo") || topic.name.equals("hello")))
			{
				reply = say(pair, chat, ">" + chat.asked, Set.of(kind(tokens, about)));
			}
			else if (main != null)
			{
				final boolean greets = (chat.count == 1) && about.stream().anyMatch(topic -> topic.name.equals("hello"));
				reply = (greets ? brief(pair, chat) + "\n" : "") + about(pair, chat, main);
			}
			else if (about.stream().anyMatch(topic -> topic.name.equals("echo")) && (chat.last != null))
			{
				reply = say(pair, chat, chat.last, Set.of());
			}
			else if (!about.isEmpty() && (about.get(0).name.equals("hello") || (QUESTIONS.contains(about.get(0).name) ? tokens.size() <= 4 : tokens.stream().allMatch(this::isSmall))))
			{
				reply = about(pair, chat, about.get(0));
			}
			else
			{
				reply = say(pair, chat, pair.asksOf(Words.split(line)) ? "?person" : goesOn(chat, vague(line, tokens)), Set.of());
			}
			return People.manner(pair, reply);
		}
	}

	/** "?talk" while they speak of raids is "?talk.raid": any words that fit there are better than any words at all. */
	private String goesOn(Chat chat, String kind)
	{
		final String name = (ASKS.contains(kind) ? "?ask." : kind.equals("?number") ? "?number." : "?talk.") + chat.field;
		return !chat.english && !kind.equals("fun") && !kind.equals("?invite") && _topics.containsKey(name) ? name : (chat.count > 12) && (Rnd.get(3) == 0) ? "?again" : kind;
	}

	/** "как угорелый" at the end of a line is no question */
	private static boolean asks(String line, List<String> tokens)
	{
		return line.contains("?") || tokens.stream().limit(2).anyMatch(QUESTION_WORDS::contains);
	}

	/** @return the topic of answers that fit any line of this kind */
	private static String vague(String line, List<String> tokens)
	{
		if (line.matches("[\\s):(=D-]+"))
		{
			return "fun";
		}
		if (SUM.matcher(line).matches())
		{
			return "?number";
		}
		if (tokens.size() < 2)
		{
			return "?short";
		}
		final boolean asks = asks(line, tokens);
		if (asks && tokens.stream().anyMatch(YOU_WORDS::contains) && (tokens.size() > 2))
		{
			return "?you";
		}
		if (asks && tokens.stream().anyMatch(QUESTION_WORDS::contains))
		{
			return "?question";
		}
		if (tokens.stream().anyMatch(YESNO_WORDS::contains))
		{
			return "?yesno";
		}
		return INVITE_WORDS.contains(tokens.get(0)) ? "?invite" : tokens.stream().anyMatch(I_WORDS::contains) ? "?story" : "?talk";
	}

	/** @return whether the two have talked within this time */
	boolean hasTalked(People.Pair pair, long ms)
	{
		final Chat chat = _chats.get(pair.key());
		return (chat != null) && ((System.currentTimeMillis() - chat.at) < ms);
	}

	/** What the bot says first: an offer to party, a hello to somebody it knows. */
	String opens(People.Pair pair, String topic)
	{
		final Chat chat = _chats.computeIfAbsent(pair.key(), key -> new Chat());
		synchronized (chat)
		{
			chat.at = System.currentTimeMillis();
			return People.manner(pair, say(pair, chat, topic, Set.of()));
		}
	}

	private String about(People.Pair pair, Chat chat, Topic topic)
	{
		if (_topics.containsKey(chat.last + "." + topic.name)) // "а гк где?" - "покажи дорогу": a topic that goes on with the last one
		{
			return say(pair, chat, chat.last + "." + topic.name, Set.of());
		}
		if (topic.name.equals("rude") && (++chat.rude >= 3))
		{
			chat.ignoredUntil = chat.at + IGNORE_MS;
			return say(pair, chat, "?ignored", Set.of());
		}
		if (topic.next)
		{
			chat.field = topic.name.substring(0, topic.name.indexOf(NEXT_IN));
		}
		else if (!topic.weak)
		{
			chat.last = topic.name;
			chat.field = _fields.getOrDefault(topic.name, chat.field);
		}
		return say(pair, chat, chat.again && !topic.weak && !topic.name.equals("rude") && !topic.name.equals("fun") ? "?repeat" : topic.name, Set.of());
	}

	/** "прив" before the real answer. */
	private String brief(People.Pair pair, Chat chat)
	{
		return say(pair, chat, "?hall", Set.of());
	}

	/** "сколько будет 2+2", "напиши слово арбуз": a check whether somebody is there. */
	private static boolean isPuzzle(People.Pair pair, String line)
	{
		final Matcher maths = MATHS.matcher(line);
		final Matcher word = WORD.matcher(line);
		if ((line.length() < 40) && maths.find())
		{
			final int one = Integer.parseInt(maths.group(1));
			final int two = Integer.parseInt(maths.group(3));
			pair.know("sum", String.valueOf(maths.group(2).equals("+") ? one + two : maths.group(2).equals("-") ? one - two : one * two));
			return "+*".contains(maths.group(2)) || ASKS_SUM.matcher(line).find(); // "20-25 лвл" is not a sum
		}
		if (word.find())
		{
			pair.know("word", BACKWARDS.matcher(line).find() ? new StringBuilder(word.group(1)).reverse().toString() : word.group(1));
			return true;
		}
		return false;
	}

	private static String kind(List<String> tokens, List<Topic> about)
	{
		final Set<String> names = about.stream().map(topic -> topic.name).collect(Collectors.toSet());
		return names.contains(NO) ? NO : names.contains(YES) ? YES : tokens.stream().anyMatch(token -> token.matches("\\d{1,2}")) ? "number" : "other";
	}

	/** @return what the line is about, the surest first; a line with two questions has two topics */
	private List<Topic> topicsOf(String line, boolean deal, String field)
	{
		final Map<Topic, Double> found = new LinkedHashMap<>();
		for (String clause : CLAUSES.split(line))
		{
			final List<String> words = Words.fold(Words.split(clause));
			final Map<String, Double> alike = words.stream().allMatch(this::isSmall) ? Map.of() : _examples.topicsOf(clause);
			Topic best = null;
			double sure = 0;
			for (Topic topic : _topics.values())
			{
				if (topic.next || (topic.name.startsWith(DEAL) && !deal))
				{
					continue;
				}
				final double byPhrases = topic.worth(words);
				final double worth = byPhrases + (ALIKE * alike.getOrDefault(topic.name, 0.0)) + ((field != null) && field.equals(_fields.get(topic.name)) ? NEXT : 0);
				if ((worth > sure) && ((worth >= ENOUGH) || (topic.weak && (byPhrases > 0))))
				{
					best = topic;
					sure = worth;
				}
			}
			if (best != null)
			{
				found.merge(best, sure, Math::max);
			}
			// "привет какой лвл" in one breath: the hello is worth saying back
			final Topic hello = _topics.get("hello");
			if ((best != hello) && !words.isEmpty() && hello.phrases.stream().anyMatch(phrase -> phrase.end(words, 0) >= 0))
			{
				found.merge(hello, 1.0, Math::max);
			}
		}
		final List<String> tokens = Words.fold(Words.split(line));
		if (!deal && (field != null) && (asks(line, tokens) || !tokens.stream().allMatch(this::isSmall))) // "да", "привет": nothing to go on with
		{
			Stream.of(field, fieldOf(line)).distinct().filter(_next::containsKey).flatMap(one -> _next.get(one).topicsOf(line).entrySet().stream()).filter(one -> !one.getKey().equals(ELSEWHERE)).max(Map.Entry.comparingByValue()).filter(one -> (one.getValue() * ALIKE) >= ENOUGH).ifPresent(one -> found.put(_topics.get(one.getKey()), one.getValue() * ALIKE));
		}
		return found.entrySet().stream().sorted((a, b) -> Double.compare(b.getValue(), a.getValue())).map(Map.Entry::getKey).collect(Collectors.toList());
	}

	/** @return the field a line belongs to, even when its topic is not clear: "купил сет а он без одной части" is about gear; or an empty string */
	private String fieldOf(String line)
	{
		final Map<String, Double> fields = new HashMap<>();
		_examples.chances(line).forEach((topic, chance) -> fields.merge(_fields.getOrDefault(topic, ELSEWHERE), chance, Double::sum));
		return fields.entrySet().stream().filter(one -> one.getValue() >= HALF).map(Map.Entry::getKey).findFirst().orElse(ELSEWHERE);
	}

	/** "ну да давай": words that are about nothing by themselves */
	private boolean isSmall(String word)
	{
		return (word.length() < 3) || _topics.values().stream().filter(topic -> topic.weak).flatMap(topic -> topic.phrases.stream()).anyMatch(phrase -> phrase.end(List.of(word), 0) >= 0);
	}

	/** @return whether the line asks or tells something the bots have words for, not just "ok" */
	boolean isAboutSomething(String line, boolean deal)
	{
		return line.contains("?") || topicsOf(line, deal, null).stream().anyMatch(topic -> !topic.weak || topic.name.equals("hello"));
	}

	/** @return whether a line said while a deal is offered is about "deal.cheaper", or about any "deal." */
	boolean isAbout(String line, String topic)
	{
		return topicsOf(line, true, null).stream().anyMatch(one -> one.name.startsWith(topic));
	}

	/** @return whether the line belongs to a field of talk: "travel" */
	boolean isOf(String line, String field)
	{
		return topicsOf(line, false, null).stream().anyMatch(topic -> field.equals(_fields.get(topic.name)));
	}

	/** @return which bots can do what the line asks for: a buff, a heal */
	Predicate<People.Pair> whoHelps(String line)
	{
		final List<Answer> deeds = topicsOf(line, false, null).stream().flatMap(topic -> topic.answers.stream()).filter(answer -> answer.deed != null).collect(Collectors.toList());
		return pair -> deeds.stream().anyMatch(answer -> answer.isFor(pair.traits()) && _deeds.can(answer.deed, pair));
	}

	/** The names of the topics of a line, for checks. */
	List<String> about(String line)
	{
		return topicsOf(line, false, null).stream().map(topic -> topic.name).collect(Collectors.toList());
	}

	boolean isHello(String line)
	{
		return topicsOf(line, false, null).stream().allMatch(topic -> topic.name.equals("hello"));
	}

	/** Picks an answer that fits this bot and this moment and was not said yet, and fills it in. */
	private String say(People.Pair pair, Chat chat, String name, Set<String> more)
	{
		final Topic topic = _topics.get(name);
		if (topic == null)
		{
			return say(pair, chat, "?talk", Set.of());
		}
		final Set<String> facts = new HashSet<>(pair.traits());
		facts.addAll(more);
		List<Answer> fitting = topic.answers.stream().filter(answer -> answer.isFor(facts) && ((answer.deed == null) || _deeds.can(answer.deed, pair)) && (!"party".equals(answer.asks) || _deeds.can("offer", pair)) && isFilled(answer.text, pair)).collect(Collectors.toList());
		if (facts.contains(ENGLISH))
		{
			final List<Answer> english = fitting.stream().filter(answer -> answer.fits.contains(ENGLISH)).collect(Collectors.toList());
			if (english.isEmpty() && !name.startsWith("?"))
			{
				return say(pair, chat, "?english", Set.of());
			}
			fitting = english.isEmpty() ? fitting : english;
		}
		if (fitting.isEmpty())
		{
			return name.startsWith("?") ? "" : say(pair, chat, topic.answers.stream().anyMatch(answer -> answer.deed != null) ? "?cannot" : "?talk", Set.of());
		}
		final int closest = fitting.stream().mapToInt(Talk::narrowness).max().getAsInt();
		if (closest > 0) // an answer made for this very case comes first most of the time
		{
			final List<Answer> narrow = fitting.stream().filter(answer -> narrowness(answer) == closest).collect(Collectors.toList());
			fitting = topic.fixed || (closest >= 10) || (Rnd.get(100) < 85) || narrow.get(0).fits.stream().anyMatch(fit -> fit.startsWith(AT_LEVEL)) ? narrow : fitting;
		}
		final long now = System.currentTimeMillis();
		_lately.values().removeIf(at -> (now - at) > LATELY_MS);
		final List<Answer> unsaid = fitting.stream().filter(answer -> !chat.said.contains(answer.text)).collect(Collectors.toList());
		final List<Answer> others = unsaid.stream().filter(answer -> !_lately.containsKey(answer.text) && !Words.fold(Words.split(answer.text)).stream().findFirst().orElse("").equals(chat.heard)).collect(Collectors.toList()); // nobody says "удачи" to "удачи"
		final List<Answer> fresh = others.isEmpty() ? unsaid : others;
		final List<Answer> choice = topic.fixed || fresh.isEmpty() ? fitting : fresh;
		final Answer chosen = choice.get(topic.fixed ? new Random(pair.botId() * 31 + name.hashCode()).nextInt(choice.size()) : Rnd.get(choice.size()));
		_lately.put(chosen.text, now);
		chat.said.addLast(chosen.text);
		if (chat.said.size() > SAID_KEPT)
		{
			chat.said.removeFirst();
		}
		chat.asked = chosen.asks;
		if (chosen.deed != null)
		{
			_deeds.run(chosen.deed, pair);
		}
		final Matcher blank = BLANK.matcher(chosen.text);
		final StringBuffer text = new StringBuffer();
		while (blank.find())
		{
			blank.appendReplacement(text, Matcher.quoteReplacement(pair.fact(blank.group(1))));
		}
		return blank.appendTail(text) + ("party".equals(chosen.deed) ? " " + LivingSpeech.PARTY_YES : "");
	}

	/** How special the answer's case is: "warm" and "any" are not cases, a player who lies dead or fights for life comes before all of them. */
	private static int narrowness(Answer answer)
	{
		return answer.fits.stream().mapToInt(fit -> PLACES.contains(fit) ? 10 : STYLES.contains(fit) ? 0 : 1).sum();
	}

	private static boolean isFilled(String text, People.Pair pair)
	{
		final Matcher blank = BLANK.matcher(text);
		while (blank.find())
		{
			final String value = pair.fact(blank.group(1));
			if ((value == null) || value.isEmpty())
			{
				return false;
			}
		}
		return true;
	}
}
