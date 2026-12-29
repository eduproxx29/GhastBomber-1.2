package com.eduproxx.ghastbomber;

import net.md_5.bungee.api.ChatMessageType;
import net.md_5.bungee.api.chat.TextComponent;
import org.bukkit.*;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.*;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Vector;
import org.bukkit.util.io.BukkitObjectInputStream;
import org.bukkit.util.io.BukkitObjectOutputStream;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.*;

public class GhastBomber extends JavaPlugin implements Listener {

    private static final int MAX_TNT = 16;
    private static final int MAX_CHESTS = 4;
    private static final long DROP_COOLDOWN_MS = 350L; // Ráfaga rápida (0.35s)
    private static final double SPEED_MULTIPLIER = 2.5; // Velocidad x2.5
    private static final String SELECTOR_TITLE = ChatColor.DARK_GRAY + "Cofres del Happy Ghast";
    private static final String CHEST_PREFIX = ChatColor.DARK_GRAY + "Cofre #";

    private NamespacedKey tntKey, chestCountKey, ownerKey, speedAppliedKey;
    private final NamespacedKey[] chestDataKeys = new NamespacedKey[MAX_CHESTS];

    private final Map<UUID, Long> dropCooldown = new HashMap<>();
    private final Map<UUID, UUID> viewingGhast = new HashMap<>();
    private final Map<UUID, Integer> openChestIndex = new HashMap<>();

    @Override
    public void onEnable() {
        tntKey = new NamespacedKey(this, "ghast_tnt_ammo");
        chestCountKey = new NamespacedKey(this, "ghast_chest_count");
        ownerKey = new NamespacedKey(this, "ghast_owner");
        speedAppliedKey = new NamespacedKey(this, "ghast_speed_x25");
        for (int i = 0; i < MAX_CHESTS; i++) {
            chestDataKeys[i] = new NamespacedKey(this, "ghast_chest_data_" + i);
        }
        getServer().getPluginManager().registerEvents(this, this);
        getLogger().info("GhastBomber 1.4 (Velocidad x2.5 + Ráfaga rápida + /llamarghast) activado correctamente.");
    }

