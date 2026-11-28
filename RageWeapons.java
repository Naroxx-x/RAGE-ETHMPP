package fr.rageweapons;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Map;
import java.util.Objects;

/**
 * RageWeapons - admin-only "Rage Sword" and "Rage Spear", obtained through /rageitems.
 * Standalone add-on: it does not depend on RageSMP.
 */
public final class RageWeapons extends JavaPlugin implements Listener {

    private static final String PERMISSION = "rageweapons.admin";

    // Marks our GUI so clicks in it can be recognised (and nothing else is touched).
    private static final class MenuHolder implements InventoryHolder {
        private Inventory inventory;
        @Override public Inventory getInventory() { return inventory; }
    }

    @Override
    public void onEnable() {
        Bukkit.getPluginManager().registerEvents(this, this);
        Objects.requireNonNull(getCommand("rageitems")).setExecutor(this);
        getLogger().info("RageWeapons enabled for Paper 1.21.11.");
    }

    // ------------------------------------------------------------------ items

    private ItemStack createRageSword() {
        ItemStack item = new ItemStack(Material.NETHERITE_SWORD);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(redBold("Rage Sword"));
        applyEnchants(meta, Map.of(
                Enchantment.SHARPNESS, 5,
                Enchantment.SWEEPING_EDGE, 3,
                Enchantment.FIRE_ASPECT, 2,
                Enchantment.LOOTING, 3,
                Enchantment.UNBREAKING, 3,
                Enchantment.MENDING, 1));
        item.setItemMeta(meta);
        return item;
    }

    private ItemStack createRageSpear() {
        ItemStack item = new ItemStack(Material.NETHERITE_SPEAR);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(redBold("Rage Spear"));
        applyEnchants(meta, Map.of(
                Enchantment.LUNGE, 3,
                Enchantment.UNBREAKING, 3,
                Enchantment.MENDING, 1,
                Enchantment.SHARPNESS, 5));
        item.setItemMeta(meta);
        return item;
    }

    private Component redBold(String text) {
        return Component.text(text, NamedTextColor.RED)
                .decoration(TextDecoration.BOLD, true)
                .decoration(TextDecoration.ITALIC, false);   // custom names are italic by default
    }

    private void applyEnchants(ItemMeta meta, Map<Enchantment, Integer> enchants) {
        // 'true' = ignore the usual per-item restrictions, so every listed level is applied.
        enchants.forEach((enchantment, level) -> meta.addEnchant(enchantment, level, true));
        meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
    }

    // -------------------------------------------------------------------- GUI

    private void openMenu(Player p) {
        MenuHolder holder = new MenuHolder();
        Inventory inv = Bukkit.createInventory(holder, 9, redBold("Rage Items"));
        holder.inventory = inv;
        inv.setItem(3, createRageSword());
        inv.setItem(5, createRageSpear());
        p.openInventory(inv);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player p)) {
            sender.sendMessage("Only a player can open this menu.");
            return true;
        }
        if (!p.hasPermission(PERMISSION)) {
            p.sendMessage("§cNo permission.");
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
        p.sendMessage(Component.text("You received the ", NamedTextColor.GRAY)
                .append(clicked.getItemMeta().displayName()).append(Component.text(".", NamedTextColor.GRAY)));
    }

    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        if (e.getView().getTopInventory().getHolder() instanceof MenuHolder) e.setCancelled(true);
    }
}
