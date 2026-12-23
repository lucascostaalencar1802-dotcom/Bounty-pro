
package br.oficial1.bounty;

import net.milkbowl.vault.economy.Economy;
import net.milkbowl.vault.economy.EconomyResponse;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.OfflinePlayer;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarStyle;
import org.bukkit.boss.BossBar;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

public final class Oficial1Bounty extends JavaPlugin implements Listener {

    private Economy economy;
    private BossBar huntBar;

    private UUID targetId;
    private UUID glowingTargetId;
    private String targetName;

    private double reward;
    private long lastIncreaseMillis;
    private boolean huntRunning;

    private final Map<UUID, Boolean> previousGlow = new HashMap<>();

    private final NumberFormat moneyFormat =
            NumberFormat.getNumberInstance(Locale.forLanguageTag("pt-BR"));

    @Override
    public void onEnable() {
        saveDefaultConfig();

        if (!setupEconomy()) {
            getLogger().severe("Vault ou economia não encontrada. Plugin desativado.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        huntBar = Bukkit.createBossBar(
                "§c☠ CAÇADA ATIVA",
                BarColor.RED,
                BarStyle.SOLID
        );

        huntBar.setVisible(false);

        loadState();

        getServer().getPluginManager().registerEvents(this, this);

        if (getCommand("bounty") != null) {
            getCommand("bounty").setExecutor(this);
        }

        for (Player player : Bukkit.getOnlinePlayers()) {
            huntBar.addPlayer(player);
        }

        if (huntRunning && targetId != null) {
            applyOfflineTime();
            updateHuntVisuals();
            announce("status", null, null);
        } else {
            huntRunning = false;
            targetId = null;
            targetName = null;
            reward = getConfig().getDouble("initial-reward", 200000.0);
            saveState();
        }

        Bukkit.getScheduler().runTaskTimer(
                this,
                () -> {
                    processTime();
                    updateHuntVisuals();
                },
                20L,
                20L
        );

        Bukkit.getScheduler().runTask(this, this::tryStartAutomatically);

        getLogger().info("Oficial1Bounty ativado com BossBar e brilho!");
    }

    @Override
    public void onDisable() {
        removeHuntVisuals();
        saveState();
    }

    private boolean setupEconomy() {
        if (getServer().getPluginManager().getPlugin("Vault") == null) {
            return false;
        }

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
                getLogger().warning("UUID inválido. Caçada será reiniciada.");
            }
        }

        targetName = getConfig().getString("state.target-name", "");

        reward = getConfig().getDouble(
                "state.reward",
                getConfig().getDouble("initial-reward", 200000.0)
        );

        lastIncreaseMillis = getConfig().getLong("state.last-increase", 0L);
        huntRunning = getConfig().getBoolean("state.running", false);

        if (reward < 0) {
            reward = getConfig().getDouble("initial-reward", 200000.0);
        }

        if (lastIncreaseMillis <= 0) {
            lastIncreaseMillis = System.currentTimeMillis();
        }

