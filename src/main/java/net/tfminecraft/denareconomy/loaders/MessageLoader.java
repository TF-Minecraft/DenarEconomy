package net.tfminecraft.denareconomy.loaders;

import java.util.ArrayList;
import java.util.List;

import org.bukkit.command.CommandSender;
import org.bukkit.plugin.Plugin;

import net.tfminecraft.denareconomy.DenarEconomy;
import net.tfminecraft.tlibs.feedback.Arg;
import net.tfminecraft.tlibs.feedback.Channel;
import net.tfminecraft.tlibs.feedback.Message;
import net.tfminecraft.tlibs.feedback.MessageType;
import net.tfminecraft.tlibs.feedback.PluginMessages;

public class MessageLoader {
	private static final Arg EMPTY_PREFIX = Arg.text("prefix", "");
	private static final PluginMessages BUNDLED = PluginMessages.bundled(DenarEconomy.class);
	private static PluginMessages messages = BUNDLED;

	public void load(Plugin plugin) {
		messages = PluginMessages.load(plugin);
	}

	public void reload() {
		messages.reload();
	}

	public static List<String> problems() {
		return messages.problems();
	}

	public static Message message(String path, MessageType type, Arg... args) {
		return messages.get(path, type, withEmptyPrefix(args));
	}

	public static void send(CommandSender to, String path, MessageType type, Arg... args) {
		message(path, type, args).send(to);
	}

	/** Keeps receipts and reload diagnostics visible in chat even if blanked on disk. */
	public static void requiredStaff(CommandSender to, String path, Arg... args) {
		Arg[] all = withEmptyPrefix(args);
		Message message = messages.get(path, MessageType.STAFF, all);
		if (message.plain().isBlank()) {
			message = BUNDLED.get(path, MessageType.STAFF, all);
		}
		message.on(Channel.CHAT).send(to);
	}

	/**
	 * Placeholders are passed as name/value pairs: get("bank.action", "action", "Deposited", "amount", 5.0).
	 */
	public static String get(String path, Object... placeholders) {
		return message(path, MessageType.INFO, toArgs(placeholders)).legacy();
	}

	public static void send(CommandSender to, String path, Object... placeholders) {
		message(path, MessageType.INFO, toArgs(placeholders)).send(to);
	}

	private static Arg[] withEmptyPrefix(Arg[] args) {
		Arg[] all = new Arg[args.length + 1];
		System.arraycopy(args, 0, all, 0, args.length);
		all[args.length] = EMPTY_PREFIX;
		return all;
	}

	private static Arg[] toArgs(Object... placeholders) {
		List<Arg> args = new ArrayList<>();
		for (int i = 0; i + 1 < placeholders.length; i += 2) {
			args.add(Arg.text(String.valueOf(placeholders[i]), placeholders[i + 1]));
		}
		return args.toArray(Arg[]::new);
	}
}
