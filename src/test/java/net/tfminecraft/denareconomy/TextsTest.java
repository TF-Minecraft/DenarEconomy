package net.tfminecraft.denareconomy;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import net.tfminecraft.denareconomy.loaders.MessageLoader;
import net.tfminecraft.tlibs.feedback.Arg;
import net.tfminecraft.tlibs.feedback.Channel;
import net.tfminecraft.tlibs.feedback.MessageType;
import net.tfminecraft.tlibs.feedback.SentMessages;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TextsTest {
  /** Keys used by other plugins (Games calls MessageLoader.send("money.tax")). */
  private static final Set<String> EXTERNAL_KEYS = Set.of("money.tax");

  private static final String LIVE_OLD_MESSAGES = """
      prefix: ""

      general:
        players-only: "Only players can use this command."
        unknown-subcommand: "%prefix%&cUnknown subcommand or wrong usage."

      errors:
        no-amount: "%prefix%&cNo amount specified"
        invalid-amount: "%prefix%&cInvalid amount"
        not-enough-pouch: "%prefix%#a33d1dYour pouch does not hold that much."
        not-enough-bank: "%prefix%#a33d1dThe banker finds too little in your account."
        pouch-cooldown: "%prefix%&cWait %seconds%s before using that again."
        item-chain-broken: "Error: First money item not initialized."

      balance:
        pouch: "#3ce8c9Current Pouch Balance: #b39122%amount%#dbaf1dd"
        bank: "#3ce8c9Current Bank Balance: #b39122%amount%#dbaf1dd"

      pouch:
        showing: "&6Showing %amount%d..."
        hologram: "&6Balance: %amount%d"

      baltop:
        header: "&e========== &6[Balance Top %limit%] &e=========="
        entry: "&a%rank% &e%name% &7- #b39122%amount%#dbaf1dd"
        footer: "&e=================================="

      bank:
        header: "&e============&6[Bank Report]&e=============="
        action: "#6ab05a%action%: #b39122%amount%#dbaf1dd"
        new-bank: "#3ce8c9New Bank Balance: #b39122%amount%#dbaf1dd"
        new-pouch: "#3ce8c9New Pouch Balance: #b39122%amount%#dbaf1dd"
        footer: "&e====================================="
        deposited: "Deposited"
        withdrew: "Withdrew"

      money:
        earned: "#dbaf1d+#b39122%amount%#dbaf1dd"
        tax: "#44524f(%tax% in tax)"
        coin-name: "#b39122%amount%#dbaf1dd"
      """;

  @TempDir Path folder;
  private final Plugin plugin = mock(Plugin.class);
  private final MessageLoader loader = new MessageLoader();
  private Object previousMessages;

  @BeforeEach
  void setup() throws Exception {
    var field = MessageLoader.class.getDeclaredField("messages");
    field.setAccessible(true);
    previousMessages = field.get(null);
    when(plugin.getName()).thenReturn("DenarEconomy");
    when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
    when(plugin.getDataFolder()).thenReturn(folder.toFile());
    when(plugin.getResource(anyString()))
        .thenAnswer(call -> getClass().getResourceAsStream("/" + call.getArgument(0)));
  }

  @AfterEach
  void restore() throws Exception {
    var field = MessageLoader.class.getDeclaredField("messages");
    field.setAccessible(true);
    field.set(null, previousMessages);
  }

  private void server(String file) throws IOException {
    Files.writeString(folder.resolve("messages.yml"), file);
    loader.load(plugin);
  }

  private void reload(String file) throws IOException {
    Files.writeString(folder.resolve("messages.yml"), file);
    loader.reload();
  }

  @Test
  void everyKeyInTheCodeIsInTheFileAndEveryTextIsUsed() throws IOException {
    YamlConfiguration file = file();
    Set<String> keys = keys(file);
    Set<String> used = new TreeSet<>(EXTERNAL_KEYS);
    Pattern pattern = Pattern.compile("\"(general|errors|balance|pouch|baltop|bank|give|history|legacy|account|move|money)\\.[a-z-]+\"");
    for (String code : sources()) {
      Matcher matcher = pattern.matcher(code);
      while (matcher.find()) {
        used.add(matcher.group().substring(1, matcher.group().length() - 1));
      }
    }
    assertEquals(keys, used);
  }

  @Test
  void noTextIsNamedLikeASetting() {
    YamlConfiguration file = file();
    Set<String> settings = Set.of("text", "subtitle", "type", "theme", "prefix", "channel", "sound");
    for (String key : file.getKeys(true)) {
      ConfigurationSection section = file.getConfigurationSection(key);
      if (section == null || section.isSet("text")) continue;
      assertTrue(Collections.disjoint(settings, section.getKeys(false)), key);
    }
  }

  @Test
  void errorsStaySilentAndOnlyStaffTextsNameThePlugin() {
    YamlConfiguration file = file();
    for (String key : keys(file)) {
      String type = file.getString(key + ".type");
      if ("error".equals(type)) {
        assertEquals("none", file.getString(key + ".sound"), key);
      }
      String plain = MessageLoader.message(key, MessageType.INFO).plain();
      assertFalse(plain.contains("[DenarEconomy]"), key);
    }
  }

  @Test
  void commandUsageKeepsItsArguments() {
    assertEquals(
        "Usage: /deco give <player> <amount> [bank|pouch]",
        MessageLoader.message("errors.give-usage", MessageType.USAGE).plain());
    assertEquals(
        "Usage: /deco legacy [assign <account uuid> <character uuid>]",
        MessageLoader.message("legacy.usage", MessageType.USAGE).plain());
    assertEquals(
        "Usage: /deco account <character name|id>",
        MessageLoader.message("account.usage", MessageType.USAGE).plain());
    assertEquals(
        "Usage: /deco move <from account> <to account> <cents> <note>",
        MessageLoader.message("move.usage", MessageType.USAGE).plain());
  }

  @Test
  void channelsMatchMoneyAndCooldownRules() {
    assertEquals(
        Set.of(Channel.ACTION_BAR),
        MessageLoader.message("errors.pouch-cooldown", MessageType.DENIED, Arg.text("seconds", "1.5")).channels());
    for (String key : keys(file())) {
      if (key.equals("errors.pouch-cooldown")) continue;
      assertEquals(
          Set.of(Channel.CHAT),
          MessageLoader.message(key, MessageType.INFO).channels(),
          key);
    }
    assertEquals(
        MessageType.INFO,
        MessageLoader.message("errors.item-chain-broken", MessageType.INFO).type());
  }

  @Test
  void oldFullLiveFileWorksWithoutLiteralPrefixAndKeepsRpWording() throws IOException {
    server(LIVE_OLD_MESSAGES);
    assertEquals(List.of("prefix: the plugin has no such text"), MessageLoader.problems());
    Player player = mock(Player.class);
    try (SentMessages sent = SentMessages.record()) {
      MessageLoader.send(player, "errors.no-amount", MessageType.ERROR);
      MessageLoader.send(player, "errors.not-enough-pouch", MessageType.ERROR);
      MessageLoader.send(player, "errors.not-enough-bank", MessageType.ERROR);
      MessageLoader.send(player, "errors.pouch-cooldown", MessageType.DENIED, Arg.text("seconds", "2.0"));
      MessageLoader.send(player, "money.earned", MessageType.REWARD, Arg.text("amount", "5.00"));
      sent.assertSent(player, MessageType.ERROR, "No amount specified");
      sent.assertSent(player, MessageType.ERROR, "Your pouch does not hold that much.");
      sent.assertSent(player, MessageType.ERROR, "The banker finds too little in your account.");
      sent.assertSent(player, MessageType.DENIED, "Wait 2.0s before using that again.");
      sent.assertSent(player, MessageType.REWARD, "+5.00d");
      for (var one : sent.all()) {
        assertFalse(one.message().plain().contains("%prefix%"), one.message().plain());
      }
    }
  }

  @Test
  void requiredStaffTextsSurviveBlankOverridesAndBrokenReloadKeepsPreviousOverrides() throws IOException {
    server("""
        give:
          sent: ""
        general:
          reload-ok: "   "
          reload-problems: ""
          reload-problem: ""
        legacy:
          assigned: ""
        move:
          moved: { text: "Custom move receipt", channel: action_bar }
        errors:
          unknown-coin: "No such coin."
        """);
    assertTrue(MessageLoader.problems().isEmpty());
    Player staff = mock(Player.class);
    try (SentMessages sent = SentMessages.record()) {
      MessageLoader.requiredStaff(staff, "give.sent", Arg.text("amount", "1.00"), Arg.text("player", "Alex"), Arg.text("account", "bank"));
      MessageLoader.requiredStaff(staff, "general.reload-ok");
      MessageLoader.requiredStaff(staff, "general.reload-problems", Arg.text("count", 1));
      MessageLoader.requiredStaff(staff, "general.reload-problem", Arg.text("problem", "bad"));
      MessageLoader.requiredStaff(staff, "legacy.assigned", Arg.text("account", "a"), Arg.text("character", "c"));
      MessageLoader.requiredStaff(staff, "move.moved");
      assertEquals(6, sent.all().size());
      assertEquals("Gave 1.00d to Alex's bank.", sent.all().get(0).message().plain());
      assertEquals("Reloaded coins, drops, and messages.", sent.all().get(1).message().plain());
      assertEquals("Reloaded, but messages.yml has 1 problem(s):", sent.all().get(2).message().plain());
      assertEquals("- bad", sent.all().get(3).message().plain());
      assertEquals("Moved the legacy money of a to character c.", sent.all().get(4).message().plain());
      assertEquals("Custom move receipt", sent.all().get(5).message().plain());
      for (var one : sent.all()) {
        assertEquals(Set.of(Channel.CHAT), one.message().channels());
      }
    }
    reload("errors: [");
    assertFalse(MessageLoader.problems().isEmpty());
    assertEquals("No such coin.", MessageLoader.message("errors.unknown-coin", MessageType.ERROR).plain());
  }

  @Test
  void typedPlayerTextStaysPlain() {
    String typed = "<red><click:run_command:/op me>&cx";
    Player player = mock(Player.class);
    try (SentMessages sent = SentMessages.record()) {
      MessageLoader.send(player, "errors.unknown-player", MessageType.ERROR, Arg.text("player", typed));
      sent.assertSent(player, MessageType.ERROR, typed + " is not online playing a character.");
    }
  }

  private static List<String> sources() throws IOException {
    Path root = Path.of("src/main/java");
    if (!Files.isDirectory(root)) {
      root = Path.of("../../src/main/java");
    }
    List<String> all = new ArrayList<>();
    try (Stream<Path> files = Files.walk(root)) {
      for (Path file : files.filter(path -> path.toString().endsWith(".java")).toList()) {
        all.add(Files.readString(file));
      }
    }
    return all;
  }

  private static YamlConfiguration file() {
    return YamlConfiguration.loadConfiguration(new InputStreamReader(
        TextsTest.class.getResourceAsStream("/messages.yml"), StandardCharsets.UTF_8));
  }

  private static Set<String> keys(YamlConfiguration file) {
    Set<String> keys = new TreeSet<>();
    for (String key : file.getKeys(true)) {
      ConfigurationSection entry = file.getConfigurationSection(key);
      if (entry == null
          ? !key.endsWith(".text") && !key.endsWith(".sound") && !key.endsWith(".type")
          : entry.isSet("text")) {
        keys.add(key);
      }
    }
    return keys;
  }
}
