package fr.ragesmp;

import com.destroystokyo.paper.event.entity.EntityKnockbackByEntityEvent;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerAnimationEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.block.Action;
import org.bukkit.event.EventPriority;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.Material;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.NamespacedKey;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.entity.LivingEntity;
import org.bukkit.Sound;
import org.bukkit.Particle;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.*;

public final class RageSMP extends JavaPlugin implements Listener, TabExecutor {

    private final Map<UUID, Integer> rage = new HashMap<>();

    // Blood Combo (Rage 1) state.
    private final Map<UUID, UUID> comboTarget = new HashMap<>();
    private final Map<UUID, Integer> comboHits = new HashMap<>();
    private final Set<UUID> criticalMode = new HashSet<>();

    // Timestamp (ms) of each player's last landed melee hit, used to detect missed swings.
    private final Map<UUID, Long> lastHitTime = new HashMap<>();

    // Ultimate (Rage 5) state.
    private final Map<UUID, Integer> ultStreak = new HashMap<>();   // consecutive sword hits without a miss
    private final Set<UUID> ultReady = new HashSet<>();             // Ultimate earned, not yet activated
    private final Map<UUID, Long> ultimateEnd = new HashMap<>();    // Ultimate active until this time (ms)

    private NamespacedKey rageKey;
    private NamespacedKey rageShardKey;
    private NamespacedKey shardRecipeKey;
    private NamespacedKey crownKey;   // marker put on the Rage Crown by the RageWeapons plugin
    private final java.util.Set<UUID> strengthGiven = new java.util.HashSet<>();
    private NamespacedKey rageArmorKey;   // marks armor pieces upgraded to netherite by Rage 5

    // Diamond <-> netherite armor (Rage 5 upgrades what you wear, and it goes back afterwards).
    private static final Map<Material, Material> ARMOR_UP = new EnumMap<>(Material.class);
    private static final Map<Material, Material> ARMOR_DOWN = new EnumMap<>(Material.class);
    static {
        ARMOR_UP.put(Material.DIAMOND_HELMET, Material.NETHERITE_HELMET);
        ARMOR_UP.put(Material.DIAMOND_CHESTPLATE, Material.NETHERITE_CHESTPLATE);
        ARMOR_UP.put(Material.DIAMOND_LEGGINGS, Material.NETHERITE_LEGGINGS);
        ARMOR_UP.put(Material.DIAMOND_BOOTS, Material.NETHERITE_BOOTS);
        ARMOR_UP.forEach((diamond, netherite) -> ARMOR_DOWN.put(netherite, diamond));
    }

    @Override
    public void onEnable() {
        saveDefaultConfig();
        rageKey = new NamespacedKey(this, "rage");
        rageShardKey = new NamespacedKey(this, "rage_shard_amount");
        rageArmorKey = new NamespacedKey(this, "rage_armor");
        crownKey = NamespacedKey.fromString("rageweapons:rage_crown");
        shardRecipeKey = new NamespacedKey(this, "rage_shard_recipe");
        registerShardRecipe();
        for (Player online : Bukkit.getOnlinePlayers()) online.discoverRecipe(shardRecipeKey);
        Bukkit.getPluginManager().registerEvents(this, this);
        Objects.requireNonNull(getCommand("rage")).setExecutor(this);
        Objects.requireNonNull(getCommand("setrage")).setExecutor(this);
        Objects.requireNonNull(getCommand("rage")).setTabCompleter(this);
        Objects.requireNonNull(getCommand("setrage")).setTabCompleter(this);

        // Periodically re-applies passive effects and persists Rage to the PDC.
        new BukkitRunnable() {
            @Override public void run() {
                for (Player p : Bukkit.getOnlinePlayers()) {
                    applyPassiveEffects(p);
                    saveRage(p);
                }
            }
        }.runTaskTimer(this, 1L, 20L);

        // Ultimate visuals + expiry: purple particles around every player whose Ultimate is active.
        new BukkitRunnable() {
            @Override public void run() {
                tickUltimates();
            }
        }.runTaskTimer(this, 1L, 3L);

        // Rage 5 armor upgrade: checked often so it feels instant when you put armor on.
        new BukkitRunnable() {
            @Override public void run() {
                for (Player p : Bukkit.getOnlinePlayers()) {
                    enforceCrown(p);
                    updateArmor(p);
                }
            }
        }.runTaskTimer(this, 5L, 5L);

        getLogger().info("RageSMP enabled for Paper 1.21.1.");
    }

