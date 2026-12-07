package fr.rageweapons;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.components.EquippableComponent;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Transformation;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * RageWeapons - admin-only "Rage Sword" and "Rage Crown", obtained through /rageitems.
 *
 * The Rage Crown is worn on the head and is what unlocks Rage 6 and Rage 7 in the RageSMP plugin
 * (RageSMP only looks for the marker key "rageweapons:rage_crown" on the helmet item).
 * Its 3D look comes from the RageCrown resource pack; the crown is shown above the wearer's head
 * with an item display entity that follows them.
 */
public final class RageWeapons extends JavaPlugin implements Listener {

    private static final String PERMISSION = "rageweapons.admin";

    private NamespacedKey crownKey;   // "rageweapons:rage_crown" - also read by RageSMP
    private final Map<UUID, ItemDisplay> crownDisplays = new HashMap<>();

    // Marks our GUI so clicks in it can be recognised (and nothing else is touched).
    private static final class MenuHolder implements InventoryHolder {
        private Inventory inventory;
        @Override public Inventory getInventory() { return inventory; }
    }

    @Override
    public void onEnable() {
        crownKey = new NamespacedKey(this, "rage_crown");

        // Settings are written to plugins/RageWeapons/config.yml on first start.
        getConfig().addDefault("crown-display.enabled", true);
        getConfig().addDefault("crown-display.height", 1.75);
        getConfig().addDefault("crown-display.scale", 1.0);
        getConfig().addDefault("crown-display.visible-to-wearer", false);
        getConfig().options().copyDefaults(true);
        saveConfig();

        Bukkit.getPluginManager().registerEvents(this, this);
        Objects.requireNonNull(getCommand("rageitems")).setExecutor(this);

        // Keeps the crown above the head of everyone who wears one.
        Bukkit.getScheduler().runTaskTimer(this, this::updateCrownDisplays, 1L, 1L);
        getLogger().info("RageWeapons enabled for Paper 1.21.11.");
    }

    @Override
    public void onDisable() {
        removeAllDisplays();
    }

    // ------------------------------------------------------------------ items

    private ItemStack createRageSword() {
        ItemStack item = new ItemStack(Material.NETHERITE_SWORD);
        ItemMeta meta = item.getItemMeta();
        meta.customName(redBold("Rage Sword"));
        // 'true' = ignore the usual per-item restrictions, so every listed level is applied.
        meta.addEnchant(Enchantment.SHARPNESS, 8, true);
        meta.addEnchant(Enchantment.SWEEPING_EDGE, 3, true);
        meta.addEnchant(Enchantment.LOOTING, 3, true);
        meta.addEnchant(Enchantment.UNBREAKING, 3, true);
        meta.addEnchant(Enchantment.MENDING, 1, true);
        meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
        item.setItemMeta(meta);
        return item;
    }

    // A gold ingot that can be worn in the helmet slot, shown with the resource pack's 3D crown model.
    // Nothing is drawn on the body for it (no armor model): the crown is shown by a display entity.
    private ItemStack createRageCrown() {
        ItemStack item = new ItemStack(Material.GOLD_INGOT);
        ItemMeta meta = item.getItemMeta();
        meta.customName(redBold("Rage Crown"));
        meta.lore(List.of(
                Component.text("Wear it on your head to unlock", NamedTextColor.GRAY)
                        .decoration(TextDecoration.ITALIC, false),
                Component.text("Rage 6 and Rage 7. Earn them with kills.", NamedTextColor.GRAY)
                        .decoration(TextDecoration.ITALIC, false)));
        meta.setItemModel(new NamespacedKey(this, "rage_crown"));
        meta.setMaxStackSize(1);
        meta.setEnchantmentGlintOverride(true);

        EquippableComponent equippable = meta.getEquippable();
        equippable.setSlot(EquipmentSlot.HEAD);
        equippable.setSwappable(true);
        equippable.setEquipSound(Sound.ITEM_ARMOR_EQUIP_GOLD);
        meta.setEquippable(equippable);

        // Marker that RageSMP looks for on the helmet slot.
        meta.getPersistentDataContainer().set(crownKey, PersistentDataType.BYTE, (byte) 1);
        item.setItemMeta(meta);
        return item;
    }

    private boolean isCrown(ItemStack item) {
        if (item == null || item.getType() == Material.AIR) return false;
        ItemMeta meta = item.getItemMeta();
        return meta != null && meta.getPersistentDataContainer().has(crownKey, PersistentDataType.BYTE);
    }

    private Component redBold(String text) {
        return Component.text(text, NamedTextColor.RED)
                .decoration(TextDecoration.BOLD, true)
                .decoration(TextDecoration.ITALIC, false);   // custom names are italic by default
    }

    // ------------------------------------------------- crown above the head
    // The crown is an item display placed at the wearer's feet + a fixed height, and moved to follow
    // them every tick. Its height does not depend on any attachment point, so it can be set exactly
    // with crown-display.height (the height of the crown's bottom above the player's feet).

