import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

/**
 * Puts Street Life into a Living Worlds server, or takes it out again.
 * Usage: java Install.java &lt;server folder&gt; [undo]
 */
public class Install
{
	/** The server release that the files in core/ were made from. */
	private static final String VERSION = "v0.5.25";
	/** This class exists only in a server that has our changes. */
	private static final String OURS = "org/l2jmobius/gameserver/livingpop/LivingSpeech.class";
	private static final Map<String, String> SETTINGS = Map.of("TownTalk", "True", "LivingTradeAdIntervalSeconds", "75", "LivingTradeAdBotCooldownMinutes", "45");

	private final Path _here = Path.of(System.getProperty("street.home", "")).toAbsolutePath();
	private final Path _server;
	private final Path _jar;
	private final Path _module;
	private final Path _settings;
	private final Path _old;
	private final Path _oldJar;
	private final Path _oldSettings;

	private Install(Path server)
	{
		_server = server;
		_jar = server.resolve("libs/GameServer.jar");
		_module = server.resolve("game/modules/street-life");
		_settings = server.resolve("game/modules/living-population/config/module.ini");
		_old = server.resolve("before-street-life");
		_oldJar = _old.resolve("GameServer.jar");
		_oldSettings = _old.resolve("module.ini");
	}

	public static void main(String[] args)
	{
		try
		{
			run(args);
		}
		catch (IllegalStateException e)
		{
			fail(e.getMessage());
		}
		catch (IOException e)
		{
			fail("Could not finish: " + e + System.lineSeparator() + "When the cause is gone, start this again, or take Street Life out with undo.");
		}
	}

	private static void fail(String why)
	{
		System.err.println(why);
		System.exit(1);
	}

	private static void run(String[] args) throws IOException
	{
		if ((args.length < 1) || (args.length > 2) || ((args.length == 2) && !args[1].equals("undo")))
		{
			throw new IllegalStateException("Usage: java Install.java <server folder> [undo]");
		}
		final Path given = Path.of(args[0]).toAbsolutePath();
		final Path server = Stream.of(given, given.resolve("dist")).filter(folder -> Files.exists(folder.resolve("libs/GameServer.jar"))).findFirst().orElseThrow(() -> new IllegalStateException("No Living Worlds server in " + given + ": there is no libs/GameServer.jar."));
		final Install install = new Install(server);
		install.checkStopped();
		if (args.length == 2)
		{
			install.undo();
		}
		else
		{
			install.install();
		}
	}

	private void install() throws IOException
	{
		if (!Files.exists(_here.resolve("core/java")))
		{
			throw new IllegalStateException("Start this from its own folder, the one with core and street-life in it.");
		}
		final Path stamp = _server.resolve("launcher/version.txt");
		final String version = Files.exists(stamp) ? Files.readString(stamp).trim() : "unknown";
		if (!version.equals(VERSION))
		{
			throw new IllegalStateException("This server is " + version + ", Street Life is made for " + VERSION + ". Nothing was changed.");
		}
		final Path work = _server.resolve("street-life-work");
		delete(work); // left by an install that was killed
		Files.createDirectory(work);
		try
		{
			install(work);
		}
		finally
		{
			delete(work);
		}
		System.out.println("Street Life is installed. Start the server; the first bots come up to you in a few minutes.");
		System.out.println("The old files are in " + _old);
	}

	private void install(Path work) throws IOException
	{
		final boolean again = isOurs();
		if (again && !Files.exists(_oldJar))
		{
			throw new IllegalStateException("The server's own jar is gone from " + _old + ". Put the GameServer.jar of " + VERSION + " into libs and start this again. Nothing was changed.");
		}
		// Everything is compiled aside first: when something does not fit, the server stays as it was.
		final Path jar = Files.copy(again ? _oldJar : _jar, work.resolve("GameServer.jar"));
		final Path core = compile(work.resolve("core"), jar, _here.resolve("core/java"), "-encoding", "UTF-8");
		try (FileSystem zip = FileSystems.newFileSystem(jar); Stream<Path> classes = Files.walk(core))
		{
			for (Path file : classes.filter(Files::isRegularFile).toList())
			{
				Files.copy(file, zip.getPath(core.relativize(file).toString().replace('\\', '/')), StandardCopyOption.REPLACE_EXISTING);
			}
		}
		compile(work.resolve("module"), jar, _here.resolve("street-life/scripts"), "-encoding", "UTF-8", "-source", "8");
		final Path module = work.resolve("street-life");
		copy(_here.resolve("street-life"), module);
		final Path config = _module.resolve("config/module.ini");
		if (Files.exists(config))
		{
			Files.copy(config, module.resolve("config/module.ini"), StandardCopyOption.REPLACE_EXISTING);
		}

		Files.createDirectories(_old);
		if (!again)
		{
			Files.move(Files.copy(_jar, work.resolve("old.jar")), _oldJar, StandardCopyOption.ATOMIC_MOVE);
		}
		// After an update of the server the settings are still ours, the first copy is the player's.
		if (!Files.exists(_oldSettings))
		{
			Files.move(Files.copy(_settings, work.resolve("old.ini")), _oldSettings, StandardCopyOption.ATOMIC_MOVE);
		}
		Files.move(jar, _jar, StandardCopyOption.ATOMIC_MOVE);
		final Path before = putAside();
		Files.move(module, _module);
		if (before != null)
		{
			System.out.println("Your module.ini of Street Life is kept. The phrases are new, the old ones are in " + before);
		}
		set(SETTINGS);
	}

