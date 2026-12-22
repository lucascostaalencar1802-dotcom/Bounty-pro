package br.oficial1.bounty;

import net.milkbowl.vault.economy.Economy;
import net.milkbowl.vault.economy.EconomyResponse;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

public final class Oficial1Bounty extends JavaPlugin implements Listener {

    private Economy economy;
    private UUID targetId;
    private String targetName;
    private double reward;
    private long lastIncreaseMillis;
    private boolean huntRunning;

    private final NumberFormat moneyFormat =
            NumberFormat.getNumberInstance(Locale.forLanguageTag("pt-BR"));

    @Override
    public void onEnable() {
        saveDefaultConfig();

        if (!setupEconomy()) {
            getLogger().severe("Vault ou um plugin de economia compatível não foi encontrado. Plugin desativado.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        loadState();
        getServer().getPluginManager().registerEvents(this, this);

        if (getCommand("bounty") != null) {
            getCommand("bounty").setExecutor(this);
        }

        if (huntRunning && targetId != null) {
            applyOfflineTime();
            announce("status", null, null);
        } else {
            huntRunning = false;
            targetId = null;
            targetName = null;
            reward = getConfig().getDouble("initial-reward", 200000.0);
            saveState();
        }

        // Confere a recompensa a cada segundo. O relógio usa timestamp real,
        // então o período também conta durante desligamentos e ausência do alvo.
        Bukkit.getScheduler().runTaskTimer(this, this::processTime, 20L, 20L);
        Bukkit.getScheduler().runTask(this, this::tryStartAutomatically);

        getLogger().info("Oficial1Bounty ativado. Economia Vault conectada.");
    }

    @Override
    public void onDisable() {
        saveState();
    }

    private boolean setupEconomy() {
        if (getServer().getPluginManager().getPlugin("Vault") == null) return false;
        RegisteredServiceProvider<Economy> registration =
                getServer().getServicesManager().getRegistration(Economy.class);
        if (registration == null) return false;
        economy = registration.getProvider();
        return economy != null;
    }

    private void loadState() {
        targetId = null;
        String id = getConfig().getString("state.target-uuid", "");
        if (id != null && !id.isBlank()) {
            try {
                targetId = UUID.fromString(id);
            } catch (IllegalArgumentException ignored) {
                getLogger().warning("UUID de alvo inválido no state.yml/config.yml. A caçada será reiniciada.");
            }
        }

        targetName = getConfig().getString("state.target-name", "");
        reward = getConfig().getDouble("state.reward",
                getConfig().getDouble("initial-reward", 200000.0));
        lastIncreaseMillis = getConfig().getLong("state.last-increase", 0L);
        huntRunning = getConfig().getBoolean("state.running", false);

        if (reward < 0) reward = getConfig().getDouble("initial-reward", 200000.0);
        if (lastIncreaseMillis <= 0) lastIncreaseMillis = System.currentTimeMillis();
    }

    private void saveState() {
        getConfig().set("state.target-uuid", targetId == null ? "" : targetId.toString());
        getConfig().set("state.target-name", targetName == null ? "" : targetName);
        getConfig().set("state.reward", reward);
        getConfig().set("state.last-increase", lastIncreaseMillis);
        getConfig().set("state.running", huntRunning);
        saveConfig();
    }

    private long intervalMillis() {
        long minutes = Math.max(1L, getConfig().getLong("increase-interval-minutes", 10L));
        return minutes * 60_000L;
    }

    private void applyOfflineTime() {
        if (!huntRunning || targetId == null) return;
        long now = System.currentTimeMillis();
        if (lastIncreaseMillis <= 0) lastIncreaseMillis = now;

        long elapsedIntervals = (now - lastIncreaseMillis) / intervalMillis();
        if (elapsedIntervals <= 0) return;

        double increase = getConfig().getDouble("increase-amount", 50000.0);
        reward += increase * elapsedIntervals;
        lastIncreaseMillis += elapsedIntervals * intervalMillis();
        saveState();

        String name = currentTargetName();
        announce("increase", name, null);
        if (elapsedIntervals > 1) {
            getLogger().info("A recompensa acumulou " + elapsedIntervals
                    + " aumentos durante o tempo offline.");
        }
    }

    private void processTime() {
        if (!huntRunning || targetId == null) {
            tryStartAutomatically();
            return;
        }
        applyOfflineTime();
    }

    private void tryStartAutomatically() {
        if (huntRunning || Bukkit.getOnlinePlayers().size() <
                Math.max(2, getConfig().getInt("minimum-players", 2))) return;
        chooseNewTarget(null);
    }

    private void chooseNewTarget(UUID previousTarget) {
        int minimum = Math.max(2, getConfig().getInt("minimum-players", 2));
        List<Player> candidates = new ArrayList<>(Bukkit.getOnlinePlayers());
        if (candidates.size() < minimum) {
            broadcast("waiting", null, null);
            return;
        }

        if (previousTarget != null && candidates.size() > 1) {
            candidates.removeIf(p -> p.getUniqueId().equals(previousTarget));
        }
        if (candidates.isEmpty()) return;

        Player selected = candidates.get(ThreadLocalRandom.current().nextInt(candidates.size()));
        targetId = selected.getUniqueId();
        targetName = selected.getName();
        reward = getConfig().getDouble("initial-reward", 200000.0);
        lastIncreaseMillis = System.currentTimeMillis();
        huntRunning = true;
        saveState();
        announce("started", targetName, null);
    }

    private String currentTargetName() {
        if (targetId == null) return "ninguém";
        Player online = Bukkit.getPlayer(targetId);
        if (online != null) targetName = online.getName();
        if (targetName == null || targetName.isBlank()) {
            OfflinePlayer offline = Bukkit.getOfflinePlayer(targetId);
            targetName = offline.getName() == null ? "jogador" : offline.getName();
        }
        return targetName;
    }

    @EventHandler
    public void onTargetDeath(PlayerDeathEvent event) {
        if (!huntRunning || targetId == null) return;
        Player victim = event.getEntity();
        if (!victim.getUniqueId().equals(targetId)) return;

        Player killer = victim.getKiller();
        if (killer == null || killer.getUniqueId().equals(targetId)) return;

        applyOfflineTime();
        double prize = reward;
        EconomyResponse response = economy.depositPlayer(killer, prize);

        if (response == null || !response.transactionSuccess()) {
            broadcast("economy-error", null, null);
            getLogger().severe("Falha ao pagar a recompensa para " + killer.getName()
                    + ": " + (response == null ? "resposta nula" : response.errorMessage));
            return;
        }

        String defeatedName = currentTargetName();
        huntRunning = false;
        targetId = null;
        targetName = null;
        reward = getConfig().getDouble("initial-reward", 200000.0);
        lastIncreaseMillis = System.currentTimeMillis();
        saveState();

        String message = getConfig().getString("messages.killed",
                "&a{killer} derrotou {target} e recebeu &6${reward}&a!");
        broadcastRaw(message.replace("{killer}", killer.getName())
                .replace("{target}", defeatedName)
                .replace("{reward}", formatMoney(prize)));

        // Escolhe o próximo alvo após o evento de morte, sem selecionar o vencedor
        Bukkit.getScheduler().runTask(this, () -> chooseNewTarget(killer.getUniqueId()));
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        if (huntRunning && targetId != null &&
                event.getPlayer().getUniqueId().equals(targetId)) {
            applyOfflineTime();
            send(event.getPlayer(), "joined-target", currentTargetName(), null);
        }
        Bukkit.getScheduler().runTask(this, this::tryStartAutomatically);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0 || args[0].equalsIgnoreCase("status")) {
            if (!huntRunning || targetId == null) {
                send(sender, "no-target", null, null);
            } else {
                applyOfflineTime();
                send(sender, "status", currentTargetName(), null);
            }
            return true;
        }

        if (!sender.hasPermission("oficial1bounty.admin")) {
            send(sender, "no-permission", null, null);
            return true;
        }

        if (args[0].equalsIgnoreCase("iniciar")) {
            if (huntRunning) {
                send(sender, "already-running", null, null);
            } else {
                int minimum = Math.max(2, getConfig().getInt("minimum-players", 2));
                if (Bukkit.getOnlinePlayers().size() < minimum) {
                    send(sender, "not-enough-players", null, null);
                } else {
                    chooseNewTarget(null);
                }
            }
            return true;
        }

        if (args[0].equalsIgnoreCase("parar")) {
            huntRunning = false;
            targetId = null;
            targetName = null;
            reward = getConfig().getDouble("initial-reward", 200000.0);
            lastIncreaseMillis = System.currentTimeMillis();
            saveState();
            broadcast("stopped", null, null);
            return true;
        }

        send(sender, "usage", null, null);
        return true;
    }

    private void announce(String key, String target, String killer) {
        broadcast(key, target, killer);
    }

    private void broadcast(String key, String target, String killer) {
        String message = getConfig().getString("messages." + key, "");
        if (message == null || message.isBlank()) return;
        broadcastRaw(replace(message, target, killer));
    }

    private void send(CommandSender sender, String key, String target, String killer) {
        String message = getConfig().getString("messages." + key, "");
        if (message == null || message.isBlank()) return;
        sender.sendMessage(color(prefix() + replace(message, target, killer)));
    }

    private String replace(String message, String target, String killer) {
        return message.replace("{target}", target == null ? currentTargetName() : target)
                .replace("{killer}", killer == null ? "" : killer)
                .replace("{reward}", formatMoney(reward))
                .replace("{minimum}", String.valueOf(
                        Math.max(2, getConfig().getInt("minimum-players", 2))));
    }

    private void broadcastRaw(String message) {
        Bukkit.broadcastMessage(color(prefix() + message));
    }

    private String prefix() {
        return getConfig().getString("messages.prefix", "&6&lOFICIAL1 &8» ");
    }

    private String formatMoney(double amount) {
        return moneyFormat.format(amount);
    }

    private String color(String text) {
        return ChatColor.translateAlternateColorCodes('&', text);
    }
}
