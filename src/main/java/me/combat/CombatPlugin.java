package me.combat;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.event.entity.EntityExhaustionEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Vector;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.plugin.java.JavaPlugin;

import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

import net.kyori.adventure.text.event.ClickEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class CombatPlugin extends JavaPlugin implements Listener {

    private final Map<UUID, Long> combat = new HashMap<>();
    private final Map<UUID, Long> mace = new HashMap<>();
    private record TpRequest(UUID from, long end) {}
    private final Map<UUID, TpRequest> tpRequests = new HashMap<>(); // ключ - кому отправили
    private final List<String> maceIds = new ArrayList<>();
    private static final int MAX_MACES = 3;
    private final Map<UUID, Long> lunge = new HashMap<>();
    private final Map<UUID, Long> apple = new HashMap<>();

    @Override
    public void onEnable() {
        saveDefaultConfig();
        addEasyGapple();
        maceIds.addAll(YamlConfiguration.loadConfiguration(
                new File(getDataFolder(), "maces.yml")).getStringList("maces"));
        Bukkit.getScheduler().runTaskTimer(this, () -> Bukkit.getOnlinePlayers().forEach(this::checkItems), 20L, 10L);
        getServer().getPluginManager().registerEvents(this, this);
        Bukkit.getScheduler().runTaskTimer(this, this::updateBars, 0L, 5L);
    }

    // Облегчённое золотое яблоко: 4 слитка крестом вместо 8
    private void addEasyGapple() {
        ShapedRecipe recipe = new ShapedRecipe(
                new NamespacedKey(this, "easy_golden_apple"),
                new ItemStack(Material.GOLDEN_APPLE));
        recipe.shape(" G ", "GAG", " G ");
        recipe.setIngredient('G', Material.GOLD_INGOT);
        recipe.setIngredient('A', Material.APPLE);
        Bukkit.addRecipe(recipe);
    }

    // чтобы рецепт был виден в книге рецептов
    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        event.getPlayer().discoverRecipe(new NamespacedKey(this, "easy_golden_apple"));
    }

    private void updateBars() {
        combat.entrySet().removeIf(entry -> {
            Player player = Bukkit.getPlayer(entry.getKey());
            long left = secondsLeft(entry.getValue());
            if (player != null) {
                player.sendActionBar(Component.text("Combat " + left, NamedTextColor.RED));
            }
            return left == 0;
        });
    }

    private static long secondsLeft(long end) {
        return Math.max(0, (end - System.currentTimeMillis() + 999) / 1000);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onHit(EntityDamageByEntityEvent event) {
        if (!(event.getEntity() instanceof Player victim)) return;

        Player attacker = null;
        if (event.getDamager() instanceof Player p) {
            attacker = p;
        } else if (event.getDamager() instanceof Projectile projectile
                && projectile.getShooter() instanceof Player p) {
            attacker = p;
        }
        if (attacker == null || attacker.equals(victim)) return;

        tag(victim);
        tag(attacker);
    }

    private void tag(Player player) {
        if (player.getGameMode() == GameMode.CREATIVE || player.getGameMode() == GameMode.SPECTATOR) return;
        int seconds = getConfig().getInt("combat-seconds");
        combat.put(player.getUniqueId(), System.currentTimeMillis() + seconds * 1000L);
        player.sendActionBar(Component.text("Combat " + seconds, NamedTextColor.RED));
    }

    private boolean cooldownsActive(Player player) {
        if (!getConfig().getBoolean("only-in-combat")) return true;
        Long end = combat.get(player.getUniqueId());
        return end != null && secondsLeft(end) > 0;
    }

    /** true - действие нужно отменить, false - разрешено и кд запущен */
    private boolean onCooldown(Player player, Map<UUID, Long> map, String configKey, String name) {
        if (!cooldownsActive(player)) return false;
        Long end = map.get(player.getUniqueId());
        if (end != null && secondsLeft(end) > 0) {
            player.sendMessage(Component.text(
                    name + ": подожди " + secondsLeft(end) + " сек.", NamedTextColor.YELLOW));
            return true;
        }
        map.put(player.getUniqueId(),
                System.currentTimeMillis() + getConfig().getInt(configKey) * 1000L);
        return false;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEat(PlayerItemConsumeEvent event) {
        if (event.getItem().getType() != Material.ENCHANTED_GOLDEN_APPLE) return;
        Player player = event.getPlayer();
        if (!cooldownsActive(player)) return;

        if (onCooldown(player, apple, "apple-cooldown-seconds", "Зачарованное яблоко")) {
            event.setCancelled(true);
        } else {
            // серая полоска перезарядки на самом яблоке
            player.setCooldown(Material.ENCHANTED_GOLDEN_APPLE,
                    getConfig().getInt("apple-cooldown-seconds") * 20);
        }
    }

    private static boolean isLungeSpear(ItemStack item) {
        return item != null && item.containsEnchantment(Enchantment.LUNGE);
    }

    // Рывок копья: в 1.21.11 ловим его по расходу голода от зачарования
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onLunge(EntityExhaustionEvent event) {
        if (event.getExhaustionReason() != EntityExhaustionEvent.ExhaustionReason.ENCHANTMENT_EFFECT) return;
        if (!(event.getEntity() instanceof Player player)) return;
        if (!isLungeSpear(player.getInventory().getItemInMainHand())) return;

        if (onCooldown(player, lunge, "lunge-cooldown-seconds", "Рывок")) {
            event.setCancelled(true);
            // гасим рывок на следующем тике
            Bukkit.getScheduler().runTask(this, () -> player.setVelocity(
                    new Vector(0, Math.min(0, player.getVelocity().getY()), 0)));
        }
    }

    // Выход во время боя = смерть, вещи выпадают
    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        if (event.getReason() == PlayerQuitEvent.QuitReason.KICKED) return; // кик и рестарт не считаются
        Player player = event.getPlayer();
        Long end = combat.get(player.getUniqueId());
        if (end != null && secondsLeft(end) > 0 && !player.isDead()) {
            player.setHealth(0);
            Bukkit.broadcast(Component.text(player.getName() + " вышел во время боя и умер", NamedTextColor.RED));
        }
    }

    // Булава: после удара по игроку кд 60 секунд
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onMaceHit(EntityDamageByEntityEvent event) {
        if (!(event.getEntity() instanceof Player)) return;
        if (!(event.getDamager() instanceof Player attacker)) return;
        if (attacker.getInventory().getItemInMainHand().getType() != Material.MACE) return;
        Long end = mace.get(attacker.getUniqueId());
        if (end != null && secondsLeft(end) > 0) {
            event.setCancelled(true);
            attacker.sendMessage(Component.text(
                    "Булава: подожди " + secondsLeft(end) + " сек.", NamedTextColor.YELLOW));
            return;
        }
        int seconds = getConfig().getInt("mace-cooldown-seconds", 60);
        mace.put(attacker.getUniqueId(), System.currentTimeMillis() + seconds * 1000L);
        attacker.setCooldown(Material.MACE, seconds * 20);
    }

    @EventHandler
    public void onOpen(InventoryOpenEvent event) {
        if (event.getPlayer() instanceof Player player) checkItems(player);
    }

    // Лимит булав и запрет "Порыва ветра"
    private void checkItems(Player player) {
        checkInventory(player, player.getInventory());
        checkInventory(player, player.getEnderChest());
        ItemStack cursor = player.getItemOnCursor();
        if (!cursor.getType().isAir()) player.setItemOnCursor(checkItem(player, cursor));
    }

    private void checkInventory(Player player, Inventory inventory) {
        for (int i = 0; i < inventory.getSize(); i++) {
            ItemStack item = inventory.getItem(i);
            if (item == null || item.getType().isAir()) continue;
            ItemStack result = checkItem(player, item);
            if (!item.equals(result)) inventory.setItem(i, result);
        }
    }

    /** возвращает исправленный предмет или null, если его надо удалить */
    private ItemStack checkItem(Player player, ItemStack original) {
        ItemStack item = original.clone();
        item.removeEnchantment(Enchantment.WIND_BURST);
        if (item.getItemMeta() instanceof EnchantmentStorageMeta book
                && book.hasStoredEnchant(Enchantment.WIND_BURST)) {
            book.removeStoredEnchant(Enchantment.WIND_BURST);
            item.setItemMeta(book);
        }
        if (item.getType() != Material.MACE) return item;

        NamespacedKey key = new NamespacedKey(this, "mace_id");
        ItemMeta meta = item.getItemMeta();
        String id = meta.getPersistentDataContainer().get(key, PersistentDataType.STRING);
        if (id != null && maceIds.contains(id)) return item;

        if (maceIds.size() >= MAX_MACES) {
            player.sendMessage(Component.text(
                    "На сервере уже " + MAX_MACES + " булавы, новая исчезла", NamedTextColor.RED));
            return null;
        }
        if (id == null) id = UUID.randomUUID().toString();
        meta.getPersistentDataContainer().set(key, PersistentDataType.STRING, id);
        item.setItemMeta(meta);
        maceIds.add(id);
        saveMaces();
        return item;
    }

    private void saveMaces() {
        YamlConfiguration data = new YamlConfiguration();
        data.set("maces", maceIds);
        try {
            data.save(new File(getDataFolder(), "maces.yml"));
        } catch (IOException e) {
            getLogger().warning("Не удалось сохранить maces.yml: " + e.getMessage());
        }
    }

    // /tp ник, /tp accept, /tp no
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onTpCommand(PlayerCommandPreprocessEvent event) {
        String[] args = event.getMessage().trim().split("\\s+");
        if (!args[0].equalsIgnoreCase("/tp")) return;
        event.setCancelled(true);
        Player player = event.getPlayer();

        if (args.length != 2) {
            say(player, "Пиши: /tp ник, /tp accept или /tp no", NamedTextColor.YELLOW);
        } else if (args[1].equalsIgnoreCase("accept")) {
            answerTp(player, true);
        } else if (args[1].equalsIgnoreCase("no")) {
            answerTp(player, false);
        } else {
            sendTp(player, args[1]);
        }
    }

    private void sendTp(Player from, String name) {
        Player to = Bukkit.getPlayerExact(name);
        if (to == null || !from.canSee(to)) {
            say(from, "Игрок не в сети", NamedTextColor.RED);
            return;
        }
        if (to.equals(from)) {
            say(from, "Нельзя тепнуться к себе", NamedTextColor.RED);
            return;
        }
        if (inCombat(from) || inCombat(to)) {
            say(from, "Во время боя тп нельзя", NamedTextColor.RED);
            return;
        }
        tpRequests.put(to.getUniqueId(),
                new TpRequest(from.getUniqueId(), System.currentTimeMillis() + 60_000L));
        say(from, "Запрос отправлен игроку " + to.getName(), NamedTextColor.GREEN);
        say(to, from.getName() + " хочет к тебе тепнуться (60 сек.)", NamedTextColor.YELLOW);
        to.sendMessage(Component.text("Принять: /tp accept", NamedTextColor.GREEN)
                .clickEvent(ClickEvent.runCommand("/tp accept")));
        to.sendMessage(Component.text("Отклонить: /tp no", NamedTextColor.RED)
                .clickEvent(ClickEvent.runCommand("/tp no")));
    }

    private void answerTp(Player to, boolean accept) {
        TpRequest request = tpRequests.get(to.getUniqueId());
        Player from = request == null ? null : Bukkit.getPlayer(request.from());
        if (from == null || secondsLeft(request.end()) == 0) {
            tpRequests.remove(to.getUniqueId());
            say(to, "Нет активных запросов", NamedTextColor.RED);
            return;
        }
        if (accept && (inCombat(from) || inCombat(to))) {
            say(to, "Во время боя тп нельзя", NamedTextColor.RED);
            return;
        }
        tpRequests.remove(to.getUniqueId());
        if (accept) {
            from.teleportAsync(to.getLocation());
            say(from, to.getName() + " принял запрос", NamedTextColor.GREEN);
            say(to, from.getName() + " телепортируется к тебе", NamedTextColor.GREEN);
        } else {
            say(from, to.getName() + " отклонил запрос", NamedTextColor.RED);
            say(to, "Запрос отклонён", NamedTextColor.YELLOW);
        }
    }

    private boolean inCombat(Player player) {
        Long end = combat.get(player.getUniqueId());
        return end != null && secondsLeft(end) > 0;
    }

    private static void say(Player player, String text, NamedTextColor color) {
        player.sendMessage(Component.text(text, color));
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent event) {
        Player player = event.getEntity();
        UUID id = player.getUniqueId();
        combat.remove(id);
        mace.remove(id);
        player.setCooldown(Material.MACE, 0);
        apple.remove(id);
        lunge.remove(id);
        player.setCooldown(Material.ENCHANTED_GOLDEN_APPLE, 0);
        player.sendActionBar(Component.empty());
    }
}