        if (targetId == null) {
            huntRunning = false;
        }
    }

    private void saveState() {
        getConfig().set(
                "state.target-uuid",
                targetId == null ? "" : targetId.toString()
        );

        getConfig().set(
                "state.target-name",
                targetName == null ? "" : targetName
        );

        getConfig().set("state.reward", reward);
        getConfig().set("state.last-increase", lastIncreaseMillis);
        getConfig().set("state.running", huntRunning);

        saveConfig();
    }

    private long intervalMillis() {
        long minutes = Math.max(
                1L,
                getConfig().getLong("increase-interval-minutes", 2L)
        );

        return minutes * 60_000L;
    }

    private void applyOfflineTime() {
        if (!huntRunning || targetId == null) return;

        long now = System.currentTimeMillis();

        if (lastIncreaseMillis <= 0) {
            lastIncreaseMillis = now;
        }

        long elapsedIntervals =
                (now - lastIncreaseMillis) / intervalMillis();

        if (elapsedIntervals <= 0) return;

        double increase = Math.max(
                0.0,
                getConfig().getDouble("increase-amount", 100000.0)
        );

        reward += increase * elapsedIntervals;

        lastIncreaseMillis += elapsedIntervals * intervalMillis();

        saveState();

        announce("increase", currentTargetName(), null);
    }

    private void processTime() {
        if (!huntRunning || targetId == null) {
            tryStartAutomatically();
            return;
        }

        applyOfflineTime();
    }

    private void tryStartAutomatically() {
        if (huntRunning) return;

        int minimum = Math.max(
                2,
                getConfig().getInt("minimum-players", 2)
        );

        if (Bukkit.getOnlinePlayers().size() < minimum) return;

        chooseNewTarget(null);
    }

    private void chooseNewTarget(UUID previousTarget) {
        int minimum = Math.max(
                2,
                getConfig().getInt("minimum-players", 2)
        );

        List<Player> candidates =
                new ArrayList<>(Bukkit.getOnlinePlayers());

        if (candidates.size() < minimum) {
            broadcast("waiting", null, null);
            return;
        }

        if (previousTarget != null && candidates.size() > 1) {
            candidates.removeIf(
                    player -> player.getUniqueId().equals(previousTarget)
            );
        }

        if (candidates.isEmpty()) return;

        Player selected = candidates.get(
                ThreadLocalRandom.current().nextInt(candidates.size())
        );

        targetId = selected.getUniqueId();
        targetName = selected.getName();

        reward = getConfig().getDouble("initial-reward", 200000.0);
        lastIncreaseMillis = System.currentTimeMillis();
        huntRunning = true;

        saveState();

        announce("started", targetName, null);
        updateHuntVisuals();
    }

    private String currentTargetName() {
        if (targetId == null) return "ninguém";

        Player online = Bukkit.getPlayer(targetId);

        if (online != null) {
            targetName = online.getName();
        }

        if (targetName == null || targetName.isBlank()) {
            OfflinePlayer offline = Bukkit.getOfflinePlayer(targetId);

            targetName = offline.getName() == null
                    ? "jogador"
                    : offline.getName();
        }

        return targetName;
    }

    private void updateHuntVisuals() {
        if (huntBar == null) return;

        if (!huntRunning || targetId == null) {
            removeHuntVisuals();
            return;
        }

        if (glowingTargetId != null &&
                !glowingTargetId.equals(targetId)) {
            restoreGlow(glowingTargetId);
            glowingTargetId = null;
        }

        Player target = Bukkit.getPlayer(targetId);

        if (target != null) {
            if (!previousGlow.containsKey(targetId)) {
                previousGlow.put(targetId, target.isGlowing());
            }

            target.setGlowing(true);
            glowingTargetId = targetId;
        }

        String title = "§c☠ CAÇADO: §f" + currentTargetName()
                + " §8| §6RECOMPENSA: §a$" + formatMoney(reward);

        huntBar.setTitle(title);
        huntBar.setProgress(1.0);
        huntBar.setVisible(true);
    }

    private void restoreGlow(UUID id) {
        Boolean wasGlowing = previousGlow.remove(id);
        Player player = Bukkit.getPlayer(id);

        if (player != null && wasGlowing != null) {
            player.setGlowing(wasGlowing);
        }
    }

    private void removeHuntVisuals() {
        if (glowingTargetId != null) {
            restoreGlow(glowingTargetId);
            glowingTargetId = null;
        }

        if (huntBar != null) {
            huntBar.setVisible(false);
        }
    }

    @EventHandler
    public void onTargetDeath(PlayerDeathEvent event) {
        if (!huntRunning || targetId == null) return;

        Player victim = event.getEntity();

        if (!victim.getUniqueId().equals(targetId)) return;

        Player killer = victim.getKiller();

        if (killer == null ||
                killer.getUniqueId().equals(targetId)) {
            return;
        }

        applyOfflineTime();

        double prize = reward;

        EconomyResponse response =
                economy.depositPlayer(killer, prize);

        if (response == null || !response.transactionSuccess()) {
            broadcast("economy-error", null, null);

            getLogger().severe(
                    "Falha ao pagar recompensa: " + killer.getName()
            );

            return;
        }

        String defeatedName = currentTargetName();

        removeHuntVisuals();

        huntRunning = false;
        targetId = null;
        targetName = null;

        reward = getConfig().getDouble("initial-reward", 200000.0);
        lastIncreaseMillis = System.currentTimeMillis();

        saveState();

        String message = getConfig().getString(
                "messages.killed",
                "&a{killer} derrotou {target} e recebeu &6${reward}&a!"
        );

        broadcastRaw(
                message.replace("{killer}", killer.getName())
                        .replace("{target}", defeatedName)
                        .replace("{reward}", formatMoney(prize))
        );

        Bukkit.getScheduler().runTask(
                this,
                () -> chooseNewTarget(killer.getUniqueId())
        );
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();

        huntBar.addPlayer(player);

        if (huntRunning && targetId != null &&
                player.getUniqueId().equals(targetId)) {
            applyOfflineTime();
            send(player, "joined-target", currentTargetName(), null);
        } else if (previousGlow.containsKey(player.getUniqueId())) {
            restoreGlow(player.getUniqueId());
        }

        updateHuntVisuals();

        Bukkit.getScheduler().runTask(
                this,
                this::tryStartAutomatically
        );
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        huntBar.removePlayer(event.getPlayer());
    }

    @Override
    public boolean onCommand(
            CommandSender sender,
            Command command,
            String label,
            String[] args
    ) {
        if (args.length == 0 ||
                args[0].equalsIgnoreCase("status")) {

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
                int minimum = Math.max(
                        2,
                        getConfig().getInt("minimum-players", 2)
                );

                if (Bukkit.getOnlinePlayers().size() < minimum) {
                    send(sender, "not-enough-players", null, null);
                } else {
                    chooseNewTarget(null);
                }
            }

            return true;
        }

        if (args[0].equalsIgnoreCase("parar")) {
            removeHuntVisuals();

            huntRunning = false;
            targetId = null;
            targetName = null;

            reward = getConfig().getDouble(
                    "initial-reward", 200000.0
            );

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

    private void broadcast(
            String key,
            String target,
            String killer
    ) {
        String message = getConfig().getString(
                "messages." + key, ""
        );

        if (message == null || message.isBlank()) return;

        broadcastRaw(replace(message, target, killer));
    }

    private void send(
            CommandSender sender,
            String key,
            String target,
            String killer
    ) {
        String message = getConfig().getString(
                "messages." + key, ""
        );

        if (message == null || message.isBlank()) return;

        sender.sendMessage(
                color(prefix() + replace(message, target, killer))
        );
    }

    private String replace(
            String message,
            String target,
            String killer
    ) {
        return message
                .replace(
                        "{target}",
                        target == null ? currentTargetName() : target
                )
                .replace("{killer}", killer == null ? "" : killer)
                .replace("{reward}", formatMoney(reward))
                .replace(
                        "{minimum}",
                        String.valueOf(
                                Math.max(
                                        2,
                                        getConfig().getInt(
                                                "minimum-players", 2
                                        )
                                )
                        )
                );
    }

    private void broadcastRaw(String message) {
        Bukkit.broadcastMessage(color(prefix() + message));
    }

    private String prefix() {
        return getConfig().getString(
                "messages.prefix",
                "&6&lOFICIAL1 &8» "
        );
    }

    private String formatMoney(double amount) {
        return moneyFormat.format(amount);
    }

    private String color(String text) {
        return ChatColor.translateAlternateColorCodes('&', text);
    }
}
