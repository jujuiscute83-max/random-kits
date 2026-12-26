package kits;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.title.Title;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.command.*;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.*;
import org.bukkit.event.player.*;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionType;

public class RandomKits extends JavaPlugin implements Listener {
    private static class Kit {
        String name;
        final Map<Integer, ItemStack> items = new HashMap<>();
        final Set<Material> allowed = new HashSet<>();
        final Map<Material, Map<Enchantment, Integer>> caps = new HashMap<>();
        final Set<PotionType> potions = new HashSet<>();
    }

    private final Map<String, Kit> kits = new LinkedHashMap<>();
    private final Set<String> restricted = new HashSet<>();
    private UUID king;
    private ItemDisplay crown;

    @Override
    public void onEnable() {
        YamlConfiguration yml = YamlConfiguration.loadConfiguration(
                new InputStreamReader(Objects.requireNonNull(getResource("kits.yml")), StandardCharsets.UTF_8));
        restricted.addAll(yml.getStringList("restricted"));
        ConfigurationSection all = yml.getConfigurationSection("kits");
        for (String id : all.getKeys(false)) {
            Kit kit = new Kit();
            kit.name = all.getString(id + ".name");
            ConfigurationSection items = all.getConfigurationSection(id + ".items");
            for (String slot : items.getKeys(false)) {
                String[] parts = items.getString(slot).split(" (?=\\d+$)");
                ItemStack item = Bukkit.getItemFactory().createItemStack(parts[0]);
                if (parts.length > 1) item.setAmount(Integer.parseInt(parts[1]));
                kit.items.put(Integer.parseInt(slot), item);
                kit.allowed.add(item.getType());
                Map<Enchantment, Integer> cap = kit.caps.computeIfAbsent(item.getType(), m -> new HashMap<>());
                item.getEnchantments().forEach((e, level) -> cap.merge(e, level, Math::max));
                if (item.getItemMeta() instanceof PotionMeta pm && pm.getBasePotionType() != null)
                    kit.potions.add(pm.getBasePotionType());
            }
            kits.put(id, kit);
        }
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getScheduler().runTaskTimer(this, this::tick, 1L, 1L);
    }

    @Override
    public void onDisable() {
        if (crown != null) crown.remove();
        if (king != null && Bukkit.getPlayer(king) != null) Bukkit.getPlayer(king).setGlowing(false);
    }

    private Kit current() { return kits.get(getConfig().getString("current", "")); }

    private boolean banned(Player p, ItemStack item) {
        Kit kit = current();
        if (kit == null || item == null || item.getType().isAir()) return false;
        if (p.getGameMode() == GameMode.CREATIVE || p.getGameMode() == GameMode.SPECTATOR) return false;
        Material type = item.getType();
        String key = type.getKey().getKey();
        if (!kit.allowed.contains(type)) return restricted.contains(key) || key.endsWith("_bed");
        if (item.getItemMeta() instanceof PotionMeta pm
                && (pm.hasCustomEffects() || !kit.potions.contains(pm.getBasePotionType()))) return true;
        Map<Enchantment, Integer> cap = kit.caps.get(type);
        return item.getEnchantments().entrySet().stream()
                .anyMatch(e -> e.getValue() > cap.getOrDefault(e.getKey(), 0));
    }

