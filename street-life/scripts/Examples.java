package modules.streetlife;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.DoubleStream;
import java.util.stream.IntStream;

/** Tells what a line is about by the most alike of the lines in data/examples.txt, for the wordings nobody thought of in data/talk.txt. */
final class Examples
{
	private static final double WORD = 1;
	private static final double PAIR = 0.7;
	private static final double PART = 0.5;

	private final List<String> _topics;
	private final List<String> _names;
	/** Every mark that an example has, and its number. */
	private final Map<String, Integer> _marks = new HashMap<>();
	/** By the number of a mark: the examples that have it and how much it means in each of them. Arrays, because maps of twenty thousand lines take hundreds of megabytes. */
	private final int[][] _lines;
	private final float[][] _worths;
	/** Ready some seconds after the start. */
	private volatile Sense _sense;

	/** @return topic and line pairs */
	static List<String[]> read(Path file) throws IOException
	{
		final List<String[]> said = new ArrayList<>();
		String topic = "";
		for (String line : Files.readAllLines(file))
		{
			if (line.startsWith("@"))
			{
				topic = line.substring(1).trim();
			}
			else if (!line.trim().isEmpty())
			{
				said.add(new String[]
				{
					topic,
					line
				});
			}
		}
		return said;
	}

	/**
	 * @param said topic and line pairs
	 * @param phrases more of them, only to learn from
	 */
	Examples(List<String[]> said, List<String[]> phrases)
	{
		_topics = said.stream().map(one -> one[0]).collect(Collectors.toList());
		_names = _topics.stream().distinct().collect(Collectors.toList());
		said.forEach(one -> marks(one[1]).keySet().forEach(mark -> _marks.putIfAbsent(mark, _marks.size())));
		final int[] counts = new int[_marks.size()];
		said.forEach(one -> marks(one[1]).keySet().forEach(mark -> counts[_marks.get(mark)]++));
		_lines = IntStream.of(counts).mapToObj(int[]::new).toArray(int[][]::new);
		_worths = IntStream.of(counts).mapToObj(float[]::new).toArray(float[][]::new);
		final List<Sense.Line> lines = new ArrayList<>();
		final int[] filled = new int[counts.length];
		for (String[] one : said)
		{
			final Sense.Line line = line(one[1]);
			for (int i = 0; i < line.marks.length; i++)
			{
				final int mark = line.marks[i];
				_lines[mark][filled[mark]] = lines.size();
				_worths[mark][filled[mark]++] = line.weights[i];
			}
			lines.add(line);
		}
		Thread.ofVirtual().start(() ->
		{
			final Sense sense = new Sense(counts, _names.size());
			final List<Integer> topics = _topics.stream().map(_names::indexOf).collect(Collectors.toList());
			phrases.stream().filter(phrase -> _names.contains(phrase[0])).forEach(phrase ->
			{
				lines.add(line(phrase[1]));
				topics.add(_names.indexOf(phrase[0]));
			});
			sense.learn(lines, topics);
			_sense = sense;
		});
	}

	/** The marks of a line that any example has, the rare ones weigh more; all together of the length 1. */
	private Sense.Line line(String text)
	{
		final Map<String, Double> marks = marks(text);
		marks.keySet().retainAll(_marks.keySet());
		final int[] numbers = marks.keySet().stream().mapToInt(_marks::get).toArray();
		final double[] weights = marks.entrySet().stream().mapToDouble(mark -> mark.getValue() * rarity(_lines[_marks.get(mark.getKey())].length)).toArray();
		final double length = Math.sqrt(DoubleStream.of(weights).map(weight -> weight * weight).sum());
		final float[] parts = new float[weights.length];
		for (int i = 0; i < parts.length; i++)
		{
			parts[i] = (float) (weights[i] / length);
		}
		return new Sense.Line(numbers, parts);
	}

	/** @return whether it has learned */
	boolean isReady()
	{
		return _sense != null;
	}

	/** @return how surely the line is about each topic: 0 to 1 for the most alike examples, and as much for what the words have been learned to mean */
	Map<String, Double> topicsOf(String line)
	{
		final Map<String, Double> result = alike(line);
		chances(line).forEach((topic, chance) -> result.merge(topic, Math.sqrt(chance), Double::sum));
		return result;
	}

	/** @return what the words have been learned to mean: how likely each topic is, all together 1; nothing before it has learned */
	Map<String, Double> chances(String line)
	{
		final Map<String, Double> result = new HashMap<>();
		final Sense sense = _sense;
		if (sense != null)
		{
			final float[] chances = sense.chances(line(line));
			for (int i = 0; i < chances.length; i++)
			{
				result.put(_names.get(i), (double) chances[i]);
			}
		}
		return result;
	}

	/** @return how alike the line is to the examples of each topic: 1 is the same line */
	private Map<String, Double> alike(String line)
	{
		final double[] alike = new double[_topics.size()];
		double length = 0;
		for (Map.Entry<String, Double> mark : marks(line).entrySet())
		{
			final int number = _marks.getOrDefault(mark.getKey(), -1);
			final double weight = mark.getValue() * rarity(number < 0 ? 0 : _lines[number].length); // a word that no example has makes all of them less alike
			length += weight * weight;
			for (int i = 0; (number >= 0) && (i < _lines[number].length); i++)
			{
				alike[_lines[number][i]] += weight * _worths[number][i];
			}
		}
		final Map<String, double[]> best = new HashMap<>(); // the two most alike examples of a topic
		for (int i = 0; i < alike.length; i++)
		{
			if (alike[i] > 0)
			{
				final double[] two = best.computeIfAbsent(_topics.get(i), key -> new double[2]);
				final double one = alike[i] / Math.sqrt(length);
				if (one > two[0])
				{
					two[1] = two[0];
					two[0] = one;
				}
				else if (one > two[1])
				{
					two[1] = one;
				}
			}
		}
		final Map<String, Double> result = new HashMap<>();
		best.forEach((topic, two) -> result.put(topic, (0.75 * two[0]) + (0.25 * two[1])));
		return result;
	}

	private double rarity(int lines)
	{
		return Math.log((_topics.size() + 1.0) / (lines + 1.0));
	}

	/** Words, pairs of words, and parts of words, so another ending or a typo still counts. */
	private static Map<String, Double> marks(String line)
	{
		final Map<String, Double> marks = new HashMap<>();
		String last = "^";
		for (String word : Words.fold(Words.split(line)))
		{
			if (word.matches("[.,!;]"))
			{
				continue;
			}
			marks.merge(word, WORD, Math::max);
			marks.merge(last + " " + word, PAIR, Math::max);
			last = word;
			final String edged = "<" + word + ">";
			for (int i = 0; (i + 3) <= edged.length(); i++)
			{
				marks.merge("~" + edged.substring(i, i + 3), PART, Math::max);
				marks.merge("~" + edged.substring(i, Math.min(i + 4, edged.length())), PART, Math::max);
			}
		}
		return marks;
	}
}
