package net.tfminecraft.denareconomy.managers;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

import org.bukkit.Bukkit;
import org.bukkit.Sound;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

import net.kyori.adventure.text.Component;
import net.tfminecraft.tlibs.character.CharacterInfo;
import net.tfminecraft.tlibs.character.CharacterRef;
import net.tfminecraft.tlibs.character.Characters;
import net.tfminecraft.tlibs.feedback.Arg;
import net.tfminecraft.tlibs.feedback.MessageType;
import net.tfminecraft.tlibs.utils.ParseUtils;
import net.tfminecraft.denareconomy.DenarEconomy;
import net.tfminecraft.denareconomy.api.Denars;
import net.tfminecraft.denareconomy.api.Result;
import net.tfminecraft.denareconomy.data.Account;
import net.tfminecraft.denareconomy.database.BalTopEntry;
import net.tfminecraft.denareconomy.database.Database;
import net.tfminecraft.denareconomy.enums.Accounts;
import net.tfminecraft.denareconomy.item.Coin;
import net.tfminecraft.denareconomy.ledger.AccountIds;
import net.tfminecraft.denareconomy.ledger.LegacyMigration;
import net.tfminecraft.denareconomy.ledger.Ledger;
import net.tfminecraft.denareconomy.loaders.CoinLoader;
import net.tfminecraft.denareconomy.loaders.MessageLoader;
import net.tfminecraft.denareconomy.event.PlayerBankPulseEvent;

public class CommandManager implements CommandExecutor, TabCompleter, Listener {

    public String cmd1 = "deco";
    public String cmd2 = "pouch";