    // Comando /llamarghast (o /ghast) para traer tu Happy Ghast hacia ti
    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!command.getName().equalsIgnoreCase("llamarghast")) return false;
        if (!(sender instanceof Player player)) {
            sender.sendMessage("Solo los jugadores pueden usar este comando.");
            return true;
        }

        UUID ownerId = player.getUniqueId();
        Entity found = null;
        for (World world : Bukkit.getWorlds()) {
            for (Entity entity : world.getEntities()) {
                if (!isHappyGhast(entity)) continue;
                String savedOwner = entity.getPersistentDataContainer().get(ownerKey, PersistentDataType.STRING);
                if (savedOwner != null && savedOwner.equals(ownerId.toString())) {
                    found = entity;
                    break;
                }
            }
            if (found != null) break;
        }

        if (found == null) {
            player.sendMessage(ChatColor.RED + "[GhastBomber] No tienes ningún Happy Ghast vinculado todavía (o está en un chunk descargado).");
            return true;
        }

        applySpeedBoost(found);
        Location targetLoc = player.getLocation().clone().add(0, 2.5, 0);
        found.teleport(targetLoc);
        player.playSound(targetLoc, Sound.ENTITY_GHAST_AMBIENT, 1.0f, 1.4f);
        player.sendMessage(ChatColor.GREEN + "[GhastBomber] ¡Tu Happy Ghast ha llegado!");
        return true;
    }

    // 1. Vincula dueño, aplica velocidad x2.5, equipa cofres (hasta 4), abre selector (Shift + clic derecho) o carga TNT
    @EventHandler
    public void onInteractGhast(PlayerInteractEntityEvent event) {
        Entity entity = event.getRightClicked();
        if (!isHappyGhast(entity)) return;

        applySpeedBoost(entity);

        Player player = event.getPlayer();
        ItemStack hand = player.getInventory().getItemInMainHand();
        PersistentDataContainer pdc = entity.getPersistentDataContainer();

        // Vincula automáticamente al jugador como dueño si aún no tiene uno
        if (!pdc.has(ownerKey, PersistentDataType.STRING)) {
            pdc.set(ownerKey, PersistentDataType.STRING, player.getUniqueId().toString());
            player.sendMessage(ChatColor.AQUA + "[GhastBomber] ¡Happy Ghast vinculado a ti! Usa " + ChatColor.WHITE + "/llamarghast" + ChatColor.AQUA + " para llamarlo.");
        }

        int chestCount = pdc.getOrDefault(chestCountKey, PersistentDataType.INTEGER, 0);

        // Shift + clic derecho -> abrir menú selector de cofres
        if (player.isSneaking() && chestCount > 0) {
            event.setCancelled(true);
            openChestSelector(player, entity, chestCount);
            return;
        }

        // Clic derecho con COFRE -> añadir hasta 4 cofres
        if (hand.getType() == Material.CHEST) {
            event.setCancelled(true);
            if (chestCount >= MAX_CHESTS) {
                player.sendMessage(ChatColor.YELLOW + "[GhastBomber] Este Happy Ghast ya tiene el máximo de cofres (" + MAX_CHESTS + "/" + MAX_CHESTS + ").");
                return;
            }
            int newCount = chestCount + 1;
            pdc.set(chestCountKey, PersistentDataType.INTEGER, newCount);
            if (player.getGameMode() != GameMode.CREATIVE) {
                hand.setAmount(hand.getAmount() - 1);
            }
            player.playSound(entity.getLocation(), Sound.ENTITY_DONKEY_CHEST, 1.0f, 1.0f + (newCount * 0.05f));
            player.sendMessage(ChatColor.GREEN + "[GhastBomber] ¡Cofre equipado (" + newCount + "/" + MAX_CHESTS + ")! Haz Shift + clic derecho para abrirlos.");
            return;
        }

        // Clic derecho con TNT -> cargar munición directa
        if (hand.getType() == Material.TNT) {
            event.setCancelled(true);
            int current = pdc.getOrDefault(tntKey, PersistentDataType.INTEGER, 0);
            if (current >= MAX_TNT) {
                player.sendMessage(ChatColor.YELLOW + "[GhastBomber] Ya tiene el máximo de TNT directa (" + MAX_TNT + "). Puedes guardar más en sus cofres.");
                return;
            }
            int newAmount = current + 1;
            pdc.set(tntKey, PersistentDataType.INTEGER, newAmount);
            if (player.getGameMode() != GameMode.CREATIVE) {
                hand.setAmount(hand.getAmount() - 1);
            }
            player.playSound(entity.getLocation(), Sound.ENTITY_ITEM_PICKUP, 1.0f, 1.2f);
            player.spigot().sendMessage(ChatMessageType.ACTION_BAR,
                    new TextComponent(ChatColor.GOLD + "TNT directa: " + ChatColor.WHITE + newAmount + " / " + MAX_TNT));
        }
    }

    private void openChestSelector(Player player, Entity ghast, int chestCount) {
        Inventory inv = Bukkit.createInventory(null, 27, SELECTOR_TITLE);
        int[] slots = {10, 12, 14, 16};
        PersistentDataContainer pdc = ghast.getPersistentDataContainer();

        for (int i = 0; i < MAX_CHESTS; i++) {
            if (i < chestCount) {
                String data = pdc.get(chestDataKeys[i], PersistentDataType.STRING);
                int tntInside = 0;
                if (data != null && !data.isEmpty()) {
                    ItemStack[] items = deserializeItems(data);
                    if (items != null) tntInside = countTNT(items);
                }
                inv.setItem(slots[i], createItem(Material.CHEST, ChatColor.GOLD + "Cofre #" + (i + 1),
                        ChatColor.GRAY + "Clic para abrir (27 casillas)",
                        ChatColor.YELLOW + "TNT dentro: " + ChatColor.WHITE + tntInside));
            } else {
                inv.setItem(slots[i], createItem(Material.GRAY_STAINED_GLASS_PANE,
                        ChatColor.GRAY + "Espacio vacío #" + (i + 1),
                        ChatColor.DARK_GRAY + "Clic derecho al ghast con un Cofre"));
            }
        }

        viewingGhast.put(player.getUniqueId(), ghast.getUniqueId());
        player.openInventory(inv);
    }

    @EventHandler
    public void onSelectorClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) return;
        if (!event.getView().getTitle().equals(SELECTOR_TITLE)) return;
        event.setCancelled(true);

        UUID ghastId = viewingGhast.get(player.getUniqueId());
        if (ghastId == null) return;
        Entity ghast = Bukkit.getEntity(ghastId);
        if (ghast == null) return;

        int chestCount = ghast.getPersistentDataContainer().getOrDefault(chestCountKey, PersistentDataType.INTEGER, 0);
        int slot = event.getRawSlot();
        int index = switch (slot) {
            case 10 -> 0;
            case 12 -> 1;
            case 14 -> 2;
            case 16 -> 3;
            default -> -1;
        };

        if (index >= 0 && index < chestCount) {
            openGhastChest(player, ghast, index);
        }
    }

    private void openGhastChest(Player player, Entity ghast, int index) {
        Inventory inv = Bukkit.createInventory(null, 27, CHEST_PREFIX + (index + 1));
        String data = ghast.getPersistentDataContainer().get(chestDataKeys[index], PersistentDataType.STRING);
        if (data != null && !data.isEmpty()) {
            ItemStack[] items = deserializeItems(data);
            if (items != null) inv.setContents(items);
        }
        viewingGhast.put(player.getUniqueId(), ghast.getUniqueId());
        openChestIndex.put(player.getUniqueId(), index);
        player.openInventory(inv);
        player.playSound(ghast.getLocation(), Sound.BLOCK_CHEST_OPEN, 1.0f, 1.0f);
    }

    @EventHandler
    public void onChestClose(InventoryCloseEvent event) {
        if (!(event.getPlayer() instanceof Player player)) return;
        String title = event.getView().getTitle();
        if (!title.startsWith(CHEST_PREFIX)) return;

        Integer index = openChestIndex.remove(player.getUniqueId());
        UUID ghastId = viewingGhast.remove(player.getUniqueId());
        if (index == null || ghastId == null) return;

        Entity ghast = Bukkit.getEntity(ghastId);
        if (ghast == null) return;

        String serialized = serializeItems(event.getInventory().getContents());
        ghast.getPersistentDataContainer().set(chestDataKeys[index], PersistentDataType.STRING, serialized);
        player.playSound(ghast.getLocation(), Sound.BLOCK_CHEST_CLOSE, 1.0f, 1.0f);
    }

    // 2. Soltar TNT más rápido al presionar la tecla F (cooldown de 0.35s)
    @EventHandler
    public void onDropBomb(PlayerSwapHandItemsEvent event) {
        Player player = event.getPlayer();
        Entity vehicle = player.getVehicle();
        if (vehicle == null || !isHappyGhast(vehicle)) return;

        event.setCancelled(true);

        long now = System.currentTimeMillis();
        long last = dropCooldown.getOrDefault(player.getUniqueId(), 0L);
        if (now - last < DROP_COOLDOWN_MS) return;

        PersistentDataContainer pdc = vehicle.getPersistentDataContainer();
        int chestCount = pdc.getOrDefault(chestCountKey, PersistentDataType.INTEGER, 0);
        int directAmmo = pdc.getOrDefault(tntKey, PersistentDataType.INTEGER, 0);
        boolean usedChest = false;

        for (int c = 0; c < chestCount && !usedChest; c++) {
            String data = pdc.get(chestDataKeys[c], PersistentDataType.STRING);
            if (data == null || data.isEmpty()) continue;
            ItemStack[] items = deserializeItems(data);
            if (items == null) continue;
            for (int i = 0; i < items.length; i++) {
                if (items[i] != null && items[i].getType() == Material.TNT) {
                    if (items[i].getAmount() > 1) items[i].setAmount(items[i].getAmount() - 1);
                    else items[i] = null;
                    pdc.set(chestDataKeys[c], PersistentDataType.STRING, serializeItems(items));
                    usedChest = true;
                    break;
                }
            }
        }

        if (!usedChest) {
            if (directAmmo <= 0) {
                player.spigot().sendMessage(ChatMessageType.ACTION_BAR,
                        new TextComponent(ChatColor.RED + "¡Sin TNT! Carga TNT en el ghast o en sus cofres."));
                return;
            }
            pdc.set(tntKey, PersistentDataType.INTEGER, directAmmo - 1);
            directAmmo--;
        }

        int totalRemaining = directAmmo + countTotalChestTNT(pdc, chestCount);
        dropCooldown.put(player.getUniqueId(), now);

        Location dropLoc = vehicle.getLocation().clone().add(0, -1.2, 0);
        TNTPrimed tnt = (TNTPrimed) vehicle.getWorld().spawnEntity(dropLoc, EntityType.TNT);
        tnt.setFuseTicks(45);
        tnt.setVelocity(new Vector(0, -0.3, 0));
        tnt.setSource(player);

        vehicle.getWorld().playSound(dropLoc, Sound.ENTITY_TNT_PRIMED, 1.2f, 0.9f);
        player.spigot().sendMessage(ChatMessageType.ACTION_BAR,
                new TextComponent(ChatColor.RED + "¡BOMBA! " + ChatColor.YELLOW + "TNT restante: " + totalRemaining));
    }

    // 3. Al morir el Happy Ghast, suelta todos sus cofres y lo que tenían dentro
    @EventHandler
    public void onGhastDeath(EntityDeathEvent event) {
        Entity entity = event.getEntity();
        if (!isHappyGhast(entity)) return;

        PersistentDataContainer pdc = entity.getPersistentDataContainer();
        int chestCount = pdc.getOrDefault(chestCountKey, PersistentDataType.INTEGER, 0);
        for (int i = 0; i < chestCount; i++) {
            event.getDrops().add(new ItemStack(Material.CHEST));
            String data = pdc.get(chestDataKeys[i], PersistentDataType.STRING);
            if (data != null && !data.isEmpty()) {
                ItemStack[] items = deserializeItems(data);
                if (items != null) {
                    for (ItemStack item : items) {
                        if (item != null && item.getType() != Material.AIR) {
                            event.getDrops().add(item);
                        }
                    }
                }
            }
        }
    }

    @EventHandler
    public void onBlastDamage(EntityDamageByEntityEvent event) {
        if (isHappyGhast(event.getEntity()) && event.getDamager() instanceof TNTPrimed) {
            event.setCancelled(true);
        }
    }

    // Aplica velocidad x2.5 al Happy Ghast una sola vez
    private void applySpeedBoost(Entity entity) {
        if (!(entity instanceof LivingEntity living)) return;
        PersistentDataContainer pdc = entity.getPersistentDataContainer();
        if (pdc.getOrDefault(speedAppliedKey, PersistentDataType.BYTE, (byte) 0) == 1) return;

        AttributeInstance flyAttr = living.getAttribute(Attribute.FLYING_SPEED);
        if (flyAttr != null) {
            flyAttr.setBaseValue(flyAttr.getDefaultValue() * SPEED_MULTIPLIER);
        }
        AttributeInstance moveAttr = living.getAttribute(Attribute.MOVEMENT_SPEED);
        if (moveAttr != null) {
            moveAttr.setBaseValue(moveAttr.getDefaultValue() * SPEED_MULTIPLIER);
        }
        pdc.set(speedAppliedKey, PersistentDataType.BYTE, (byte) 1);
    }

    private int countTotalChestTNT(PersistentDataContainer pdc, int chestCount) {
        int total = 0;
        for (int i = 0; i < chestCount; i++) {
            String data = pdc.get(chestDataKeys[i], PersistentDataType.STRING);
            if (data != null && !data.isEmpty()) {
                ItemStack[] items = deserializeItems(data);
                if (items != null) total += countTNT(items);
            }
        }
        return total;
    }

    private int countTNT(ItemStack[] items) {
        int total = 0;
        for (ItemStack item : items) {
            if (item != null && item.getType() == Material.TNT) total += item.getAmount();
        }
        return total;
    }

    private ItemStack createItem(Material mat, String name, String... lore) {
        ItemStack item = new ItemStack(mat);
        ItemMeta meta = item.getItemMeta();
        meta.setDisplayName(name);
        if (lore.length > 0) meta.setLore(Arrays.asList(lore));
        item.setItemMeta(meta);
        return item;
    }

    private String serializeItems(ItemStack[] items) {
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            try (BukkitObjectOutputStream oos = new BukkitObjectOutputStream(baos)) {
                oos.writeInt(items.length);
                for (ItemStack item : items) oos.writeObject(item);
            }
            return Base64.getEncoder().encodeToString(baos.toByteArray());
        } catch (Exception e) {
            return "";
        }
    }

    private ItemStack[] deserializeItems(String base64) {
        try {
            byte[] bytes = Base64.getDecoder().decode(base64);
            try (BukkitObjectInputStream ois = new BukkitObjectInputStream(new ByteArrayInputStream(bytes))) {
                int len = ois.readInt();
                ItemStack[] items = new ItemStack[len];
                for (int i = 0; i < len; i++) items[i] = (ItemStack) ois.readObject();
                return items;
            }
        } catch (Exception e) {
            return null;
        }
    }

    private boolean isHappyGhast(Entity entity) {
        return entity.getType().name().equalsIgnoreCase("HAPPY_GHAST");
    }
}