    private void updateCrownDisplays() {
        boolean enabled = getConfig().getBoolean("crown-display.enabled", true);
        for (Player p : Bukkit.getOnlinePlayers()) {
            UUID id = p.getUniqueId();
            ItemDisplay display = crownDisplays.get(id);
            boolean worn = enabled && !p.isDead() && !p.isSwimming() && !p.isGliding() && !p.isSleeping()
                    && isCrown(p.getInventory().getHelmet());

            if (!worn) {
                if (display != null) {
                    display.remove();
                    crownDisplays.remove(id);
                }
                continue;
            }
            if (display == null || !display.isValid() || !display.getWorld().equals(p.getWorld())) {
                if (display != null) display.remove();
                display = spawnCrownDisplay(p);
                crownDisplays.put(id, display);
            }

            // Follow the player (a little lower while sneaking, like the head does).
            Location target = p.getLocation();
            if (p.isSneaking()) target.subtract(0, 0.3, 0);
            display.teleport(target);
        }
        // Entries of players who left.
        crownDisplays.entrySet().removeIf(entry -> {
            Player owner = Bukkit.getPlayer(entry.getKey());
            if (owner == null || !owner.isOnline()) {
                entry.getValue().remove();
                return true;
            }
            return false;
        });
    }

    private ItemDisplay spawnCrownDisplay(Player p) {
        float scale = (float) getConfig().getDouble("crown-display.scale", 1.0);
        float height = (float) getConfig().getDouble("crown-display.height", 1.75);
        // The model is centred on the entity, and its bottom sits half a block (times the scale)
        // below that centre: lift it so the bottom ends up at `height` above the feet.
        float lift = height + 0.5f * scale;

        ItemDisplay display = p.getWorld().spawn(p.getLocation(), ItemDisplay.class, d -> {
            d.setItemStack(createRageCrown());
            d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.FIXED);
            d.setTransformation(new Transformation(
                    new Vector3f(0f, lift, 0f),
                    new AxisAngle4f(0f, 0f, 0f, 1f),
                    new Vector3f(scale, scale, scale),
                    new AxisAngle4f(0f, 0f, 0f, 1f)));
            d.setTeleportDuration(2);   // smooth following
            d.setPersistent(false);
            d.setInvulnerable(true);
        });
        if (!getConfig().getBoolean("crown-display.visible-to-wearer", false)) {
            p.hideEntity(this, display);   // no crown in the wearer's own first-person view
        }
        return display;
    }

    private void removeAllDisplays() {
        crownDisplays.values().forEach(ItemDisplay::remove);
        crownDisplays.clear();
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        ItemDisplay display = crownDisplays.remove(e.getPlayer().getUniqueId());
        if (display != null) display.remove();
    }

    // -------------------------------------------------------------------- GUI

    private void openMenu(Player p) {
        MenuHolder holder = new MenuHolder();
        Inventory inv = Bukkit.createInventory(holder, 9, redBold("Rage Items"));
        holder.inventory = inv;
        inv.setItem(3, createRageSword());
        inv.setItem(5, createRageCrown());
        p.openInventory(inv);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission(PERMISSION)) {
            sender.sendMessage("§cNo permission.");
            return true;
        }
        // /rageitems reload : re-reads config.yml and redraws every crown with the new settings.
        if (args.length >= 1 && args[0].equalsIgnoreCase("reload")) {
            reloadConfig();
            removeAllDisplays();
            sender.sendMessage("§aRageWeapons config reloaded.");
            return true;
        }
        if (!(sender instanceof Player p)) {
            sender.sendMessage("Only a player can open this menu.");
            return true;
        }
        openMenu(p);
        return true;
    }

    // Clicking an item in the menu gives the player a copy. Nothing can be moved in or out.
    @EventHandler
    public void onClick(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder() instanceof MenuHolder)) return;
        e.setCancelled(true);   // blocks every kind of click, including shift-click and number keys

        if (!(e.getWhoClicked() instanceof Player p)) return;
        if (e.getClickedInventory() == null || !(e.getClickedInventory().getHolder() instanceof MenuHolder)) return;
        if (!p.hasPermission(PERMISSION)) {
            p.closeInventory();
            return;
        }

        ItemStack clicked = e.getCurrentItem();
        if (clicked == null || clicked.getType() == Material.AIR) return;

        ItemStack copy = clicked.clone();
        Map<Integer, ItemStack> overflow = p.getInventory().addItem(copy);
        for (ItemStack leftover : overflow.values()) {
            p.getWorld().dropItemNaturally(p.getLocation(), leftover);
        }
        p.playSound(p.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 1f, 1.2f);
        Component name = clicked.getItemMeta().customName();
        p.sendMessage(Component.text("You received the ", NamedTextColor.GRAY)
                .append(name == null ? Component.text("item") : name)
                .append(Component.text(".", NamedTextColor.GRAY)));
    }

    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        if (e.getView().getTopInventory().getHolder() instanceof MenuHolder) e.setCancelled(true);
    }
}