    private static final int HISTORY_LIMIT = 20;
    private static final int COMPLETION_TTL_TICKS = 100;
    private static final DateTimeFormatter HISTORY_TIME =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneOffset.UTC);

    private List<String> characterCandidates = List.of();
    private List<String> ledgerCandidates = List.of();
    private Map<String, List<String>> legacyCandidates = Map.of();
    private final Set<UUID> savedOwners = new HashSet<>();
    private boolean savedOwnersDiscovered;
    private Plugin completionPlugin;
    private int completionRefreshTick;
    private boolean completionDirty = true;
    private boolean completionRefreshQueued;

    /** Binds lazy snapshot warming to the plugin without scheduling idle work. */
    public void startCompletionRefresh(Plugin plugin) {
        completionPlugin = plugin;
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    @EventHandler
    public void onPlayerJoin(PlayerJoinEvent event) {
        savedOwners.add(event.getPlayer().getUniqueId());
        completionDirty = true;
    }

    private void requestCompletionRefresh() {
        if (completionRefreshQueued || (!completionDirty
                && Bukkit.getCurrentTick() - completionRefreshTick < COMPLETION_TTL_TICKS)) return;
        completionRefreshQueued = true;
        completionPlugin.getServer().getScheduler().runTask(completionPlugin, () -> {
            completionRefreshQueued = false;
            refreshCompletions();
            completionRefreshTick = Bukkit.getCurrentTick();
            completionDirty = false;
        });
    }

    private void refreshCompletions() {
        // Ledger queries and saved-player discovery stay outside tab handling.
        if (!savedOwnersDiscovered) {
            for (org.bukkit.OfflinePlayer player : Bukkit.getOfflinePlayers()) savedOwners.add(player.getUniqueId());
            savedOwnersDiscovered = true;
        }
        Set<UUID> owners = savedOwners;
        Ledger ledger = DenarEconomy.getLedger();
        Set<String> accounts = new TreeSet<>(List.of(AccountIds.MINT, AccountIds.TAX_VOID));
        Map<UUID, CharacterInfo> characters = new LinkedHashMap<>();
        Set<UUID> ledgerCharacters = new HashSet<>();
        Set<UUID> unclaimed = new HashSet<>();
        for (String kind : List.of("char", "legacy", "guild", "guildtax", "server")) {
            for (Ledger.Row row : ledger.accounts(kind)) {
                accounts.add(row.id());
                if (row.character() != null && ledgerCharacters.add(UUID.fromString(row.character()))) {
                    Characters.info(UUID.fromString(row.character()))
                            .ifPresent(info -> characters.put(info.ref().characterId(), info));
                }
                if (kind.equals("legacy") && row.cents() != 0) unclaimed.add(UUID.fromString(row.owner()));
            }
        }
        owners.addAll(unclaimed);
        Bukkit.getOnlinePlayers().forEach(player -> owners.add(player.getUniqueId()));
        characters.values().forEach(info -> owners.add(info.ref().ownerId()));
        for (UUID owner : owners) {
            Characters.characters(owner).orElse(List.of())
                    .forEach(info -> characters.put(info.ref().characterId(), info));
        }
        Set<String> names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        characters.values().forEach(info -> {
            if (info.alive() || ledgerCharacters.contains(info.ref().characterId())) names.add(info.name());
            names.add(info.ref().characterId().toString());
        });
        Map<String, List<String>> legacy = new LinkedHashMap<>();
        unclaimed.forEach(owner -> legacy.put(owner.toString(), characters.values().stream()
                .filter(info -> info.ref().ownerId().equals(owner)).map(info -> info.ref().characterId().toString())
                .sorted().toList()));
        characterCandidates = List.copyOf(names);
        ledgerCandidates = List.copyOf(accounts);
        legacyCandidates = Map.copyOf(legacy);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (cmd.getName().equalsIgnoreCase(cmd1) && args.length > 0) {
            switch (args[0].toLowerCase()) {
                case "reload":
                    handleReload(sender);
                    return true;
                case "give":
                    handleGive(sender, args);
                    return true;
                case "legacy":
                    handleLegacy(sender, args);
                    return true;
                case "history":
                    handleHistory(sender, args);
                    return true;
                case "account":
                    handleAccount(sender, args);
                    return true;
                case "move":
                    handleMove(sender, args);
                    return true;
                default:
                    break;
            }
        }

        if (!(sender instanceof Player)) {
            MessageLoader.send(sender, "general.players-only", MessageType.ERROR);
            return false;
        }

        Player p = (Player) sender;

        if (cmd.getName().equalsIgnoreCase(cmd2)) {
            DenarEconomy.getMoneyManager().showPouch(p);
            return true;
        }

        if (cmd.getName().equalsIgnoreCase(cmd1)) {
            if (args.length == 0) {
                sendError(p);
                return false;
            }

            switch (args[0].toLowerCase()) {
                case "bal":
                    handleBalance(p);
                    break;
                case "pay":
                    handlePay(p, args);
                    break;
                case "toitem":
                    handleToItem(p, args);
                    break;
                case "topouch":
                    DenarEconomy.getMoneyManager().toPouch(p);
                    break;
                case "deposit":
                    handleBank(p, args, true);
                    break;
                case "withdraw":
                    handleBank(p, args, false);
                    break;
                case "baltop":
                    handleBalTop(p);
                    break;
                default:
                    sendError(p);
                    break;
            }
            return true;
        }
        return false;
    }

    private void handleReload(CommandSender sender) {
        if (!canReload(sender)) {
            MessageLoader.send(sender, "errors.no-permission", MessageType.ERROR);
            return;
        }
        DenarEconomy.plugin.loadConfigs();
        List<String> problems = MessageLoader.problems();
        if (problems.isEmpty()) {
            MessageLoader.requiredStaff(sender, "general.reload-ok");
            return;
        }
        MessageLoader.requiredStaff(sender, "general.reload-problems", Arg.text("count", problems.size()));
        for (String problem : problems) {
            MessageLoader.requiredStaff(sender, "general.reload-problem", Arg.text("problem", problem));
        }
    }

    private static boolean canReload(CommandSender sender) {
        return isAdmin(sender, "denareconomy.reload");
    }

    private static boolean canGive(CommandSender sender) {
        return isAdmin(sender, "denareconomy.give");
    }

    private static boolean canAdminister(CommandSender sender) {
        return isAdmin(sender, "denareconomy.admin");
    }

    /** Console always passes; a player needs operator status or the permission. */
    private static boolean isAdmin(CommandSender sender, String permission) {
        if (!(sender instanceof Player)) {
            return true;
        }
        Player player = (Player) sender;
        return player.isOp() || player.hasPermission(permission);
    }

    /** The current character of an online player, by exact name. */
    private static Optional<CharacterRef> playing(String name) {
        Player player = Bukkit.getPlayerExact(name);
        return player == null ? Optional.empty() : Denars.active(player);
    }

    /**
     * Credit the current character of an online player from console or by an operator:
     * /deco give <player> <amount> [bank|pouch]. The bank is the default.
     */
    private void handleGive(CommandSender sender, String[] args) {
        if (!canGive(sender)) {
            MessageLoader.send(sender, "errors.no-permission", MessageType.ERROR);
            return;
        }
        if (args.length < 3 || args.length > 4) {
            MessageLoader.send(sender, "errors.give-usage", MessageType.USAGE);
            return;
        }

        long cents = parseCents(args[2]);
        if (cents == 0) {
            MessageLoader.send(sender, "errors.invalid-amount", MessageType.ERROR);
            return;
        }

        Accounts account = args.length == 4 ? parseAccount(args[3]) : Accounts.BANK;
        if (account == null) {
            MessageLoader.send(sender, "errors.give-usage", MessageType.USAGE);
            return;
        }

        String name = args[1];
        Optional<CharacterRef> character = playing(name);
        if (character.isEmpty()) {
            MessageLoader.send(sender, "errors.unknown-player", MessageType.ERROR, Arg.text("player", name));
            return;
        }

        String accountName = account.name().toLowerCase();
        String target = account == Accounts.BANK ? Denars.bank(character.get()) : Denars.pouch(character.get());
        if (Denars.transfer(MoneyManager.once("give"), "staff:give", Denars.MINT, target, cents) != Result.APPLIED) {
            MessageLoader.send(sender, "errors.give-failed", MessageType.ERROR, Arg.text("player", name));
            return;
        }
        completionDirty = true;

        BigDecimal amount = MoneyManager.denars(cents);
        DenarEconomy.plugin.getLogger().info(sender.getName() + " gave " + amount + " to " + name
                + " (character " + character.get().characterId() + ") " + accountName);
        MessageLoader.requiredStaff(sender, "give.sent",
                Arg.text("amount", amount), Arg.text("player", name), Arg.text("account", accountName));
        MessageLoader.send(Bukkit.getPlayerExact(name), "give.received", MessageType.REWARD,
                Arg.text("amount", amount), Arg.text("account", accountName));
    }

    private static Accounts parseAccount(String token) {
        return switch (token.toLowerCase()) {
            case "bank" -> Accounts.BANK;
            case "pouch" -> Accounts.POUCH;
            default -> null;
        };
    }

    /**
     * /deco legacy lists money not yet moved to a character; /deco legacy assign <account>
     * <character> moves it to a character of that account.
     */
    private void handleLegacy(CommandSender sender, String[] args) {
        if (!canAdminister(sender)) {
            MessageLoader.send(sender, "errors.no-permission", MessageType.ERROR);
            return;
        }
        LegacyMigration migration = new LegacyMigration(DenarEconomy.getLedger(),
                DenarEconomy.plugin.getDataFolder(), DenarEconomy.plugin.getLogger());
        Map<UUID, LegacyMigration.Unclaimed> unclaimed = migration.unclaimed();
        if (args.length == 1) {
            MessageLoader.send(sender, "legacy.header", MessageType.STAFF, Arg.text("count", unclaimed.size()));
            unclaimed.forEach((account, money) -> MessageLoader.send(sender, "legacy.entry", MessageType.STAFF,
                    Arg.text("account", account),
                    Arg.text("name", String.valueOf(Bukkit.getOfflinePlayer(account).getName())),
                    Arg.text("pouch", MoneyManager.denars(money.pouch())),
                    Arg.text("bank", MoneyManager.denars(money.bank()))));
            return;
        }
        UUID account;
        UUID characterId;
        try {
            if (args.length != 4 || !args[1].equalsIgnoreCase("assign")) {
                throw new IllegalArgumentException();
            }
            account = UUID.fromString(args[2]);
            characterId = UUID.fromString(args[3]);
        } catch (IllegalArgumentException ex) {
            MessageLoader.send(sender, "legacy.usage", MessageType.USAGE);
            return;
        }
        Optional<CharacterRef> character = Characters.info(characterId).map(CharacterInfo::ref)
                .filter(ref -> ref.ownerId().equals(account));
        if (character.isEmpty()) {
            MessageLoader.send(sender, "legacy.not-owner", MessageType.ERROR,
                    Arg.text("character", characterId), Arg.text("account", account));
            return;
        }
        if (!unclaimed.containsKey(account)) {
            MessageLoader.send(sender, "legacy.nothing", MessageType.ERROR, Arg.text("account", account));
            return;
        }
        Result result = migration.claim(account, character.get());
        if (result != Result.APPLIED) {
            MessageLoader.send(sender, "legacy.failed", MessageType.ERROR,
                    Arg.text("account", account), Arg.text("result", result));
            return;
        }
        completionDirty = true;
        DenarEconomy.plugin.getLogger().info(sender.getName() + " assigned legacy money of " + account
                + " to character " + characterId);
        MessageLoader.requiredStaff(sender, "legacy.assigned",
                Arg.text("account", account), Arg.text("character", characterId));
    }

    /** /deco history [player]: the latest postings of a current character. */
    private void handleHistory(CommandSender sender, String[] args) {
        if (args.length > 1 && !canAdminister(sender)) {
            MessageLoader.send(sender, "errors.no-permission", MessageType.ERROR);
            return;
        }
        if (args.length == 1 && !(sender instanceof Player)) {
            MessageLoader.send(sender, "general.players-only", MessageType.ERROR);
            return;
        }
        String name = args.length > 1 ? args[1] : sender.getName();
        Optional<CharacterRef> character = playing(name);
        if (character.isEmpty()) {
            MessageLoader.send(sender, "errors.unknown-player", MessageType.ERROR, Arg.text("player", name));
            return;
        }
        String pouch = Denars.pouch(character.get());
        String bank = Denars.bank(character.get());
        List<Ledger.Posting> postings = DenarEconomy.getLedger().history(List.of(pouch, bank), HISTORY_LIMIT);
        MessageLoader.send(sender, "history.header", MessageType.LIST,
                Arg.text("player", name), Arg.text("count", postings.size()));
        showPostings(sender, pouch, postings);
    }

    /** One line per posting, naming the pouch or bank each change touched. */
    private static void showPostings(CommandSender sender, String pouch, List<Ledger.Posting> postings) {
        for (Ledger.Posting posting : postings) {
            Component changes = Component.empty();
            boolean first = true;
            for (Map.Entry<String, Long> leg : posting.legs().entrySet()) {
                if (!first) {
                    changes = changes.append(Component.text(", "));
                }
                first = false;
                String account = leg.getKey().equals(pouch) ? "pouch" : "bank";
                String amount = (leg.getValue() > 0 ? "+" : "") + MoneyManager.denars(leg.getValue());
                changes = changes.append(MessageLoader.message("history.change", MessageType.INFO,
                        Arg.text("account", account), Arg.text("amount", amount)).component());
            }
            MessageLoader.send(sender, "history.entry", MessageType.LIST,
                    Arg.text("time", HISTORY_TIME.format(Instant.ofEpochMilli(posting.created()))),
                    Arg.text("reason", posting.reason()),
                    Arg.component("changes", changes));
        }
    }

    /** /deco account <character name|id>: both balances and the latest postings of any character. */
    private void handleAccount(CommandSender sender, String[] args) {
        if (!canAdminister(sender)) {
            MessageLoader.send(sender, "errors.no-permission", MessageType.ERROR);
            return;
        }
        if (args.length < 2) {
            MessageLoader.send(sender, "account.usage", MessageType.USAGE);
            return;
        }
        // Most character names have a space.
        String name = String.join(" ", Arrays.copyOfRange(args, 1, args.length));
        List<CharacterInfo> matches = findCharacters(name);
        if (matches.isEmpty()) {
            MessageLoader.send(sender, "account.unknown", MessageType.ERROR, Arg.text("character", name));
            return;
        }
        if (matches.size() > 1) {
            MessageLoader.send(sender, "account.several", MessageType.INFO,
                    Arg.text("count", matches.size()), Arg.text("character", name));
            for (CharacterInfo match : matches) {
                MessageLoader.send(sender, "account.match", MessageType.STAFF,
                        Arg.text("id", match.ref().characterId()),
                        Arg.text("name", match.name()),
                        Arg.text("status", match.status()));
            }
            return;
        }
        CharacterInfo info = matches.getFirst();
        String pouch = Denars.pouch(info.ref());
        String bank = Denars.bank(info.ref());
        MessageLoader.send(sender, "account.header", MessageType.STAFF,
                Arg.text("name", info.name()),
                Arg.text("status", info.status()),
                Arg.text("id", info.ref().characterId()));
        MessageLoader.send(sender, "account.balances", MessageType.STAFF,
                Arg.text("pouch", MoneyManager.denars(Denars.balance(pouch))),
                Arg.text("bank", MoneyManager.denars(Denars.balance(bank))));
        showPostings(sender, pouch, DenarEconomy.getLedger().history(List.of(pouch, bank), HISTORY_LIMIT));
    }

    /**
     * A character by ID, or every character with this name: living ones from the directory and,
     * since the directory finds only living characters by name, any other with a ledger account.
     */
    private static List<CharacterInfo> findCharacters(String token) {
        try {
            return Characters.info(UUID.fromString(token)).map(List::of).orElse(List.of());
        } catch (IllegalArgumentException notAnId) {
            Map<UUID, CharacterInfo> found = new LinkedHashMap<>();
            Characters.findByName(token).forEach(info -> found.put(info.ref().characterId(), info));
            for (Ledger.Row row : DenarEconomy.getLedger().accounts("char")) {
                Characters.info(UUID.fromString(row.character()))
                        .filter(info -> info.name().equalsIgnoreCase(token))
                        .ifPresent(info -> found.putIfAbsent(info.ref().characterId(), info));
            }
            return List.copyOf(found.values());
        }
    }

    /**
     * /deco move <from account> <to account> <cents> <note>: a staff correction between any two
     * accounts, dead characters' included. It never takes a guild treasury below zero.
     */
    private void handleMove(CommandSender sender, String[] args) {
        if (!canAdminister(sender)) {
            MessageLoader.send(sender, "errors.no-permission", MessageType.ERROR);
            return;
        }
        if (args.length < 5) {
            MessageLoader.send(sender, "move.usage", MessageType.USAGE);
            return;
        }
        String from = args[1];
        String to = args[2];
        for (String account : List.of(from, to)) {
            try {
                AccountIds.parse(account);
            } catch (IllegalArgumentException ex) {
                MessageLoader.send(sender, "move.bad-account", MessageType.ERROR, Arg.text("account", account));
                return;
            }
        }
        long cents;
        try {
            cents = Long.parseLong(args[3]);
        } catch (NumberFormatException ex) {
            cents = 0;
        }
        if (cents <= 0) {
            MessageLoader.send(sender, "errors.invalid-amount", MessageType.ERROR);
            return;
        }
        long held = Denars.balance(from);
        if (from.startsWith("guild:") && held < cents) {
            MessageLoader.send(sender, "move.guild-short", MessageType.ERROR,
                    Arg.text("account", from), Arg.text("balance", MoneyManager.denars(held)));
            return;
        }
        String note = String.join(" ", Arrays.copyOfRange(args, 4, args.length));
        String opId = "staff:move:" + UUID.randomUUID();
        Result result = Denars.transfer(opId, "staff:move " + note, from, to, cents);
        if (result != Result.APPLIED) {
            MessageLoader.send(sender, "move.failed", MessageType.ERROR, Arg.text("result", result));
            return;
        }
        completionDirty = true;
        BigDecimal amount = MoneyManager.denars(cents);
        DenarEconomy.plugin.getLogger().info(sender.getName() + " moved " + amount + " from " + from + " to " + to
                + " (" + opId + "): " + note);
        MessageLoader.requiredStaff(sender, "move.moved",
                Arg.text("amount", amount), Arg.text("from", from), Arg.text("to", to));
    }

    private void handleBalTop(Player p) {
        int limit = 20;
        List<BalTopEntry> topList = Database.getTopBalances(limit);

        MessageLoader.send(p, "baltop.header", MessageType.LIST, Arg.text("limit", limit));
        int rank = 1;
        for (BalTopEntry entry : topList) {
            MessageLoader.send(p, "baltop.entry", MessageType.LIST,
                Arg.text("rank", rank++),
                Arg.text("name", entry.getName()),
                Arg.text("amount", String.format("%.2f", entry.getTotal())));
        }
        MessageLoader.send(p, "baltop.footer", MessageType.LIST);
    }


    private void handleBalance(Player p) {
        Optional<CharacterRef> character = DenarEconomy.getMoneyManager().holder(p);
        if (character.isEmpty()) {
            return;
        }
        MessageLoader.send(p, "balance.pouch", MessageType.INFO,
                Arg.text("amount", MoneyManager.denars(Denars.balance(Denars.pouch(character.get())))));
        MessageLoader.send(p, "balance.bank", MessageType.INFO,
                Arg.text("amount", MoneyManager.denars(Denars.balance(Denars.bank(character.get())))));
    }

    private void handlePay(Player p, String[] args) {
        if (args.length < 2) {
            MessageLoader.send(p, "errors.no-amount", MessageType.ERROR);
            return;
        }

        long cents = parseCents(args[1]);

        if (cents == 0) {
            MessageLoader.send(p, "errors.invalid-amount", MessageType.ERROR);
            return;
        }

        DenarEconomy.getMoneyManager().pay(p, cents);
    }

    private void handleToItem(Player p, String[] args) {
        if (args.length < 2) {
            MessageLoader.send(p, "errors.no-amount", MessageType.ERROR);
            return;
        }

        Double amount = ParseUtils.parseDouble(args[1]);

        if (!ParseUtils.isPositive(amount) || !Double.isFinite(amount)) {
            MessageLoader.send(p, "errors.invalid-amount", MessageType.ERROR);
            return;
        }

        List<ItemStack> items;
        long cents;

        if (args.length >= 3) {
            Coin coin = resolveToItemCoin(args[2]);
            if (coin == null) {
                MessageLoader.send(p, "errors.unknown-coin", MessageType.ERROR);
                return;
            }
            if (amount != Math.floor(amount)) {
                MessageLoader.send(p, "errors.invalid-count", MessageType.ERROR);
                return;
            }
            long count = Math.round(amount);
            cents = Math.round(count * coin.getValue() * 100.0);
            items = DenarEconomy.getMoneyManager().coinItems(coin, count);
        } else {
            cents = parseCents(args[1]);
            if (cents == 0) {
                MessageLoader.send(p, "errors.invalid-amount", MessageType.ERROR);
                return;
            }
            // A one-cent floor requires an exact plan, unlike world drops with a custom total value.
            items = DenarEconomy.getMoneyManager().amountToItems(cents / 100.0, 0.0, 0.01);
        }

        if (items.isEmpty()) {
            MessageLoader.send(p, "errors.coins-unavailable", MessageType.ERROR);
            return;
        }

        Optional<CharacterRef> character = DenarEconomy.getMoneyManager().holder(p);
        if (character.isEmpty()) {
            return;
        }
        Result result = Denars.transfer(MoneyManager.once("toitem"), "toitem", Denars.pouch(character.get()),
                Denars.MINT, cents);
        if (result != Result.APPLIED) {
            MoneyManager.refusal(p, result, "errors.not-enough-pouch");
            return;
        }
        giveItems(p, items);
    }

    private static Coin resolveToItemCoin(String token) {
        Coin byId = CoinLoader.getByString(token);
        if (byId != null) {
            return byId.canWithdraw() ? byId : null;
        }
        Double value = ParseUtils.parseDouble(token);
        if (!ParseUtils.isPositive(value)) {
            return null;
        }
        return CoinLoader.getWithdrawableByValue(value);
    }

    private static void giveItems(Player p, List<ItemStack> items) {
        for (ItemStack i : items) {
            for (ItemStack remaining : p.getInventory().addItem(i).values()) {
                p.getWorld().dropItem(p.getLocation(), remaining);
            }
        }
    }

    /** Whole cents of a positive amount with at most two decimals, or 0 when the token is not one. */
    static long parseCents(String token) {
        try {
            BigDecimal amount = new BigDecimal(token);
            return Account.isValidTransferAmount(amount) ? amount.movePointRight(2).longValueExact() : 0;
        } catch (NumberFormatException | ArithmeticException ex) {
            return 0;
        }
    }

    /** /deco deposit and /deco withdraw: move money between the current character's pouch and bank. */
    private void handleBank(Player p, String[] args, boolean deposit) {
        Optional<CharacterRef> character = DenarEconomy.getMoneyManager().holder(p);
        if (character.isEmpty()) {
            return;
        }
        PlayerBankPulseEvent event = new PlayerBankPulseEvent(p, character.get());
        Bukkit.getPluginManager().callEvent(event);
        if (event.isCancelled()) return;

        if (args.length < 2) {
            MessageLoader.send(p, "errors.no-amount", MessageType.ERROR);
            return;
        }

        long cents = parseCents(args[1]);

        if (cents == 0) {
            MessageLoader.send(p, "errors.invalid-amount", MessageType.ERROR);
            return;
        }

        String pouch = Denars.pouch(character.get());
        String bank = Denars.bank(character.get());
        String reason = deposit ? "deposit" : "withdraw";
        Result result = Denars.transfer(MoneyManager.once(reason), reason, deposit ? pouch : bank,
                deposit ? bank : pouch, cents);
        if (result != Result.APPLIED) {
            MoneyManager.refusal(p, result, deposit ? "errors.not-enough-pouch" : "errors.not-enough-bank");
            return;
        }

        MessageLoader.send(p, "bank.header", MessageType.LIST);
        Component action = MessageLoader.message(deposit ? "bank.deposited" : "bank.withdrew", MessageType.INFO).component();
        MessageLoader.send(p, "bank.action", MessageType.INFO,
                Arg.component("action", action),
                Arg.text("amount", MoneyManager.denars(cents)));
        MessageLoader.send(p, "bank.new-bank", MessageType.INFO,
                Arg.text("amount", MoneyManager.denars(Denars.balance(bank))));
        MessageLoader.send(p, "bank.new-pouch", MessageType.INFO,
                Arg.text("amount", MoneyManager.denars(Denars.balance(pouch))));
        MessageLoader.send(p, "bank.footer", MessageType.LIST);
        p.playSound(p, Sound.BLOCK_NOTE_BLOCK_CHIME, 1f, 1f);
    }

    private static List<String> giveCompletions(int position) {
        return switch (position) {
            case 2 -> onlineCharacterNames();
            case 4 -> List.of("bank", "pouch");
            default -> List.of();
        };
    }

    private static List<String> onlineCharacterNames() {
        return Bukkit.getOnlinePlayers().stream().filter(player -> Denars.active(player).isPresent())
                .map(Player::getName).sorted(String.CASE_INSENSITIVE_ORDER).toList();
    }

    private List<String> characterCompletions(String[] args) {
        String prefix = String.join(" ", Arrays.copyOfRange(args, 1, args.length)).toLowerCase(Locale.ROOT);
        int previous = args.length == 2 ? 0 : String.join(" ", Arrays.copyOfRange(args, 1, args.length - 1)).length() + 1;
        return characterCandidates.stream().filter(value -> value.toLowerCase(Locale.ROOT).startsWith(prefix))
                .map(value -> value.substring(previous)).toList();
    }

    private void sendError(Player p) {
        MessageLoader.send(p, "general.unknown-subcommand", MessageType.ERROR);
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command cmd, String alias, String[] args) {
        List<String> completions = new ArrayList<>();
        if (cmd.getName().equalsIgnoreCase(cmd1)) {
            if (args.length == 1) {
                completions.add("bal");
                completions.add("pay");
                completions.add("toitem");
                completions.add("topouch");
                completions.add("deposit");
                completions.add("withdraw");
                completions.add("baltop");
                completions.add("history");
                if (canGive(sender)) {
                    completions.add("give");
                }
                if (canReload(sender)) {
                    completions.add("reload");
                }
                if (canAdminister(sender)) {
                    completions.add("legacy");
                    completions.add("account");
                    completions.add("move");
                }
            } else if (args.length > 1 && args[0].equalsIgnoreCase("give")) {
                if (canGive(sender)) {
                    completions.addAll(giveCompletions(args.length));
                }
            } else if (args.length > 1 && canAdminister(sender)) {
                if (args[0].equalsIgnoreCase("history") && args.length == 2) {
                    completions.addAll(onlineCharacterNames());
                } else if (args[0].equalsIgnoreCase("account")) {
                    requestCompletionRefresh();
                    return characterCompletions(args);
                } else if (args[0].equalsIgnoreCase("move") && args.length <= 3) {
                    requestCompletionRefresh();
                    completions.addAll(ledgerCandidates);
                } else if (args[0].equalsIgnoreCase("legacy")) {
                    if (args.length == 2) {
                        completions.add("assign");
                    } else if (args[1].equalsIgnoreCase("assign")) {
                        if (args.length <= 4) requestCompletionRefresh();
                        if (args.length == 3) completions.addAll(legacyCandidates.keySet().stream().sorted().toList());
                        if (args.length == 4) completions.addAll(legacyCandidates.getOrDefault(args[2].toLowerCase(Locale.ROOT), List.of()));
                    }
                }
            }
            if (args.length == 3 && args[0].equalsIgnoreCase("toitem")) {
                for (Coin coin : CoinLoader.get()) {
                    if (coin.canWithdraw()) {
                        completions.add(coin.getId());
                    }
                }
            }
        } else if (cmd.getName().equalsIgnoreCase(cmd2)) {
            // "pouch" has no subcommands, so nothing to suggest
            return List.of();
        }
        if (args.length == 0) return List.of();

        // Filter completions based on current input (for better experience)
        return completions.stream()
                .filter(c -> c.toLowerCase(Locale.ROOT).startsWith(args[args.length - 1].toLowerCase(Locale.ROOT)))
                .collect(Collectors.toList());
    }
}
