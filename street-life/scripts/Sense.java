package modules.streetlife;

import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/** Learns from the examples which words speak of which topic, for a line that is like none of the examples as a whole. */
final class Sense
{
	/** The marks of one line, by their numbers, and how much each of them says. */
	static final class Line
	{
		final int[] marks;
		final float[] weights;

		Line(int[] marks, float[] weights)
		{
			this.marks = marks;
			this.weights = weights;
		}
	}

	private static final int SIZE = 64;
	private static final int ROUNDS = 6;
	/** A few hundred lines are shown over and over. */
	private static final int SHOWN = 60_000;
	private static final float STEP = 0.3f;

	private final float[][] _marks;
	private final float[][] _topics;

	/** @param lines by mark: how many lines have it. One line teaches nothing about a mark, and two marks of three are such */
	Sense(int[] lines, int topics)
	{
		final Random random = new Random(1);
		_marks = new float[lines.length][];
		_topics = new float[topics][SIZE];
		for (int mark = 0; mark < lines.length; mark++)
		{
			_marks[mark] = new float[lines[mark] > 1 ? SIZE : 0];
			for (int i = 0; i < _marks[mark].length; i++)
			{
				_marks[mark][i] = (random.nextFloat() - 0.5f) / 10;
			}
		}
	}

	/** Shows every line with its topic several times, each time with smaller corrections. */
	void learn(List<Line> lines, List<Integer> topics)
	{
		final List<Integer> order = IntStream.range(0, lines.size()).boxed().collect(Collectors.toList());
		final Random random = new Random(1);
		final int rounds = Math.max(ROUNDS, SHOWN / lines.size());
		for (int round = 0; round < rounds; round++)
		{
			Collections.shuffle(order, random);
			for (int i = 0; i < order.size(); i++)
			{
				learn(lines.get(order.get(i)), topics.get(order.get(i)), STEP * (1 - ((round + ((float) i / order.size())) / rounds)));
			}
		}
	}

	private void learn(Line line, int right, float step)
	{
		final float[] sense = sense(line);
		final float[] chances = chances(sense);
		final float[] correction = new float[SIZE];
		for (int topic = 0; topic < _topics.length; topic++)
		{
			final float wrong = step * ((topic == right ? 1 : 0) - chances[topic]);
			add(correction, _topics[topic], wrong);
			add(_topics[topic], sense, wrong);
		}
		for (int i = 0; i < line.marks.length; i++)
		{
			add(_marks[line.marks[i]], correction, line.weights[i]);
		}
	}

	/** @return how likely the line is about each of the topics, all together 1 */
	float[] chances(Line line)
	{
		return chances(sense(line));
	}

	private float[] sense(Line line)
	{
		final float[] sense = new float[SIZE];
		for (int i = 0; i < line.marks.length; i++)
		{
			add(sense, _marks[line.marks[i]], line.weights[i]);
		}
		return sense;
	}

	private float[] chances(float[] sense)
	{
		final float[] chances = new float[_topics.length];
		float best = Float.NEGATIVE_INFINITY;
		for (int topic = 0; topic < _topics.length; topic++)
		{
			float sum = 0;
			for (int i = 0; i < SIZE; i++)
			{
				sum += _topics[topic][i] * sense[i];
			}
			chances[topic] = sum;
			best = Math.max(best, sum);
		}
		float all = 0;
		for (int topic = 0; topic < chances.length; topic++)
		{
			chances[topic] = (float) Math.exp(chances[topic] - best);
			all += chances[topic];
		}
		for (int topic = 0; topic < chances.length; topic++)
		{
			chances[topic] /= all;
		}
		return chances;
	}

	private static void add(float[] to, float[] what, float times)
	{
		for (int i = 0; i < Math.min(to.length, what.length); i++)
		{
			to[i] += what[i] * times;
		}
	}
}