	private void undo() throws IOException
	{
		if (!Files.exists(_oldSettings))
		{
			throw new IllegalStateException("Street Life is not installed here.");
		}
		// An update of the server has already put its own jar in place of ours, that one stays.
		if (isOurs())
		{
			if (!Files.exists(_oldJar))
			{
				throw new IllegalStateException("The server's own jar is gone from " + _old + ". Put the GameServer.jar of your server's release into libs and start this again. Nothing was changed.");
			}
			Files.move(_oldJar, _jar, StandardCopyOption.ATOMIC_MOVE);
		}
		final String before = Files.readString(_oldSettings, StandardCharsets.ISO_8859_1);
		final Map<String, String> values = new HashMap<>();
		for (String key : SETTINGS.keySet())
		{
			final Matcher line = line(key).matcher(before);
			if (line.find())
			{
				values.put(key, line.group(2));
			}
		}
		set(values);
		final Path module = putAside();
		Files.deleteIfExists(_oldJar);
		Files.delete(_oldSettings);
		System.out.println("Street Life is removed, the server has its own files and settings again.");
		if (module != null)
		{
			System.out.println("The module with your phrases is in " + module);
			System.out.println("Three tables stay in the database; sql/remove.sql in that folder drops them.");
		}
	}

	/** Moves the module out of the server, with everything the player wrote into it. @return where it is now, or null when there was none */
	private Path putAside() throws IOException
	{
		if (!Files.exists(_module))
		{
			return null;
		}
		return Files.move(_module, _old.resolve("street-life-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS"))));
	}

	/** A running server that loses its jar can not save the world when it stops. */
	private void checkStopped() throws IOException
	{
		final Path config = _server.resolve("game/config/Server.ini");
		final Matcher port = Pattern.compile("(?m)^GameserverPort[ \\t]*=[ \\t]*(\\d+)").matcher(Files.exists(config) ? Files.readString(config, StandardCharsets.ISO_8859_1) : "");
		try (Socket socket = new Socket())
		{
			socket.connect(new InetSocketAddress("127.0.0.1", port.find() ? Integer.parseInt(port.group(1)) : 7777), 1000);
		}
		catch (IOException e)
		{
			return; // nobody listens
		}
		throw new IllegalStateException("The server is running. Stop it first, then start this again.");
	}

	private boolean isOurs() throws IOException
	{
		try (FileSystem zip = FileSystems.newFileSystem(_jar))
		{
			return Files.exists(zip.getPath(OURS));
		}
	}

	private Path compile(Path to, Path jar, Path sources, String... options) throws IOException
	{
		final JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
		if (javac == null)
		{
			throw new IllegalStateException("This Java has no compiler. Use the one that comes with the server (folder jre), or a JDK 25.");
		}
		final List<String> args = new ArrayList<>(List.of(options));
		final String separator = System.getProperty("path.separator");
		args.addAll(List.of("-nowarn", "-Xlint:none", "-g", "-d", to.toString(), "-cp", jar + separator + _server.resolve("libs") + "/*"));
		try (Stream<Path> files = Files.walk(sources))
		{
			files.map(Path::toString).filter(file -> file.endsWith(".java")).forEach(args::add);
		}
		Files.createDirectories(to);
		if (javac.run(null, null, null, args.toArray(String[]::new)) != 0)
		{
			throw new IllegalStateException("The code does not fit this server. Nothing was changed.");
		}
		return to;
	}

	private void set(Map<String, String> values) throws IOException
	{
		String text = Files.readString(_settings, StandardCharsets.ISO_8859_1);
		for (Map.Entry<String, String> value : values.entrySet())
		{
			text = line(value.getKey()).matcher(text).replaceFirst("$1" + Matcher.quoteReplacement(value.getValue()));
		}
		Files.writeString(_settings, text, StandardCharsets.ISO_8859_1);
	}

	private static Pattern line(String key)
	{
		return Pattern.compile("(?m)^(" + key + "[ \\t]*=[ \\t]*)([^\\r\\n]*?)(?=[ \\t]*\\r?$)");
	}

	private static void copy(Path from, Path to) throws IOException
	{
		try (Stream<Path> files = Files.walk(from))
		{
			for (Path file : files.toList())
			{
				Files.copy(file, to.resolve(from.relativize(file).toString()));
			}
		}
	}

	private static void delete(Path folder) throws IOException
	{
		if (!Files.exists(folder))
		{
			return;
		}
		try (Stream<Path> files = Files.walk(folder))
		{
			for (Path file : files.sorted(Comparator.reverseOrder()).toList())
			{
				Files.delete(file);
			}
		}
	}
}
