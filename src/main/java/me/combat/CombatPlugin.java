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
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Vector;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

public final class CombatPlugin extends JavaPlugin implements Listener {

    private final Map<UUID, Long> combat = new HashMap<>();
    private final Map<UUID, Long> swap = new HashMap<>();
    private final Map<UUID, Long> lunge = new HashMap<>();
    private final Map<UUID, Long> apple = new HashMap<>();

    @Override
    public void onEnable() {
        saveDefaultConfig();
        addEasyGapple();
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

    // Свап клавишей F
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onSwap(PlayerSwapHandItemsEvent event) {
        if (onCooldown(event.getPlayer(), swap, "swap-cooldown-seconds", "Свап")) {
            event.setCancelled(true);
        }
    }

    // Свап клавишей F внутри инвентаря
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onInventorySwap(InventoryClickEvent event) {
        if (event.getClick() != ClickType.SWAP_OFFHAND) return;
        if (event.getWhoClicked() instanceof Player player
                && onCooldown(player, swap, "swap-cooldown-seconds", "Свап")) {
            event.setCancelled(true);
        }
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

    // Пока идёт кд рывка, на копьё свапнуться нельзя
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onHeld(PlayerItemHeldEvent event) {
        Player player = event.getPlayer();
        if (!cooldownsActive(player)) return;
        if (!isLungeSpear(player.getInventory().getItem(event.getNewSlot()))) return;

        Long end = lunge.get(player.getUniqueId());
        if (end != null && secondsLeft(end) > 0) {
            event.setCancelled(true);
            player.sendMessage(Component.text(
                    "Копьё: подожди " + secondsLeft(end) + " сек.", NamedTextColor.YELLOW));
        }
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent event) {
        Player player = event.getEntity();
        UUID id = player.getUniqueId();
        combat.remove(id);
        swap.remove(id);
        apple.remove(id);
        lunge.remove(id);
        player.setCooldown(Material.ENCHANTED_GOLDEN_APPLE, 0);
        player.sendActionBar(Component.empty());
    }
}