    private void give(Player p) {
        Kit kit = current();
        if (kit == null) return;
        p.getInventory().clear();
        p.setItemOnCursor(null);
        kit.items.forEach((slot, item) -> p.getInventory().setItem(slot, item.clone()));
        getConfig().set("seen." + p.getUniqueId(), getConfig().getInt("round"));
        saveConfig();
        p.showTitle(Title.title(Component.text(kit.name, NamedTextColor.GOLD), Component.text("Your random kit")));
        p.sendMessage(Component.text("You got the " + kit.name + " kit", NamedTextColor.GOLD));
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length != 1) return false;
        switch (args[0].toLowerCase()) {
            case "random" -> {
                List<String> pool = new ArrayList<>(kits.keySet());
                if (!getConfig().getBoolean("rolled")) pool.remove("crystal");
                getConfig().set("current", pool.get(new Random().nextInt(pool.size())));
                getConfig().set("rolled", true);
                getConfig().set("round", getConfig().getInt("round") + 1);
                saveConfig();
                Bukkit.getOnlinePlayers().forEach(this::give);
            }
            case "regive" -> Bukkit.getOnlinePlayers().forEach(this::give);
            case "stop" -> {
                getConfig().set("current", null);
                saveConfig();
                Bukkit.getOnlinePlayers().forEach(p -> p.getInventory().clear());
            }
            case "newseason" -> {
                getConfig().set("rolled", false);
                getConfig().set("kills", null);
                saveConfig();
                setKing(null);
            }
            default -> { return false; }
        }
        sender.sendMessage("Done.");
        return true;
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        p.setGlowing(false);
        boolean exempt = p.getGameMode() == GameMode.CREATIVE || p.getGameMode() == GameMode.SPECTATOR;
        if (!exempt && getConfig().getInt("seen." + p.getUniqueId()) != getConfig().getInt("round")) give(p);
    }

    // Blocking use: items stay in the inventory
    @EventHandler(priority = EventPriority.HIGH)
    public void onInteract(PlayerInteractEvent e) {
        if (!banned(e.getPlayer(), e.getItem())) return;
        e.setUseItemInHand(Event.Result.DENY);
        Block b = e.getClickedBlock();
        if (b != null && b.getType() == Material.RESPAWN_ANCHOR) e.setCancelled(true);
    }

    @EventHandler public void onPlace(BlockPlaceEvent e) {
        if (banned(e.getPlayer(), e.getItemInHand())) e.setCancelled(true);
    }

    @EventHandler public void onBucket(PlayerBucketEmptyEvent e) {
        if (banned(e.getPlayer(), e.getPlayer().getInventory().getItem(e.getHand()))) e.setCancelled(true);
    }

    @EventHandler public void onConsume(PlayerItemConsumeEvent e) {
        if (banned(e.getPlayer(), e.getItem())) e.setCancelled(true);
    }

    @EventHandler public void onShoot(EntityShootBowEvent e) {
        if (e.getEntity() instanceof Player p && (banned(p, e.getBow()) || banned(p, e.getConsumable()))) e.setCancelled(true);
    }

    @EventHandler public void onHit(EntityDamageByEntityEvent e) {
        if (e.getDamager() instanceof Player p && banned(p, p.getInventory().getItemInMainHand())) e.setCancelled(true);
    }

    @EventHandler public void onTotem(EntityResurrectEvent e) {
        if (e.getEntity() instanceof Player p && e.getHand() != null && banned(p, p.getInventory().getItem(e.getHand())))
            e.setCancelled(true);
    }

    @EventHandler public void onGlide(EntityToggleGlideEvent e) {
        if (e.isGliding() && e.getEntity() instanceof Player p && banned(p, p.getInventory().getChestplate()))
            e.setCancelled(true);
    }

    // Crown
    private int kills(UUID id) { return getConfig().getInt("kills." + id); }

    @EventHandler public void onDeath(PlayerDeathEvent e) {
        Player victim = e.getEntity();
        Player killer = victim.getKiller();
        if (killer == null || killer.equals(victim)) return;
        int gain = 1 + (victim.getUniqueId().equals(king) ? kills(king) : 0);
        getConfig().set("kills." + killer.getUniqueId(), kills(killer.getUniqueId()) + gain);
        saveConfig();
    }

    private void setKing(Player next) {
        Player old = king == null ? null : Bukkit.getPlayer(king);
        if (old != null) old.setGlowing(false);
        king = next == null ? null : next.getUniqueId();
        if (next != null) Bukkit.broadcast(Component.text(next.getName() + " now holds the crown", NamedTextColor.GOLD));
    }

    private void tick() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            PlayerInventory inv = p.getInventory();
            ItemStack[] armor = inv.getArmorContents();
            for (int i = 0; i < armor.length; i++) {
                if (!banned(p, armor[i])) continue;
                // Take it off but keep it; drop it only if the inventory is full
                inv.setItem(36 + i, null);
                inv.addItem(armor[i]).values().forEach(left -> p.getWorld().dropItem(p.getLocation(), left));
            }
        }
        Player holder = king == null ? null : Bukkit.getPlayer(king);
        Player best = holder;
        for (Player p : Bukkit.getOnlinePlayers())
            if (kills(p.getUniqueId()) > (best == null ? 0 : kills(best.getUniqueId()))) best = p;
        if (best != holder) setKing(best);
        if (best == null || best.isDead() || best.getGameMode() == GameMode.SPECTATOR) {
            if (crown != null) crown.remove();
            crown = null;
            return;
        }
        best.setGlowing(true);
        Location at = best.getLocation().add(0, 2.3, 0);
        at.setPitch(0);
        if (crown == null || !crown.isValid() || crown.getWorld() != at.getWorld()) {
            if (crown != null) crown.remove();
            crown = at.getWorld().spawn(at, ItemDisplay.class, d -> {
                d.setItemStack(new ItemStack(Material.GOLDEN_HELMET));
                d.setPersistent(false);
                d.setTeleportDuration(2);
            });
        } else crown.teleport(at);
    }
}