    @Override
    public void onDisable() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            saveRage(p);
            revertAllArmor(p);   // never leave upgraded armor behind if the plugin is removed
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        loadRage(p);
        p.discoverRecipe(shardRecipeKey);   // the craft shows up in the recipe book
        applyPassiveEffects(p);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        saveRage(e.getPlayer());
        revertAllArmor(e.getPlayer());   // saved as diamond; upgraded again on the next login if Rage 5
        strengthGiven.remove(e.getPlayer().getUniqueId());
        clearCombatState(e.getPlayer().getUniqueId());
    }

    // ------------------------------------------------------- Rage 5 armor upgrade

    private boolean isUpgraded(ItemStack item) {
        if (item == null || item.getType() == Material.AIR) return false;
        ItemMeta meta = item.getItemMeta();
        return meta != null && meta.getPersistentDataContainer().has(rageArmorKey, PersistentDataType.BYTE);
    }

    // Same item with a different material: enchantments, trim, name, lore and damage all carry over.
    private ItemStack upgradeArmor(ItemStack item) {
        ItemStack result = new ItemStack(ARMOR_UP.get(item.getType()), item.getAmount());
        ItemMeta meta = item.getItemMeta();
        meta.getPersistentDataContainer().set(rageArmorKey, PersistentDataType.BYTE, (byte) 1);
        result.setItemMeta(meta);
        return result;
    }

    private ItemStack downgradeArmor(ItemStack item) {
        Material diamond = ARMOR_DOWN.get(item.getType());
        if (diamond == null) return item;
        ItemStack result = new ItemStack(diamond, item.getAmount());
        ItemMeta meta = item.getItemMeta();
        meta.getPersistentDataContainer().remove(rageArmorKey);
        // Diamond has less durability: never hand back a piece that is already past its limit.
        if (meta instanceof Damageable damageable && damageable.getDamage() >= diamond.getMaxDurability()) {
            damageable.setDamage(diamond.getMaxDurability() - 1);
        }
        result.setItemMeta(meta);
        return result;
    }

    // Worn diamond armor becomes netherite at max Rage. Upgraded pieces go back to diamond when
    // Rage drops, or whenever they are not worn (inventory, hand, chest).
    private void updateArmor(Player p) {
        if (!getConfig().getBoolean("armor-upgrade-enabled", true)) {
            revertAllArmor(p);
            return;
        }
        boolean atMax = getRage(p) >= getConfig().getInt("max-rage", 5);
        PlayerInventory inv = p.getInventory();

        ItemStack[] armor = inv.getArmorContents();
        boolean armorChanged = false;
        for (int i = 0; i < armor.length; i++) {
            ItemStack piece = armor[i];
            if (piece == null || piece.getType() == Material.AIR) continue;
            if (atMax && ARMOR_UP.containsKey(piece.getType()) && !isUpgraded(piece)) {
                armor[i] = upgradeArmor(piece);
                armorChanged = true;
            } else if (!atMax && isUpgraded(piece)) {
                armor[i] = downgradeArmor(piece);
                armorChanged = true;
            }
        }
        if (armorChanged) inv.setArmorContents(armor);

        // Anything upgraded that is not being worn goes back to diamond.
        ItemStack[] storage = inv.getStorageContents();
        boolean storageChanged = false;
        for (int i = 0; i < storage.length; i++) {
            if (isUpgraded(storage[i])) {
                storage[i] = downgradeArmor(storage[i]);
                storageChanged = true;
            }
        }
        if (storageChanged) inv.setStorageContents(storage);
        if (isUpgraded(inv.getItemInOffHand())) inv.setItemInOffHand(downgradeArmor(inv.getItemInOffHand()));
    }

    private void revertAllArmor(Player p) {
        PlayerInventory inv = p.getInventory();
        ItemStack[] armor = inv.getArmorContents();
        for (int i = 0; i < armor.length; i++) {
            if (isUpgraded(armor[i])) armor[i] = downgradeArmor(armor[i]);
        }
        inv.setArmorContents(armor);
        ItemStack[] storage = inv.getStorageContents();
        for (int i = 0; i < storage.length; i++) {
            if (isUpgraded(storage[i])) storage[i] = downgradeArmor(storage[i]);
        }
        inv.setStorageContents(storage);
        if (isUpgraded(inv.getItemInOffHand())) inv.setItemInOffHand(downgradeArmor(inv.getItemInOffHand()));
    }

    // Dropping an upgraded piece turns it back into diamond.
    @EventHandler(ignoreCancelled = true)
    public void onDropArmor(PlayerDropItemEvent e) {
        ItemStack dropped = e.getItemDrop().getItemStack();
        if (isUpgraded(dropped)) e.getItemDrop().setItemStack(downgradeArmor(dropped));
    }

    // Putting an upgraded piece in a chest (or any container) turns it back into diamond.
    @EventHandler
    public void onCloseContainer(InventoryCloseEvent e) {
        if (e.getInventory().getType() == InventoryType.CRAFTING || e.getInventory().getType() == InventoryType.PLAYER) return;
        ItemStack[] contents = e.getInventory().getContents();
        boolean changed = false;
        for (int i = 0; i < contents.length; i++) {
            if (isUpgraded(contents[i])) {
                contents[i] = downgradeArmor(contents[i]);
                changed = true;
            }
        }
        if (changed) e.getInventory().setContents(contents);
    }

    // Lowest reachable Rage. Defaults to 1 (everyone always keeps at least Rage 1).
    private int getMinRage() {
        int max = getConfig().getInt("max-rage", 5);
        return Math.max(0, Math.min(max, getConfig().getInt("min-rage", 1)));
    }

    // Rage a brand-new player starts with (default 3), kept between min-rage and max-rage.
    private int getStartingRage() {
        int max = getConfig().getInt("max-rage", 5);
        return Math.max(getMinRage(), Math.min(max, getConfig().getInt("starting-rage", 3)));
    }

    // ------------------------------------------------------------------ Rage Crown
    // The Rage Crown (from the RageWeapons plugin) is worn on the head and unlocks Rage 6 and 7.
    // Those two levels are earned by kills only, and are lost if the crown is taken off.

    private boolean hasCrown(Player p) {
        if (crownKey == null || !getConfig().getBoolean("crown-enabled", true)) return false;
        ItemStack helmet = p.getInventory().getHelmet();
        if (helmet == null || helmet.getType() == Material.AIR) return false;
        ItemMeta meta = helmet.getItemMeta();
        return meta != null && meta.getPersistentDataContainer().has(crownKey, PersistentDataType.BYTE);
    }

    // Highest Rage that exists at all (7 with the crown).
    private int getCrownMaxRage() {
        return Math.max(getConfig().getInt("max-rage", 5), getConfig().getInt("crown-max-rage", 7));
    }

    // Highest Rage this player can hold right now.
    private int getMaxRageFor(Player p) {
        return hasCrown(p) ? getCrownMaxRage() : getConfig().getInt("max-rage", 5);
    }

    // Without the crown, Rage 6 and 7 are lost and the player goes back to max Rage (5).
    private void enforceCrown(Player p) {
        int base = getConfig().getInt("max-rage", 5);
        int current = getRage(p);
        if (current > base && !hasCrown(p)) {
            addRage(p, base - current, "Rage Crown removed");
        }
    }

    private int getRage(Player p) {
        return Math.max(getMinRage(), Math.min(getCrownMaxRage(), rage.getOrDefault(p.getUniqueId(), getStartingRage())));
    }

    private void setRage(Player p, int value) {
        int max = getConfig().getInt("max-rage", 5);
        int newValue = Math.max(getMinRage(), Math.min(getMaxRageFor(p), value));
        rage.put(p.getUniqueId(), newValue);
        // Dropping below max Rage forfeits any Ultimate progress that was earned.
        if (newValue < max) {
            ultReady.remove(p.getUniqueId());
            ultStreak.remove(p.getUniqueId());
        }
        saveRage(p);
        applyPassiveEffects(p);
    }

    private void addRage(Player p, int amount) {
        addRage(p, amount, null);
    }

    private void addRage(Player p, int amount, String reason) {
        int old = getRage(p);
        int next = old + amount;
        setRage(p, next);
        int delta = getRage(p) - old;
        if (delta != 0) {
            broadcastRageChange(p, delta, reason);
        }
    }

    // Shows every Rage gain/loss in bold purple chat text, in addition to the action bar.
    private void broadcastRageChange(Player p, int delta, String reason) {
        int max = getMaxRageFor(p);
        p.sendActionBar("§5RAGE §f» §d" + getRage(p) + "§7/§d" + max);

        String sign = delta > 0 ? "+" : "-";
        StringBuilder msg = new StringBuilder("§5§l" + sign + Math.abs(delta) + " RAGE");
        msg.append(" §r§5§l(§d").append(getRage(p)).append("§5§l/§d").append(max).append("§5§l)");
        if (reason != null && !reason.isEmpty()) {
            msg.append(" §r§7- ").append(reason);
        }
        p.sendMessage(msg.toString());
    }

    private void loadRage(Player p) {
        Integer stored = p.getPersistentDataContainer().get(rageKey, PersistentDataType.INTEGER);
        int max = getCrownMaxRage();   // levels above max-rage are checked against the crown later
        int min = getMinRage();
        // First join (nothing stored yet) starts at the configured starting Rage.
        rage.put(p.getUniqueId(), stored == null ? getStartingRage() : Math.max(min, Math.min(max, stored)));
    }

    private void saveRage(Player p) {
        p.getPersistentDataContainer().set(rageKey, PersistentDataType.INTEGER, getRage(p));
    }

    private void applyPassiveEffects(Player p) {
        int baseMax = getConfig().getInt("max-rage", 5);
        int actual = getRage(p);
        int r = Math.min(actual, baseMax);   // Rage 6 and 7 keep every Rage 5 passive

        // Rage 6 = Strength I, Rage 7 = Strength II (config crown-strength = amplifier).
        if (actual > baseMax) {
            int amplifier = getConfig().getInt("crown-strength." + actual, actual - baseMax - 1);
            p.addPotionEffect(new PotionEffect(PotionEffectType.STRENGTH, 40, Math.max(0, amplifier), false, false, true));
            strengthGiven.add(p.getUniqueId());
        } else if (strengthGiven.remove(p.getUniqueId())) {
            p.removePotionEffect(PotionEffectType.STRENGTH);
        }

        // Rage 2 = Speed I
        if (r >= 2) {
            p.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, 40, getConfig().getInt("speed-amplifier", 0), false, false, true));
        } else {
            p.removePotionEffect(PotionEffectType.SPEED);
        }

        // Extra hearts (config extra-hearts): Rage 3, 4 and 5 = +1 by default.
        AttributeInstance maxHealth = p.getAttribute(Attribute.GENERIC_MAX_HEALTH);
        if (maxHealth != null) {
            double extraHearts = getConfig().getDouble("extra-hearts." + r, 0.0);
            double target = 20.0 + extraHearts * 2.0;
            if (Math.abs(maxHealth.getBaseValue() - target) > 0.01) {
                maxHealth.setBaseValue(target);
                if (p.getHealth() > target) p.setHealth(target);
                // Only the maximum is adjusted; current health is never artificially topped up.
            }
        }
    }

    private boolean isSword(ItemStack item) {
        if (item == null) return false;
        return switch (item.getType()) {
            case WOODEN_SWORD, STONE_SWORD, IRON_SWORD, GOLDEN_SWORD, DIAMOND_SWORD, NETHERITE_SWORD -> true;
            default -> false;
        };
    }

    private boolean isUltimateActive(UUID id) {
        Long end = ultimateEnd.get(id);
        return end != null && System.currentTimeMillis() < end;
    }

    // Forgets all combo / Ultimate state for a player (death, quit).
    private void clearCombatState(UUID id) {
        comboHits.remove(id);
        comboTarget.remove(id);
        criticalMode.remove(id);
        lastHitTime.remove(id);
        ultStreak.remove(id);
        ultReady.remove(id);
        ultimateEnd.remove(id);
    }

    // A swing that lands no hit breaks Blood Combo, the combo counter and the Ultimate streak.
    private void registerMiss(UUID id) {
        criticalMode.remove(id);
        comboHits.put(id, 0);
        comboTarget.remove(id);
        ultStreak.remove(id);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent e) {
        if (!(e.getDamager() instanceof Player attacker)) return;
        if (!(e.getEntity() instanceof LivingEntity target)) return;

        UUID id = attacker.getUniqueId();
        int max = getConfig().getInt("max-rage", 5);
        int r = getRage(attacker);
        boolean sword = isSword(attacker.getInventory().getItemInMainHand());
        boolean ultimate = isUltimateActive(id);
        double critMultiplier = getConfig().getDouble("critical-multiplier", 1.5);
        boolean bloodCombo = getConfig().getBoolean("blood-combo-enabled", false);
        boolean ultimateCrit = ultimate && getConfig().getBoolean("ultimate-crits", false);

        // Marks that the current swing landed a hit (see onAnimation).
        lastHitTime.put(id, System.currentTimeMillis());

        // Sweeping-edge splash hits: apply damage bonuses but never count as combo hits.
        if (e.getCause() != EntityDamageEvent.DamageCause.ENTITY_ATTACK) {
            double splash = 1.0 + getConfig().getDouble("damage-bonus." + r, 0.0) / 100.0;
            if (sword && (criticalMode.contains(id) || ultimateCrit)) splash *= critMultiplier;
            e.setDamage(e.getDamage() * splash);
            return;
        }

        // Switching target resets the combo counter back to 0.
        UUID targetId = target.getUniqueId();
        UUID oldTarget = comboTarget.get(id);
        if (!targetId.equals(oldTarget)) {
            comboTarget.put(id, targetId);
            comboHits.put(id, 0);
            criticalMode.remove(id);
        }

        int hits = comboHits.getOrDefault(id, 0) + 1;
        comboHits.put(id, hits);

        // Blood Combo (disabled by default, see blood-combo-enabled). Reaching the combo threshold
        // arms critical mode. The hit that arms it stays normal; every hit AFTER it crits until a miss.
        boolean wasCritical = criticalMode.contains(id);
        if (bloodCombo && sword && !wasCritical && hits >= getConfig().getInt("blood-combo-hits", 3)) {
            criticalMode.add(id);
            attacker.getWorld().spawnParticle(Particle.CRIT, attacker.getLocation().add(0, 1, 0), 10, .3, .3, .3, .05);
            attacker.playSound(attacker.getLocation(), Sound.ENTITY_PLAYER_ATTACK_CRIT, 1f, 1.2f);
        }

        // Rage 5 Ultimate: build the streak of consecutive sword hits (any target, no miss).
        if (sword && r >= max && !ultimate && !ultReady.contains(id)) {
            int streak = ultStreak.merge(id, 1, Integer::sum);
            int needed = getConfig().getInt("ultimate-hits-required", 10);
            if (streak >= needed) {
                ultStreak.remove(id);
                ultReady.add(id);
                attacker.sendMessage("§5§lREADY §r§7- Sneak + right-click with your sword to unleash your Ultimate!");
                attacker.sendActionBar("§5§lULTIMATE READY");
                attacker.playSound(attacker.getLocation(), Sound.BLOCK_BEACON_ACTIVATE, 1f, 1.5f);
            }
        }

        double multiplier = 1.0 + getConfig().getDouble("damage-bonus." + r, 0.0) / 100.0;
        // Blood Combo crit OR Ultimate crit if enabled (they never stack: one multiplier at most).
        if (sword && (wasCritical || ultimateCrit)) {
            multiplier *= critMultiplier;
            if (ultimateCrit) {
                target.getWorld().spawnParticle(Particle.CRIT, target.getLocation().add(0, 1, 0), 8, .3, .4, .3, .1);
            }
        }

        // Ultimate: sword hits break an actively raised shield.
        // clearActiveItem() forcibly interrupts the ongoing block (a cooldown alone does NOT
        // do this - it only blocks starting a NEW use). The cooldown afterwards keeps it down.
        if (ultimate && sword && target instanceof Player victim && victim.isBlocking()) {
            victim.clearActiveItem();
            victim.setCooldown(Material.SHIELD, getConfig().getInt("shield-disable-seconds", 2) * 20);
            victim.getWorld().playSound(victim.getLocation(), Sound.ITEM_SHIELD_BREAK, 1f, 1f);
            victim.getWorld().spawnParticle(Particle.CRIT, victim.getLocation().add(0, 1, 0), 12, .3, .3, .3, .05);
        }

        e.setDamage(e.getDamage() * multiplier);
    }

    // Rage 4+: the knockback a player deals to whatever they hit is stronger (config knockback-bonus,
    // 0.15 = +15%). Only the attacker's Rage matters; the victim's Rage plays no role.
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onKnockback(EntityKnockbackByEntityEvent e) {
        if (!(e.getHitBy() instanceof Player attacker)) return;
        double bonus = getConfig().getDouble("knockback-bonus." + Math.min(getRage(attacker), getConfig().getInt("max-rage", 5)), 0.0);
        if (bonus <= 0) return;
        e.setKnockback(e.getKnockback().clone().multiply(1.0 + bonus));
    }

    // Detects missed swings. The client sends the attack packet and the swing packet in the
    // same instant, in no guaranteed order, so instead of relying on tick order we compare
    // timestamps: a swing counts as a hit if a landed hit was recorded right around it.
    @EventHandler
    public void onAnimation(PlayerAnimationEvent e) {
        Player p = e.getPlayer();
        if (!isSword(p.getInventory().getItemInMainHand())) return;

        UUID id = p.getUniqueId();
        long swingTime = System.currentTimeMillis();

        Bukkit.getScheduler().runTaskLater(this, () -> {
            Long hit = lastHitTime.get(id);
            boolean landed = hit != null && Math.abs(hit - swingTime) <= 250;
            if (!landed) registerMiss(id);
        }, 3L);
    }

    // Sneak + right-click with a sword unleashes a ready Ultimate. Deliberately NOT
    // ignoreCancelled: protection plugins often cancel right-clicks, which must not block this.
    @EventHandler
    public void onUltimateClick(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND) return;
        if (e.getAction() != Action.RIGHT_CLICK_AIR && e.getAction() != Action.RIGHT_CLICK_BLOCK) return;

        Player p = e.getPlayer();
        if (!isSword(p.getInventory().getItemInMainHand())) return;
        tryActivateUltimate(p);
    }

    // Right-clicking a Rage Shard consumes one and grants Rage.
    @EventHandler(ignoreCancelled = true)
    public void onInteract(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND) return;
        if (e.getAction() != Action.RIGHT_CLICK_AIR && e.getAction() != Action.RIGHT_CLICK_BLOCK) return;

        Player p = e.getPlayer();
        ItemStack stack = p.getInventory().getItemInMainHand();

        ItemMeta meta = stack.getItemMeta();
        if (meta == null || !meta.getPersistentDataContainer().has(rageShardKey, PersistentDataType.INTEGER)) return;

        e.setCancelled(true);

        // Already at max Rage: using the shard would waste it, so keep it.
        if (getRage(p) >= getConfig().getInt("max-rage", 5)) {
            p.sendActionBar("§5RAGE §f» §7You're already at max Rage - keep your shard for later.");
            return;
        }

        int amount = meta.getPersistentDataContainer().getOrDefault(rageShardKey, PersistentDataType.INTEGER, 1);

        if (stack.getAmount() > 1) {
            stack.setAmount(stack.getAmount() - 1);
        } else {
            p.getInventory().setItemInMainHand(null);
        }

        addRage(p, amount, "shard used");
        p.playSound(p.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 1f, 1.4f);
        p.getWorld().spawnParticle(Particle.WITCH, p.getLocation().add(0, 1, 0), 15, .3, .5, .3, .02);
    }

    private void tryActivateUltimate(Player p) {
        UUID id = p.getUniqueId();
        if (!p.isSneaking()) return;

        int max = getConfig().getInt("max-rage", 5);
        if (!ultReady.contains(id)) return;
        if (getRage(p) < max) {
            ultReady.remove(id);
            return;
        }

        int seconds = Math.max(1, getConfig().getInt("ultimate-duration-seconds", 10));
        ultReady.remove(id);
        ultStreak.remove(id);
        ultimateEnd.put(id, System.currentTimeMillis() + seconds * 1000L);

        // Resistance for the whole duration.
        int amplifier = Math.max(0, getConfig().getInt("ultimate-resistance-amplifier", 0));
        p.addPotionEffect(new PotionEffect(PotionEffectType.RESISTANCE, seconds * 20, amplifier, false, true, true));

        p.sendMessage("§5§lULTIMATE ACTIVATED §r§7- your sword hits break shields and you gain Resistance for " + seconds + " seconds!");
        p.sendActionBar("§5§lULTIMATE ACTIVE");
        p.getWorld().playSound(p.getLocation(), Sound.ENTITY_ENDER_DRAGON_GROWL, 0.7f, 1.3f);
        p.getWorld().spawnParticle(Particle.WITCH, p.getLocation().add(0, 1, 0), 40, .5, .8, .5, .05);
    }

    // Runs every 3 ticks: draws the purple aura around active Ultimates and ends expired ones.
    private void tickUltimates() {
        if (ultimateEnd.isEmpty()) return;

        long now = System.currentTimeMillis();
        Particle.DustOptions purple = new Particle.DustOptions(Color.fromRGB(150, 40, 220), 1.3f);
        double spin = now / 140.0;

        Iterator<Map.Entry<UUID, Long>> it = ultimateEnd.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, Long> entry = it.next();
            Player p = Bukkit.getPlayer(entry.getKey());
            if (p == null || !p.isOnline() || p.isDead()) {
                it.remove();
                continue;
            }
            if (now >= entry.getValue()) {
                it.remove();
                p.sendMessage("§5§lULTIMATE ENDED");
                p.playSound(p.getLocation(), Sound.BLOCK_BEACON_DEACTIVATE, 1f, 1.2f);
                continue;
            }

            Location center = p.getLocation().add(0, 1, 0);
            p.getWorld().spawnParticle(Particle.DUST, center, 8, 0.5, 0.8, 0.5, 0, purple);
            p.getWorld().spawnParticle(Particle.WITCH, center, 3, 0.4, 0.7, 0.4, 0.01);
            // Rotating ring around the player's waist so the aura is easy to spot in a fight.
            for (int i = 0; i < 4; i++) {
                double angle = spin + i * (Math.PI / 2);
                Location ring = center.clone().add(Math.cos(angle) * 0.9, -0.3, Math.sin(angle) * 0.9);
                p.getWorld().spawnParticle(Particle.DUST, ring, 1, 0, 0, 0, 0, purple);
            }
        }
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent e) {
        Player dead = e.getEntity();

        // Armor that drops on death goes back to diamond.
        ListIterator<ItemStack> drops = e.getDrops().listIterator();
        while (drops.hasNext()) {
            ItemStack drop = drops.next();
            if (isUpgraded(drop)) drops.set(downgradeArmor(drop));
        }

        int min = getMinRage();
        int deadBefore = getRage(dead);
        int loss = getConfig().getInt("death-rage-loss", 1);
        addRage(dead, -loss, "death");

        Player killer = dead.getKiller();

        // An invisible killer stays anonymous: their name is removed from the death message in chat.
        if (killer != null && killer != dead && getConfig().getBoolean("hide-invisible-killer", true)
                && (killer.isInvisible() || killer.hasPotionEffect(PotionEffectType.INVISIBILITY))) {
            String text = getConfig().getString("invisible-kill-message", "%victim% was slain by an unseen force")
                    .replace("%victim%", dead.getName());
            e.deathMessage(Component.text(text));
        }
        // However the player dies (another player, fall damage, mobs, lava...), the Rage they lose
        // drops as a Rage Shard where they died. Nobody - not even the killer - gains Rage directly:
        // whoever picks the shard up and right-clicks it gets the Rage. At min Rage nothing drops.
        // (Rage 6 and 7 belong to the crown: losing one of them drops no shard.)
        if (getConfig().getBoolean("death-drop-enabled", true) && deadBefore > min
                && deadBefore <= getConfig().getInt("max-rage", 5)) {
            int lost = Math.max(1, deadBefore - getRage(dead));
            dropRageShard(dead.getLocation(), lost);
            dead.sendMessage("§5§lRAGE §r§7Your lost Rage dropped as a §d§lRage Shard§r§7 where you died.");
            if (killer != null && killer != dead) {
                killer.sendMessage("§5§lRAGE §d" + dead.getName() + " §r§7dropped a §d§lRage Shard§r§7 - grab it!");
            }
        }

        // Rage Crown: at Rage 5 or more, kills give the extra levels (6, then 7) directly.
        if (killer != null && killer != dead && hasCrown(killer)
                && getRage(killer) >= getConfig().getInt("max-rage", 5)
                && getRage(killer) < getCrownMaxRage()) {
            addRage(killer, Math.max(1, getConfig().getInt("crown-kill-rage", 1)), "Rage Crown kill");
        }

        clearCombatState(dead.getUniqueId());
    }

    // Drops a Rage Shard worth `amount` Rage at a location, with a small sound and particle effect.
    private void dropRageShard(Location loc, int amount) {
        loc.getWorld().dropItemNaturally(loc, createRageShardItem(amount));
        loc.getWorld().playSound(loc, Sound.BLOCK_AMETHYST_BLOCK_CHIME, 1f, 1f);
        loc.getWorld().spawnParticle(Particle.WITCH, loc.clone().add(0, 1, 0), 20, .3, .5, .3, .02);
    }

    // Craft for a Rage Shard (shows in the recipe book):
    //   diamond block   | netherite ingot   | diamond block
    //   netherite ingot | enchanted gapple | netherite ingot
    //   diamond block   | netherite ingot   | diamond block
    private void registerShardRecipe() {
        Bukkit.removeRecipe(shardRecipeKey);   // avoids duplicates on /reload
        int amount = Math.max(1, getConfig().getInt("craft-shard-rage-amount", 1));
        ShapedRecipe recipe = new ShapedRecipe(shardRecipeKey, createRageShardItem(amount));

        // The craft comes from config.yml (craft.shape + craft.ingredients). If anything in it is
        // wrong, a message in the console says what, and the default craft is used instead.
        List<String> shape = getConfig().getStringList("craft.shape");
        Map<Character, Material> ingredients = readCraftIngredients(shape);
        if (ingredients == null) {
            shape = List.of("DND", "NAN", "DND");
            ingredients = new HashMap<>();
            ingredients.put('D', Material.DIAMOND_BLOCK);
            ingredients.put('N', Material.NETHERITE_INGOT);
            ingredients.put('A', Material.ENCHANTED_GOLDEN_APPLE);
        }
        recipe.shape(shape.toArray(new String[0]));
        ingredients.forEach(recipe::setIngredient);
        Bukkit.addRecipe(recipe);
    }

    // Reads craft.ingredients and checks it against the shape. Returns null (and logs why) if invalid.
    private Map<Character, Material> readCraftIngredients(List<String> shape) {
        if (shape.isEmpty() || shape.size() > 3) {
            getLogger().warning("craft.shape must have 1 to 3 rows - using the default craft.");
            return null;
        }
        for (String row : shape) {
            if (row.isEmpty() || row.length() > 3 || row.length() != shape.get(0).length()) {
                getLogger().warning("craft.shape rows must all have the same length (1 to 3) - using the default craft.");
                return null;
            }
        }
        org.bukkit.configuration.ConfigurationSection section = getConfig().getConfigurationSection("craft.ingredients");
        if (section == null) {
            getLogger().warning("craft.ingredients is missing - using the default craft.");
            return null;
        }
        Map<Character, Material> result = new HashMap<>();
        for (String key : section.getKeys(false)) {
            if (key.length() != 1) {
                getLogger().warning("craft.ingredients: '" + key + "' must be a single letter - using the default craft.");
                return null;
            }
            String name = section.getString(key, "");
            Material material = Material.matchMaterial(name);
            if (material == null || material.isAir()) {
                getLogger().warning("craft.ingredients: unknown item '" + name + "' - using the default craft.");
                return null;
            }
            result.put(key.charAt(0), material);
        }
        for (String row : shape) {
            for (char c : row.toCharArray()) {
                if (c != ' ' && !result.containsKey(c)) {
                    getLogger().warning("craft.shape uses '" + c + "' but craft.ingredients has no entry for it - using the default craft.");
                    return null;
                }
            }
        }
        return result;
    }

    private ItemStack createRageShardItem(int amount) {
        ItemStack item = new ItemStack(Material.AMETHYST_SHARD);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.setDisplayName("§d§lRage Shard");
            meta.setLore(List.of(
                    "§7Right-click to instantly gain",
                    "§7§d+" + amount + " Rage§7."
            ));
            meta.getPersistentDataContainer().set(rageShardKey, PersistentDataType.INTEGER, amount);
            meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
            item.setItemMeta(meta);
        }
        return item;
    }

    // Grants totalAmount Rage points as shards (1 Rage per shard), split into stacks
    // of at most 64; any overflow the inventory can't hold drops on the ground.
    private void giveShards(Player p, int totalAmount) {
        int remaining = totalAmount;
        int maxStack = Material.AMETHYST_SHARD.getMaxStackSize();
        while (remaining > 0) {
            int stackSize = Math.min(remaining, maxStack);
            ItemStack shard = createRageShardItem(1);
            shard.setAmount(stackSize);
            Map<Integer, ItemStack> overflow = p.getInventory().addItem(shard);
            for (ItemStack leftover : overflow.values()) {
                p.getWorld().dropItemNaturally(p.getLocation(), leftover);
            }
            remaining -= stackSize;
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        int max = getConfig().getInt("max-rage", 5);
        int min = getMinRage();

        if (command.getName().equalsIgnoreCase("rage")) {
            if (args.length >= 1 && args[0].equalsIgnoreCase("withdraw")) {
                if (!(sender instanceof Player p)) {
                    sender.sendMessage("§cOnly a player can withdraw Rage.");
                    return true;
                }
                if (args.length < 2) {
                    sender.sendMessage("§c/rage withdraw <amount>");
                    return true;
                }
                int amount;
                try {
                    amount = Integer.parseInt(args[1]);
                } catch (NumberFormatException ex) {
                    sender.sendMessage("§cThe amount must be a number.");
                    return true;
                }
                if (amount <= 0) {
                    sender.sendMessage("§cThe amount must be greater than 0.");
                    return true;
                }
                // Rage can never be withdrawn below the minimum.
                int available = getRage(p) - min;
                if (available <= 0) {
                    sender.sendMessage("§cYou can't withdraw any Rage: §d" + min + " §cis the minimum.");
                    return true;
                }
                if (amount > available) {
                    sender.sendMessage("§cYou can only withdraw §d" + available + " §cRage (the minimum is §d" + min + "§c).");
                    return true;
                }
                addRage(p, -amount, "withdraw");
                giveShards(p, amount);
                p.sendMessage("§5§lRAGE §r§7Withdrawn as §d" + amount + " shard(s)§7 into your inventory.");
                return true;
            }

            if (args.length == 0) {
                if (!(sender instanceof Player p)) {
                    sender.sendMessage("Use /rage <player> from the console.");
                    return true;
                }
                sender.sendMessage("§5§lRAGE §f» §d" + getRage(p) + "§7/§d" + getMaxRageFor(p));
                return true;
            }
            Player target = Bukkit.getPlayerExact(args[0]);
            if (target == null) {
                sender.sendMessage("§cPlayer not found.");
                return true;
            }
            sender.sendMessage("§5§lRAGE §f» §d" + target.getName() + " §7has §d" + getRage(target) + "§7/§d" + getMaxRageFor(target));
            return true;
        }

        if (command.getName().equalsIgnoreCase("setrage")) {
            if (!sender.hasPermission("ragesmp.admin")) {
                sender.sendMessage("§cNo permission.");
                return true;
            }
            if (args.length < 2) {
                sender.sendMessage("§c/setrage <player> <" + min + "-" + max + ">");
                return true;
            }
            Player target = Bukkit.getPlayerExact(args[0]);
            if (target == null) {
                sender.sendMessage("§cPlayer not found.");
                return true;
            }
            try {
                int oldValue = getRage(target);
                int value = Integer.parseInt(args[1]);
                setRage(target, value);
                int delta = getRage(target) - oldValue;
                if (delta != 0) {
                    broadcastRageChange(target, delta, "admin");
                }
                sender.sendMessage("§aSet " + target.getName() + "'s Rage to " + getRage(target) + ".");
            } catch (NumberFormatException ex) {
                sender.sendMessage("§cRage must be a number.");
            }
            return true;
        }
        return false;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1 && command.getName().equalsIgnoreCase("setrage")) {
            return Bukkit.getOnlinePlayers().stream().map(Player::getName).toList();
        }
        if (args.length == 2 && command.getName().equalsIgnoreCase("setrage")) {
            List<String> values = new ArrayList<>();
            for (int v = getMinRage(); v <= getCrownMaxRage(); v++) values.add(String.valueOf(v));
            return values;
        }
        if (args.length == 1 && command.getName().equalsIgnoreCase("rage")) {
            List<String> options = new ArrayList<>(Bukkit.getOnlinePlayers().stream().map(Player::getName).toList());
            options.add("withdraw");
            return options;
        }
        if (args.length == 2 && command.getName().equalsIgnoreCase("rage") && args[0].equalsIgnoreCase("withdraw")) {
            return List.of("1", "2", "3", "4");
        }
        return List.of();
    }
}
