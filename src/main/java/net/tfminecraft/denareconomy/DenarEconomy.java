package net.tfminecraft.denareconomy;

import java.io.File;

import org.bukkit.Bukkit;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import net.tfminecraft.denareconomy.accounts.OfflineModifier;
import net.tfminecraft.denareconomy.drop.PlacedStone;
import net.tfminecraft.denareconomy.estate.EstateSupport;
import net.tfminecraft.denareconomy.ledger.AccountIds;
import net.tfminecraft.denareconomy.ledger.LegacyMigration;
import net.tfminecraft.denareconomy.ledger.Ledger;
import net.tfminecraft.denareconomy.loaders.CoinLoader;
import net.tfminecraft.denareconomy.loaders.DropLoader;
import net.tfminecraft.denareconomy.loaders.MessageLoader;
import net.tfminecraft.denareconomy.managers.CommandManager;
import net.tfminecraft.denareconomy.managers.MoneyManager;
import net.tfminecraft.denareconomy.managers.PlayerManager;

public class DenarEconomy extends JavaPlugin {
	
	public static DenarEconomy plugin;
	
	private final CommandManager commands = new CommandManager();
	
	private final CoinLoader coinLoader = new CoinLoader();
	private final DropLoader dropLoader = new DropLoader();
	private final MessageLoader messageLoader = new MessageLoader();
	
	private static final PlayerManager playerManager = new PlayerManager();
	private static final MoneyManager moneyManager = new MoneyManager();
	private static Ledger ledger = Ledger.unavailable();
	private BukkitTask checkpoints;
	
	@Override
	public void onEnable() {
		plugin = this;
		createFolders();
		createConfigs();
		messageLoader.load(this);
		coinLoader.loadCoins(new File(getDataFolder(), "coins.yml"));
		dropLoader.load(new File(getDataFolder(), "drops.yml"));
		ledger = Ledger.open(new File(getDataFolder(), "ledger.db"), getLogger(), AccountIds::frozen);
		// Commits are not synced one by one; this bounds what an OS crash can roll back (see Ledger).
		checkpoints = Bukkit.getScheduler().runTaskTimer(this, () -> ledger.checkpoint(),
				Ledger.CHECKPOINT_TICKS, Ledger.CHECKPOINT_TICKS);
		LegacyMigration migration = new LegacyMigration(ledger, getDataFolder(), getLogger());
		migration.importFiles();
		registerListeners();
		getCommand(commands.cmd1).setExecutor(commands);
		getCommand(commands.cmd2).setExecutor(commands);
		getCommand(commands.cmd1).setTabCompleter(commands);
		getCommand(commands.cmd2).setTabCompleter(commands);
		migration.start(this);
		commands.startCompletionRefresh(this);
		EstateSupport.start(this);
		OfflineModifier.load();
		for (Player p : Bukkit.getOnlinePlayers()) {
			OfflineModifier.remember(p.getName(), p.getUniqueId());
		}
	}

	@Override
	public void onDisable(){
		if (checkpoints != null) {
			checkpoints.cancel();
			checkpoints = null;
		}
		ledger.checkpoint();
		ledger.close();
		for (ArmorStand stand : moneyManager.getStandMap().values()) {
			if (stand != null && !stand.isDead()) stand.remove();
		}
		moneyManager.getStandMap().clear();

		for (int id : moneyManager.getTaskMap().values()) {
			Bukkit.getScheduler().cancelTask(id);
		}
		moneyManager.getTaskMap().clear();
	}

	
	public void loadConfigs() {
		messageLoader.reload();
		coinLoader.loadCoins(new File(getDataFolder(), "coins.yml"));
		dropLoader.load(new File(getDataFolder(), "drops.yml"));
	}
	
	public void registerListeners() {
		getServer().getPluginManager().registerEvents(playerManager, this);
		getServer().getPluginManager().registerEvents(moneyManager, this);
		getServer().getPluginManager().registerEvents(new PlacedStone(), this);
	}
	public void createFolders() {
		if (!getDataFolder().exists()) getDataFolder().mkdir();
		File subFolder = new File(getDataFolder(), "Data");
		if(!subFolder.exists()) subFolder.mkdir();
	}
	public void createConfigs() {
		String[] files = {
				"coins.yml",
				"drops.yml"
				};
		for(String s : files) {
			File newConfigFile = new File(getDataFolder(), s);
	        if (!newConfigFile.exists()) {
	        	newConfigFile.getParentFile().mkdirs();
	            saveResource(s, false);
	        }
		}
	}
	
	public static MoneyManager getMoneyManager() {
		return moneyManager;
	}

	/** The open ledger, or a closed one before enable and after disable. Use {@code Denars} instead. */
	public static Ledger getLedger() {
		return ledger;
	}

	/** Replaces the ledger. For the plugin's lifecycle and tests. */
	public static void setLedger(Ledger replacement) {
		ledger = replacement;
	}
}
