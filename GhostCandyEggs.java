package net.ghostcandy.eggs;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.command.CommandExecutor;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.charset.StandardCharsets;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * GhostCandyEggs 3.1.0 — Paper 1.21.4 / Java 21.
 * Eggs are physical inventory items. The golden pickaxe is only a virtual charge counter.
 * The hatch animation is played inside a GUI. After it finishes, the player chooses one
 * of the two pets belonging to that egg, then confirms with the claim button.
 */
public final class GhostCandyEggs extends JavaPlugin implements Listener, CommandExecutor, TabCompleter {
    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacyAmpersand();
    private static final int MAIN_SIZE = 54;
    private static final int HATCH_SIZE = 27;
    private static final int CHOICE_SIZE = 27;
    private static final int CLAIM_SIZE = 27;
    private static final int[] EGG_SLOTS = {10, 12, 14, 16};
    private static final int KEY_SLOT = 37;
    private static final int GUIDE_SLOT = 53;
    private static final int HATCH_SLOT = 13;
    private static final int CHOICE_LEFT_SLOT = 11;
    private static final int CHOICE_RIGHT_SLOT = 15;
    private static final int CLAIM_PET_SLOT = 13;
    private static final int CLAIM_BUTTON_SLOT = 22;
    private static final int BACK_BUTTON_SLOT = 18;
    private static final int FRAME_COUNT = 11;

    private final Map<UUID, BukkitTask> animationTasks = new HashMap<>();
    private final Set<UUID> claiming = new HashSet<>();

    private NamespacedKey eggTierKey;
    private NamespacedKey legacyKeyMarker;
    private File playerDataFile;
    private FileConfiguration playerData;
    private boolean ecoPetsReady = false;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        migrateConfigToCurrentLayout();
        eggTierKey = new NamespacedKey(this, "egg_tier");
        legacyKeyMarker = new NamespacedKey(this, "legacy_virtual_key_item");
        loadPlayerData();

        Bukkit.getPluginManager().registerEvents(this, this);
        if (getCommand("egg") == null) {
            getLogger().severe("Команда egg отсутствует в plugin.yml. Плагин выключен.");
            Bukkit.getPluginManager().disablePlugin(this);
            return;
        }
        getCommand("egg").setExecutor(this);
        getCommand("egg").setTabCompleter(this);

        installMissingEcoPetsConfigs();
        getLogger().info("GhostCandyEggs 3.1.0 enabled. Spacious 9x6 GUI, dedicated large egg/key models, physical eggs + virtual keys.");
    }

    @Override
    public void onDisable() {
        for (BukkitTask task : animationTasks.values()) task.cancel();
        animationTasks.clear();
        savePlayerData();
    }

    /**
     * Old GhostCandyEggs builds used different menu slots and model IDs. Bukkit's
     * saveDefaultConfig() never overwrites an existing config.yml, so without an
     * explicit migration a server can keep rendering the old GUI after updating
     * the JAR. Migrate only the layout/model keys owned by this plugin; preserve
     * player data, reward lists, messages and other user customisations.
     */
    private void migrateConfigToCurrentLayout() {
        final int currentConfigVersion = 4;
        int storedVersion = getConfig().getInt("config-version", 0);
        if (storedVersion >= currentConfigVersion) return;

        FileConfiguration defaults;
        try (InputStream input = getResource("config.yml")) {
            if (input == null) {
                getLogger().severe("Не найден встроенный config.yml; миграция настроек меню пропущена.");
                return;
            }
            defaults = YamlConfiguration.loadConfiguration(new InputStreamReader(input, StandardCharsets.UTF_8));
        } catch (IOException exception) {
            getLogger().severe("Не удалось прочитать встроенный config.yml: " + exception.getMessage());
            return;
        }

        List<String> paths = new ArrayList<>(List.of(
                "ui.main-title", "ui.hatch-title", "ui.choice-title", "ui.claim-title",
                "ui.slots.common", "ui.slots.rare", "ui.slots.mythic", "ui.slots.legendary",
                "ui.slots.virtual-key", "ui.slots.guide", "ui.slots.hatch-frame",
                "ui.slots.choice-left", "ui.slots.choice-right", "ui.slots.claim-pet",
                "ui.slots.claim-button", "ui.slots.back-button",
                "ui.animation.size", "ui.animation.frames", "ui.animation.model-prefix",
                "ui.animation.frame-interval-ticks", "ui.choice.size", "ui.claim.size",
                "items.guide-name", "items.guide-lore", "items.virtual-key-model",
                "items.claim-name", "items.back-name", "items.hatch-name", "items.choose-name"
        ));
        for (String tier : tiers()) {
            paths.add("eggs." + tier + ".menu-model");
            paths.add("eggs." + tier + ".inventory-model");
        }
        for (String petId : allPetIds()) paths.add("pets." + petId + ".model");

        for (String path : paths) {
            Object defaultValue = defaults.get(path);
            if (defaultValue != null) getConfig().set(path, defaultValue);
        }
        getConfig().set("config-version", currentConfigVersion);
        saveConfig();
        getLogger().info("Старая раскладка меню мигрирована: /egg использует отдельные крупные eggmenu-модели; яйца стоят 10/12/14/16, кирка — слот 37, книга — слот 53.");
    }

    // ---------------------------------------------------------------------
    // Commands
    // ---------------------------------------------------------------------

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0 || args[0].equalsIgnoreCase("open")) {
            if (!(sender instanceof Player player)) {
                send(sender, "player-only");
                return true;
            }
            if (!player.hasPermission("ghostcandyeggs.use")) {
                send(player, "no-permission");
                return true;
            }
            migrateLegacyPhysicalKey(player);
            openOrResume(player);
            return true;
        }

        String sub = args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "version" -> send(sender, "version", "%version%", getDescription().getVersion());
            case "status" -> showStatus(sender);
            case "give" -> handleGive(sender, args);
            case "take" -> handleTake(sender, args);
            case "reload" -> {
                if (!sender.hasPermission("ghostcandyeggs.admin")) {
                    send(sender, "no-permission");
                    return true;
                }
                reloadConfig();
                migrateConfigToCurrentLayout();
                installMissingEcoPetsConfigs();
                send(sender, "reloaded");
            }
            case "cancel" -> {
                if (!(sender instanceof Player player)) {
                    send(sender, "player-only");
                    return true;
                }
                String pending = playerPath(player.getUniqueId()) + ".pending";
                if (!playerData.contains(pending + ".stage")) {
                    send(player, "no-pending");
                } else {
                    BukkitTask task = animationTasks.remove(player.getUniqueId());
                    if (task != null) task.cancel();
                    clearPending(player.getUniqueId());
                    send(player, "opening-cancelled");
                    openMainMenu(player);
                }
            }
            default -> send(sender, "usage");
        }
        return true;
    }

    private void handleGive(CommandSender sender, String[] args) {
        if (!sender.hasPermission("ghostcandyeggs.admin")) {
            send(sender, "no-permission");
            return;
        }
        if (args.length < 3) {
            send(sender, "usage");
            return;
        }
        Player target = Bukkit.getPlayerExact(args[1]);
        if (target == null) {
            send(sender, "player-not-found");
            return;
        }
        String type = normalizeType(args[2]);
        if (type == null) {
            send(sender, "invalid-type");
            return;
        }
        int amount = parseAmount(args, 3, 1);
        if (amount < 1 || amount > 64) {
            send(sender, "invalid-amount");
            return;
        }

        migrateLegacyPhysicalKey(target);
        if (type.equals("pickaxe")) {
            int total = addVirtualKeys(target.getUniqueId(), amount);
            send(target, "keys-added", "%amount%", String.valueOf(total));
            if (!sender.equals(target)) {
                send(sender, "given-keys", "%player%", target.getName(), "%amount%", String.valueOf(amount), "%total%", String.valueOf(total));
            }
            return;
        }

        giveEggItem(target, type, amount);
        send(sender, "given-eggs", "%player%", target.getName(), "%amount%", String.valueOf(amount), "%type%", tierDisplay(type));
    }

    private void handleTake(CommandSender sender, String[] args) {
        if (!sender.hasPermission("ghostcandyeggs.admin")) {
            send(sender, "no-permission");
            return;
        }
        if (args.length < 3 || !"pickaxe".equals(normalizeType(args[2]))) {
            send(sender, "usage");
            return;
        }
        Player target = Bukkit.getPlayerExact(args[1]);
        if (target == null) {
            send(sender, "player-not-found");
            return;
        }
        int amount = parseAmount(args, 3, 1);
        if (amount < 1 || amount > 64) {
            send(sender, "invalid-amount");
            return;
        }
        int current = getVirtualKeys(target.getUniqueId());
        int removed = Math.min(current, amount);
        setVirtualKeys(target.getUniqueId(), current - removed);
        send(sender, "keys-taken", "%amount%", String.valueOf(removed), "%total%", String.valueOf(current - removed));
    }

    private void showStatus(CommandSender sender) {
        if (!(sender instanceof Player player)) {
            send(sender, "player-only");
            return;
        }
        migrateLegacyPhysicalKey(player);
        send(player, "status-eggs",
                "%common%", String.valueOf(countEggs(player, "common")),
                "%rare%", String.valueOf(countEggs(player, "rare")),
                "%mythic%", String.valueOf(countEggs(player, "mythic")),
                "%legendary%", String.valueOf(countEggs(player, "legendary")),
                "%keys%", String.valueOf(getVirtualKeys(player.getUniqueId())));

        boolean enabled = Bukkit.getPluginManager().isPluginEnabled("EcoPets");
        List<String> missing = new ArrayList<>();
        for (String id : allPetIds()) if (!hasPetConfig(id)) missing.add(id);
        send(player, "status-ecopets", "%enabled%", String.valueOf(enabled),
                "%ready%", String.valueOf(ecoPetsReady),
                "%missing%", missing.isEmpty() ? "нет" : String.join(", ", missing));
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) return partial(args[0], List.of("give", "take", "status", "version", "reload", "cancel"));
        if (args.length == 2 && (args[0].equalsIgnoreCase("give") || args[0].equalsIgnoreCase("take"))) {
            return partial(args[1], Bukkit.getOnlinePlayers().stream().map(Player::getName).toList());
        }
        if (args.length == 3 && args[0].equalsIgnoreCase("give")) {
            return partial(args[2], List.of("common", "rare", "mythic", "legendary", "pickaxe"));
        }
        if (args.length == 3 && args[0].equalsIgnoreCase("take")) return partial(args[2], List.of("pickaxe"));
        return List.of();
    }

    private List<String> partial(String token, List<String> candidates) {
        String prefix = token.toLowerCase(Locale.ROOT);
        return candidates.stream().filter(s -> s.toLowerCase(Locale.ROOT).startsWith(prefix)).toList();
    }

    private int parseAmount(String[] args, int index, int fallback) {
        if (args.length <= index) return fallback;
        try {
            return Integer.parseInt(args[index]);
        } catch (NumberFormatException exception) {
            return -1;
        }
    }

    private String normalizeType(String input) {
        String value = input.toLowerCase(Locale.ROOT);
        if (value.equals("pickaxe") || value.equals("key") || value.equals("кирка") || value.equals("ключ")) return "pickaxe";
        for (String tier : tiers()) {
            if (value.equals(tier) || value.equals(tierRussian(tier))) return tier;
        }
        return null;
    }

    // ---------------------------------------------------------------------
    // Main menu and item creation
    // ---------------------------------------------------------------------

    private void openOrResume(Player player) {
        UUID uuid = player.getUniqueId();
        String base = playerPath(uuid) + ".pending";
        String stage = playerData.getString(base + ".stage", "");
        String tier = playerData.getString(base + ".tier", "");

        if (!stage.isEmpty() && isTier(tier)) {
            switch (stage) {
                case "hatching" -> {
                    if (animationTasks.containsKey(uuid)) {
                        openHatchMenu(player, tier, 0);
                    } else {
                        runHatchAnimation(player, tier);
                    }
                    return;
                }
                case "choose" -> {
                    openChoiceMenu(player, tier);
                    return;
                }
                case "claim" -> {
                    openClaimMenu(player, tier, playerData.getString(base + ".pet", ""));
                    return;
                }
            }
        }
        openMainMenu(player);
    }

    private void openMainMenu(Player player) {
        GuiHolder holder = new GuiHolder(player.getUniqueId(), GuiHolder.View.MAIN, null);
        Inventory inventory = Bukkit.createInventory(holder, MAIN_SIZE, title(getConfig().getString("ui.main-title", "&8GHOSTCANDY &7| &eEGG")));
        holder.setInventory(inventory);

        String[] tierIds = tiers();
        for (int i = 0; i < tierIds.length; i++) {
            String tier = tierIds[i];
            int slot = getConfig().getInt("ui.slots." + tier, EGG_SLOTS[i]);
            holder.actions.put(slot, tier);
            inventory.setItem(slot, createMainEggDisplay(player, tier));
        }
        inventory.setItem(getConfig().getInt("ui.slots.virtual-key", KEY_SLOT), createVirtualKeyDisplay(player));
        inventory.setItem(getConfig().getInt("ui.slots.guide", GUIDE_SLOT), createGuideBook());
        player.openInventory(inventory);
    }

    private ItemStack createMainEggDisplay(Player player, String tier) {
        ItemStack item = new ItemStack(Material.PAPER);
        ItemMeta meta = item.getItemMeta();
        String model = getConfig().getString("eggs." + tier + ".menu-model", "ghostcandy:eggmenu_egg_" + tier);
        applyItemModel(meta, model);
        meta.setDisplayName(color(tierDisplay(tier)));
        int amount = countEggs(player, tier);
        List<String> lore = new ArrayList<>();
        lore.add(color("&7В инвентаре: &f" + amount));
        lore.add("");
        lore.add(color(amount > 0 ? "&aНажми, чтобы начать открытие" : "&cНет этого яйца в инвентаре"));
        lore.add(color("&7Нужен 1 заряд виртуальной кирки."));
        item.setItemMeta(meta);
        setLore(item, lore);
        return item;
    }

    private ItemStack createVirtualKeyDisplay(Player player) {
        int charges = getVirtualKeys(player.getUniqueId());
        ItemStack item = new ItemStack(Material.PAPER);
        ItemMeta meta = item.getItemMeta();
        applyItemModel(meta, getConfig().getString("items.virtual-key-model", "ghostcandy:eggmenu_pickaxe"));
        meta.setDisplayName(color(charges > 0
                ? "&6Золотая кирка &8(виртуально)"
                : "&cВиртуальная кирка не куплена"));
        meta.setLore(color(List.of(
                "&7Заряды: &f" + charges,
                "",
                "&7Это виртуальный ключ, не предмет.",
                "&7Один заряд открывает одно яйцо.",
                "&7Кирка не появляется в инвентаре."
        )));
        item.setItemMeta(meta);
        return item;
    }

    private ItemStack createGuideBook() {
        ItemStack item = new ItemStack(Material.ENCHANTED_BOOK);
        ItemMeta meta = item.getItemMeta();
        meta.setDisplayName(color(getConfig().getString("items.guide-name", "&dEGG GUIDE")));
        meta.setLore(color(getConfig().getStringList("items.guide-lore")));
        item.setItemMeta(meta);
        return item;
    }

    private ItemStack createEggItem(String tier, int amount) {
        ItemStack item = new ItemStack(Material.PAPER, amount);
        ItemMeta meta = item.getItemMeta();
        String model = getConfig().getString("eggs." + tier + ".inventory-model", "ghostcandy:pet_egg_" + tier);
        applyItemModel(meta, model);
        meta.setDisplayName(color(tierDisplay(tier)));
        meta.setLore(color(List.of("&7Яйцо питомца GhostCandy.", "&7Открой через &f/egg&7.")));
        meta.getPersistentDataContainer().set(eggTierKey, PersistentDataType.STRING, tier);
        item.setItemMeta(meta);
        return item;
    }

    private void applyItemModel(ItemMeta meta, String model) {
        NamespacedKey key = NamespacedKey.fromString(model);
        if (key == null) {
            getLogger().warning("Некорректная модель предмета в config.yml: " + model);
            return;
        }
        meta.setItemModel(key);
    }

    private void setLore(ItemStack item, List<String> lore) {
        ItemMeta meta = item.getItemMeta();
        meta.setLore(lore);
        item.setItemMeta(meta);
    }

    // ---------------------------------------------------------------------
    // Inventory click handlers
    // ---------------------------------------------------------------------

    @EventHandler
    public void onInventoryClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) return;
        Inventory top = event.getView().getTopInventory();
        if (!(top.getHolder() instanceof GuiHolder holder)) return;

        event.setCancelled(true);
        if (!holder.owner.equals(player.getUniqueId())) return;
        int slot = event.getRawSlot();
        if (slot < 0 || slot >= top.getSize()) return;

        switch (holder.view) {
            case MAIN -> handleMainClick(player, holder, slot);
            case HATCH -> { /* animation menu is display-only */ }
            case CHOICE -> handleChoiceClick(player, holder, slot);
            case CLAIM -> handleClaimClick(player, holder, slot);
        }
    }

    private void handleMainClick(Player player, GuiHolder holder, int slot) {
        String tier = holder.actions.get(slot);
        if (tier != null) {
            startOpening(player, tier);
            return;
        }
        if (slot == getConfig().getInt("ui.slots.virtual-key", KEY_SLOT)) {
            send(player, "key-status", "%amount%", String.valueOf(getVirtualKeys(player.getUniqueId())));
        } else if (slot == getConfig().getInt("ui.slots.guide", GUIDE_SLOT)) {
            send(player, "guide-chat");
        }
    }

    private void startOpening(Player player, String tier) {
        UUID uuid = player.getUniqueId();
        String pendingPath = playerPath(uuid) + ".pending";
        if (playerData.contains(pendingPath + ".stage")) {
            send(player, "already-pending");
            openOrResume(player);
            return;
        }
        if (countEggs(player, tier) < 1) {
            send(player, "no-eggs");
            player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 0.6f, 1.0f);
            return;
        }
        if (getVirtualKeys(uuid) < 1) {
            send(player, "need-key");
            player.playSound(player.getLocation(), Sound.ENTITY_VILLAGER_NO, 0.6f, 1.0f);
            return;
        }
        if (!Bukkit.getPluginManager().isPluginEnabled("EcoPets")) {
            send(player, "ecopets-disabled");
            return;
        }
        if (!ecoPetsReady) {
            send(player, "pets-not-ready");
            return;
        }
        List<String> rewards = rewardsFor(tier);
        List<String> missing = rewards.stream().filter(id -> !hasPetConfig(id)).toList();
        if (!missing.isEmpty()) {
            send(player, "pet-config-missing", "%pet%", String.join(", ", missing));
            return;
        }
        if (rewards.stream().allMatch(id -> isPetClaimed(uuid, id))) {
            send(player, "both-pets-claimed");
            return;
        }

        playerData.set(pendingPath + ".tier", tier);
        playerData.set(pendingPath + ".stage", "hatching");
        playerData.set(pendingPath + ".pet", null);
        savePlayerData();
        send(player, "egg-open-start");
        runHatchAnimation(player, tier);
    }

    private void handleChoiceClick(Player player, GuiHolder holder, int slot) {
        String petId = holder.actions.get(slot);
        if (petId == null) return;
        String tier = holder.tier;
        if (!rewardsFor(tier).contains(petId)) return;
        if (isPetClaimed(player.getUniqueId(), petId)) {
            send(player, "both-pets-claimed");
            openChoiceMenu(player, tier);
            return;
        }
        String path = playerPath(player.getUniqueId()) + ".pending";
        playerData.set(path + ".stage", "claim");
        playerData.set(path + ".pet", petId);
        savePlayerData();
        openClaimMenu(player, tier, petId);
    }

    private void handleClaimClick(Player player, GuiHolder holder, int slot) {
        if (slot == BACK_BUTTON_SLOT) {
            String path = playerPath(player.getUniqueId()) + ".pending";
            playerData.set(path + ".stage", "choose");
            playerData.set(path + ".pet", null);
            savePlayerData();
            openChoiceMenu(player, holder.tier);
            return;
        }
        if (slot == CLAIM_BUTTON_SLOT) claimPet(player, holder.tier, holder.petId);
    }

    @EventHandler
    public void onInventoryDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof GuiHolder) event.setCancelled(true);
    }

    // ---------------------------------------------------------------------
    // Hatch animation, choice and claim menus
    // ---------------------------------------------------------------------

    private void runHatchAnimation(Player player, String tier) {
        UUID uuid = player.getUniqueId();
        BukkitTask old = animationTasks.remove(uuid);
        if (old != null) old.cancel();

        GuiHolder holder = new GuiHolder(uuid, GuiHolder.View.HATCH, tier);
        Inventory inventory = Bukkit.createInventory(holder, HATCH_SIZE, title(getConfig().getString("ui.hatch-title", "&8GHOSTCANDY &7| &dEGG OPENING")));
        holder.setInventory(inventory);
        fillDarkFrame(inventory);
        int frameSlot = getConfig().getInt("ui.slots.hatch-frame", HATCH_SLOT);
        inventory.setItem(frameSlot, createHatchFrame(tier, 0));
        inventory.setItem(22, namedItem(Material.CLOCK, "&dЯйцо раскрывается...", List.of("&7Анимация проходит прямо в этом меню.")));
        player.openInventory(inventory);

        int interval = Math.max(1, getConfig().getInt("ui.animation.frame-interval-ticks", 3));
        int frameCount = Math.max(2, Math.min(FRAME_COUNT, getConfig().getInt("ui.animation.frames", FRAME_COUNT)));
        BukkitTask task = new BukkitRunnable() {
            private int frame = 0;

            @Override
            public void run() {
                if (!player.isOnline()) {
                    animationTasks.remove(uuid);
                    cancel();
                    return;
                }
                if (isViewing(player, GuiHolder.View.HATCH, tier)) {
                    Inventory current = player.getOpenInventory().getTopInventory();
                    current.setItem(frameSlot, createHatchFrame(tier, frame));
                    player.playSound(player.getLocation(), Sound.BLOCK_AMETHYST_BLOCK_CHIME, 0.18f, 0.85f + (frame * 0.05f));
                    if (frame == 4 || frame == 7 || frame == 9) {
                        player.getWorld().spawnParticle(Particle.END_ROD, player.getLocation().add(0, 1.0, 0), 5, 0.18, 0.2, 0.18, 0.01);
                    }
                }
                if (frame >= frameCount - 1) {
                    String path = playerPath(uuid) + ".pending";
                    playerData.set(path + ".stage", "choose");
                    savePlayerData();
                    animationTasks.remove(uuid);
                    cancel();
                    if (player.isOnline() && isViewing(player, GuiHolder.View.HATCH, tier)) openChoiceMenu(player, tier);
                    else if (player.isOnline()) send(player, "choose-pet");
                    return;
                }
                frame++;
            }
        }.runTaskTimer(this, 0L, interval);
        animationTasks.put(uuid, task);
    }

    private void openHatchMenu(Player player, String tier, int frame) {
        GuiHolder holder = new GuiHolder(player.getUniqueId(), GuiHolder.View.HATCH, tier);
        Inventory inventory = Bukkit.createInventory(holder, HATCH_SIZE, title(getConfig().getString("ui.hatch-title", "&8GHOSTCANDY &7| &dEGG OPENING")));
        holder.setInventory(inventory);
        fillDarkFrame(inventory);
        inventory.setItem(getConfig().getInt("ui.slots.hatch-frame", HATCH_SLOT), createHatchFrame(tier, Math.max(0, Math.min(FRAME_COUNT - 1, frame))));
        inventory.setItem(22, namedItem(Material.CLOCK, "&dЯйцо раскрывается...", List.of("&7Подожди завершения анимации.")));
        player.openInventory(inventory);
    }

    private ItemStack createHatchFrame(String tier, int frame) {
        ItemStack item = new ItemStack(Material.PAPER);
        ItemMeta meta = item.getItemMeta();
        applyItemModel(meta, getConfig().getString("ui.animation.model-prefix", "ghostcandy:eggmenu_hatch_")
                + tier + "_" + String.format(Locale.ROOT, "%02d", frame));
        meta.setDisplayName(color("&dЯйцо трескается..."));
        item.setItemMeta(meta);
        return item;
    }

    private void openChoiceMenu(Player player, String tier) {
        List<String> rewards = rewardsFor(tier);
        if (!Bukkit.getPluginManager().isPluginEnabled("EcoPets") || !ecoPetsReady) {
            send(player, Bukkit.getPluginManager().isPluginEnabled("EcoPets") ? "pets-not-ready" : "ecopets-disabled");
            return;
        }
        List<String> missing = rewards.stream().filter(id -> !hasPetConfig(id)).toList();
        if (!missing.isEmpty()) {
            send(player, "pet-config-missing", "%pet%", String.join(", ", missing));
            return;
        }
        List<String> available = rewards.stream().filter(id -> !isPetClaimed(player.getUniqueId(), id)).toList();
        if (available.isEmpty()) {
            clearPending(player.getUniqueId());
            send(player, "both-pets-claimed");
            openMainMenu(player);
            return;
        }

        GuiHolder holder = new GuiHolder(player.getUniqueId(), GuiHolder.View.CHOICE, tier);
        Inventory inventory = Bukkit.createInventory(holder, CHOICE_SIZE, title(getConfig().getString("ui.choice-title", "&8GHOSTCANDY &7| &ePET CHOICE")));
        holder.setInventory(inventory);
        fillDarkFrame(inventory);
        inventory.setItem(4, namedItem(Material.BOOK, "&eВыбери питомца", List.of("&7После анимации выбери один из двух вариантов.")));

        if (available.size() == 1) {
            int slot = 13;
            holder.actions.put(slot, available.get(0));
            inventory.setItem(slot, createPetChoiceIcon(available.get(0)));
        } else {
            holder.actions.put(CHOICE_LEFT_SLOT, available.get(0));
            holder.actions.put(CHOICE_RIGHT_SLOT, available.get(1));
            inventory.setItem(CHOICE_LEFT_SLOT, createPetChoiceIcon(available.get(0)));
            inventory.setItem(CHOICE_RIGHT_SLOT, createPetChoiceIcon(available.get(1)));
        }
        inventory.setItem(22, namedItem(Material.PAPER, "&7Нажми на питомца", List.of("&7Выбор не случайный и не оплачивается отдельно.")));
        send(player, "choose-one");
        player.openInventory(inventory);
    }

    private ItemStack createPetChoiceIcon(String petId) {
        ItemStack item = new ItemStack(Material.PAPER);
        ItemMeta meta = item.getItemMeta();
        String model = getConfig().getString("pets." + petId + ".model", "ghostcandy:eggmenu_pet_" + petId);
        applyItemModel(meta, model);
        meta.setDisplayName(color(petDisplay(petId)));
        meta.setLore(color(List.of("&7Этот питомец находится в выбранном яйце.", "&aНажми, чтобы выбрать его.")));
        item.setItemMeta(meta);
        return item;
    }

    private void openClaimMenu(Player player, String tier, String petId) {
        if (petId == null || petId.isBlank() || !rewardsFor(tier).contains(petId)) {
            send(player, "select-pet-first");
            openChoiceMenu(player, tier);
            return;
        }
        GuiHolder holder = new GuiHolder(player.getUniqueId(), GuiHolder.View.CLAIM, tier);
        holder.petId = petId;
        Inventory inventory = Bukkit.createInventory(holder, CLAIM_SIZE, title(getConfig().getString("ui.claim-title", "&8GHOSTCANDY &7| &aYOUR PET")));
        holder.setInventory(inventory);
        fillDarkFrame(inventory);

        ItemStack pet = createPetChoiceIcon(petId);
        ItemMeta petMeta = pet.getItemMeta();
        petMeta.setLore(color(List.of("&7Яйцо: " + ChatColor.stripColor(color(tierDisplay(tier))), "&7Нажми кнопку ниже, чтобы забрать питомца.")));
        pet.setItemMeta(petMeta);
        inventory.setItem(getConfig().getInt("ui.slots.claim-pet", CLAIM_PET_SLOT), pet);
        inventory.setItem(getConfig().getInt("ui.slots.claim-button", CLAIM_BUTTON_SLOT), namedItem(Material.LIME_DYE,
                getConfig().getString("items.claim-name", "&a&lЗАБРАТЬ ПИТОМЦА"),
                List.of("&7Добавить питомца в EcoPets.", "&7После успешной выдачи спишутся яйцо и ключ.")));
        inventory.setItem(getConfig().getInt("ui.slots.back-button", BACK_BUTTON_SLOT), namedItem(Material.ARROW,
                getConfig().getString("items.back-name", "&eНазад к питомцам"),
                List.of("&7Вернуться к выбору.")));
        player.openInventory(inventory);
    }

    private ItemStack namedItem(Material material, String display, List<String> lore) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        meta.setDisplayName(color(display));
        meta.setLore(color(lore));
        item.setItemMeta(meta);
        return item;
    }

    private void fillDarkFrame(Inventory inventory) {
        ItemStack border = namedItem(Material.PURPLE_STAINED_GLASS_PANE, " ", List.of());
        ItemStack inside = namedItem(Material.BLACK_STAINED_GLASS_PANE, " ", List.of());
        int rows = inventory.getSize() / 9;
        for (int slot = 0; slot < inventory.getSize(); slot++) {
            int row = slot / 9;
            int col = slot % 9;
            inventory.setItem(slot, (row == 0 || row == rows - 1 || col == 0 || col == 8) ? border : inside);
        }
    }

    private boolean isViewing(Player player, GuiHolder.View view, String tier) {
        Inventory top = player.getOpenInventory().getTopInventory();
        if (!(top.getHolder() instanceof GuiHolder holder)) return false;
        return holder.owner.equals(player.getUniqueId()) && holder.view == view && (tier == null || tier.equals(holder.tier));
    }

    // ---------------------------------------------------------------------
    // EcoPets claim transaction
    // ---------------------------------------------------------------------

    private void claimPet(Player player, String tier, String petId) {
        UUID uuid = player.getUniqueId();
        if (!claiming.add(uuid)) return;
        try {
            String pending = playerPath(uuid) + ".pending";
            if (!"claim".equals(playerData.getString(pending + ".stage"))
                    || !tier.equals(playerData.getString(pending + ".tier"))
                    || !petId.equals(playerData.getString(pending + ".pet"))) {
                send(player, "no-pending");
                openMainMenu(player);
                return;
            }
            if (!rewardsFor(tier).contains(petId)) {
                send(player, "select-pet-first");
                return;
            }
            if (isPetClaimed(uuid, petId)) {
                send(player, "both-pets-claimed");
                playerData.set(pending + ".stage", "choose");
                playerData.set(pending + ".pet", null);
                savePlayerData();
                openChoiceMenu(player, tier);
                return;
            }
            if (countEggs(player, tier) < 1) {
                send(player, "no-eggs");
                return;
            }
            if (getVirtualKeys(uuid) < 1) {
                send(player, "need-key");
                return;
            }
            if (!Bukkit.getPluginManager().isPluginEnabled("EcoPets")) {
                send(player, "ecopets-disabled");
                return;
            }
            if (!hasPetConfig(petId)) {
                send(player, "pet-config-missing", "%pet%", petId);
                return;
            }

            // EcoPets documents /ecopets give <player> <pet-id>.
            boolean accepted = Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "ecopets give " + player.getName() + " " + petId);
            if (!accepted) {
                send(player, "claim-failed");
                getLogger().warning("EcoPets did not accept the give command for " + player.getName() + " / " + petId);
                return;
            }

            // All checks are made immediately before the dispatch on the main server thread.
            // Costs are committed only after the EcoPets command was accepted.
            if (!takeOneEgg(player, tier)) {
                send(player, "no-eggs");
                getLogger().severe("Egg count changed during a synchronous claim for " + player.getName());
                return;
            }
            if (!consumeVirtualKey(uuid)) {
                giveEggItem(player, tier, 1);
                send(player, "need-key");
                getLogger().severe("Virtual key count changed during a synchronous claim for " + player.getName());
                return;
            }

            List<String> claimed = new ArrayList<>(claimedPets(uuid));
            claimed.add(petId);
            playerData.set(playerPath(uuid) + ".claimed-pets", claimed);
            clearPending(uuid);
            savePlayerData();

            send(player, "reward", "%pet%", ChatColor.stripColor(color(petDisplay(petId))));
            player.playSound(player.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.85f, 1.15f);
            player.getWorld().spawnParticle(Particle.TOTEM_OF_UNDYING, player.getLocation().add(0, 1.0, 0), 18, 0.35, 0.45, 0.35, 0.03);
            player.closeInventory();
            Bukkit.getScheduler().runTaskLater(this, () -> {
                if (player.isOnline()) openMainMenu(player);
            }, 12L);
        } finally {
            claiming.remove(uuid);
        }
    }

    // ---------------------------------------------------------------------
    // Egg recognition and inventory transactions
    // ---------------------------------------------------------------------

    private int countEggs(Player player, String tier) {
        int count = 0;
        for (ItemStack item : player.getInventory().getContents()) {
            if (tier.equals(readEggTier(item))) count += item.getAmount();
        }
        return count;
    }

    private boolean takeOneEgg(Player player, String tier) {
        ItemStack[] contents = player.getInventory().getContents();
        for (int slot = 0; slot < contents.length; slot++) {
            ItemStack item = contents[slot];
            if (!tier.equals(readEggTier(item))) continue;
            if (item.getAmount() <= 1) {
                player.getInventory().setItem(slot, null);
            } else {
                ItemStack clone = item.clone();
                clone.setAmount(clone.getAmount() - 1);
                player.getInventory().setItem(slot, clone);
            }
            return true;
        }
        return false;
    }

    private String readEggTier(ItemStack item) {
        if (item == null || item.getType().isAir() || !item.hasItemMeta()) return null;
        ItemMeta meta = item.getItemMeta();
        String tagged = meta.getPersistentDataContainer().get(eggTierKey, PersistentDataType.STRING);
        if (isTier(tagged)) return tagged;

        NamespacedKey model = meta.getItemModel();
        if (model != null && model.getNamespace().equalsIgnoreCase("ghostcandy")) {
            String path = model.getKey().toLowerCase(Locale.ROOT);
            for (String tier : tiers()) {
                if (path.equals("pet_egg_" + tier) || path.equals("shop_egg_" + tier) || path.equals("eggmenu_egg_" + tier)) return tier;
            }
        }
        if (meta.hasDisplayName()) {
            String name = ChatColor.stripColor(meta.getDisplayName()).toLowerCase(Locale.ROOT);
            for (String tier : tiers()) if (name.contains(tierRussian(tier))) return tier;
        }
        return null;
    }

    private void giveEggItem(Player player, String tier, int amount) {
        ItemStack item = createEggItem(tier, amount);
        Map<Integer, ItemStack> leftovers = player.getInventory().addItem(item);
        if (!leftovers.isEmpty()) {
            leftovers.values().forEach(leftover -> player.getWorld().dropItemNaturally(player.getLocation(), leftover));
            send(player, "inventory-full");
        }
    }

    private void migrateLegacyPhysicalKey(Player player) {
        int removed = removeLegacyKeys(player.getInventory().getContents(), player.getInventory()::setItem);
        int enderRemoved = removeLegacyKeys(player.getEnderChest().getContents(), player.getEnderChest()::setItem);
        removed += enderRemoved;
        if (removed > 0) {
            int total = addVirtualKeys(player.getUniqueId(), removed);
            send(player, "migrated-key", "%amount%", String.valueOf(total));
        }
    }

    @FunctionalInterface
    private interface SlotSetter { void set(int slot, ItemStack item); }

    private int removeLegacyKeys(ItemStack[] contents, SlotSetter setter) {
        int removed = 0;
        for (int slot = 0; slot < contents.length; slot++) {
            ItemStack item = contents[slot];
            if (item == null || item.getType().isAir() || !item.hasItemMeta()) continue;
            ItemMeta meta = item.getItemMeta();
            Byte marker = meta.getPersistentDataContainer().get(legacyKeyMarker, PersistentDataType.BYTE);
            NamespacedKey model = meta.getItemModel();
            boolean oldModel = model != null && model.getNamespace().equalsIgnoreCase("ghostcandy")
                    && (model.getKey().equalsIgnoreCase("pet_pickaxe") || model.getKey().equalsIgnoreCase("shop_egg_pickaxe"));
            String display = meta.hasDisplayName() ? ChatColor.stripColor(meta.getDisplayName()).toLowerCase(Locale.ROOT) : "";
            boolean oldName = display.contains("ghostcandy egg pickaxe") || display.contains("кирка для яиц") || display.contains("виртуальная кирка");
            if ((marker != null && marker == (byte) 1) || oldModel || oldName) {
                removed += Math.max(1, item.getAmount());
                setter.set(slot, null);
            }
        }
        return removed;
    }

    // ---------------------------------------------------------------------
    // Virtual key storage
    // ---------------------------------------------------------------------

    private int getVirtualKeys(UUID uuid) {
        String base = playerPath(uuid);
        if (!playerData.contains(base + ".keys")) {
            int legacy = playerData.getInt(base + ".virtual-key-charges", playerData.getBoolean(base + ".virtual-pickaxe", false) ? 1 : 0);
            if (legacy > 0) {
                playerData.set(base + ".keys", legacy);
                playerData.set(base + ".virtual-key-charges", null);
                playerData.set(base + ".virtual-pickaxe", null);
                savePlayerData();
            }
        }
        return Math.max(0, playerData.getInt(base + ".keys", 0));
    }

    private int addVirtualKeys(UUID uuid, int amount) {
        int total = Math.min(1_000_000, getVirtualKeys(uuid) + amount);
        setVirtualKeys(uuid, total);
        return total;
    }

    private void setVirtualKeys(UUID uuid, int amount) {
        playerData.set(playerPath(uuid) + ".keys", Math.max(0, amount));
        savePlayerData();
    }

    private boolean consumeVirtualKey(UUID uuid) {
        int current = getVirtualKeys(uuid);
        if (current <= 0) return false;
        setVirtualKeys(uuid, current - 1);
        return true;
    }

    // ---------------------------------------------------------------------
    // EcoPets config installation and checks
    // ---------------------------------------------------------------------

    private void installMissingEcoPetsConfigs() {
        ecoPetsReady = false;
        if (!getConfig().getBoolean("settings.auto-install-ecopets-configs", true)) {
            getLogger().warning("Автоустановка конфигов EcoPets отключена в config.yml.");
            return;
        }
        Plugin ecoPets = Bukkit.getPluginManager().getPlugin("EcoPets");
        if (ecoPets == null || !ecoPets.isEnabled()) {
            getLogger().warning("EcoPets не найден. Открытие яиц будет недоступно, пока EcoPets не включён.");
            return;
        }
        File folder = new File(ecoPets.getDataFolder(), "pets");
        if (!folder.exists() && !folder.mkdirs()) {
            getLogger().severe("Не удалось создать папку EcoPets/pets: " + folder.getAbsolutePath());
            return;
        }
        int installed = 0;
        for (String petId : allPetIds()) {
            File target = new File(folder, petId + ".yml");
            if (target.exists()) continue;
            String resource = "ecopets-pets/" + petId + ".yml";
            try (InputStream input = getResource(resource)) {
                if (input == null) {
                    getLogger().warning("В JAR отсутствует конфиг питомца: " + resource);
                    continue;
                }
                Files.copy(input, target.toPath());
                installed++;
                getLogger().info("Установлен конфиг EcoPets: " + petId + ".yml");
            } catch (IOException exception) {
                getLogger().severe("Не удалось установить " + petId + ".yml: " + exception.getMessage());
            }
        }
        if (installed > 0 && getConfig().getBoolean("settings.reload-ecopets-after-install", true)) {
            final int installedCount = installed;
            Bukkit.getScheduler().runTaskLater(this, () -> {
                if (Bukkit.getPluginManager().isPluginEnabled("EcoPets")) {
                    boolean accepted = Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "ecopets reload");
                    ecoPetsReady = accepted;
                    getLogger().info("EcoPets reload after installing " + installedCount + " configs: commandAccepted=" + accepted + ".");
                }
            }, 40L);
        } else {
            // If all configs existed before EcoPets enabled, its startup loader already read them.
            ecoPetsReady = installed == 0;
        }
    }

    private boolean hasPetConfig(String petId) {
        Plugin ecoPets = Bukkit.getPluginManager().getPlugin("EcoPets");
        if (ecoPets == null) return false;
        File file = new File(new File(ecoPets.getDataFolder(), "pets"), petId + ".yml");
        if (!file.isFile()) return false;
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
        return yaml.getString("name") != null && !yaml.getString("name").isBlank()
                && yaml.getString("entity-texture") != null
                && yaml.get("level-xp-requirements") instanceof List<?>;
    }

    // ---------------------------------------------------------------------
    // Persistence and utility
    // ---------------------------------------------------------------------

    private void loadPlayerData() {
        if (!getDataFolder().exists() && !getDataFolder().mkdirs()) getLogger().warning("Не удалось создать папку данных GhostCandyEggs.");
        playerDataFile = new File(getDataFolder(), "players.yml");
        playerData = YamlConfiguration.loadConfiguration(playerDataFile);
    }

    private void savePlayerData() {
        if (playerData == null || playerDataFile == null) return;
        try {
            playerData.save(playerDataFile);
        } catch (IOException exception) {
            getLogger().severe("Не удалось сохранить players.yml: " + exception.getMessage());
        }
    }

    private void clearPending(UUID uuid) {
        playerData.set(playerPath(uuid) + ".pending", null);
        savePlayerData();
    }

    private String playerPath(UUID uuid) {
        return "players." + uuid;
    }

    private List<String> claimedPets(UUID uuid) {
        return new ArrayList<>(new LinkedHashSet<>(playerData.getStringList(playerPath(uuid) + ".claimed-pets")));
    }

    private boolean isPetClaimed(UUID uuid, String petId) {
        return claimedPets(uuid).contains(petId);
    }

    private List<String> rewardsFor(String tier) {
        List<String> configured = getConfig().getStringList("rewards." + tier);
        return configured.size() >= 2 ? configured.subList(0, 2) : defaultRewards(tier);
    }

    private List<String> defaultRewards(String tier) {
        return switch (tier) {
            case "common" -> List.of("tiger", "skeleton");
            case "rare" -> List.of("blaze", "sea_serpent");
            case "mythic" -> List.of("ravager", "vampire");
            case "legendary" -> List.of("mancubus", "ghost_wisp");
            default -> List.of();
        };
    }

    private List<String> allPetIds() {
        LinkedHashSet<String> ids = new LinkedHashSet<>();
        for (String tier : tiers()) ids.addAll(rewardsFor(tier));
        return new ArrayList<>(ids);
    }

    private String petDisplay(String petId) {
        return getConfig().getString("pets." + petId + ".display", "&f" + petId);
    }

    private String tierDisplay(String tier) {
        return getConfig().getString("eggs." + tier + ".display", "&fЯйцо");
    }

    private boolean isTier(String tier) {
        for (String candidate : tiers()) if (candidate.equals(tier)) return true;
        return false;
    }

    private String[] tiers() {
        return new String[]{"common", "rare", "mythic", "legendary"};
    }

    private String tierRussian(String tier) {
        return switch (tier) {
            case "common" -> "обычное";
            case "rare" -> "редкое";
            case "mythic" -> "мифическое";
            case "legendary" -> "легендарное";
            default -> tier;
        };
    }

    private Component title(String text) {
        return LEGACY.deserialize(text == null ? "" : text);
    }

    private String color(String text) {
        return ChatColor.translateAlternateColorCodes('&', text == null ? "" : text);
    }

    private List<String> color(List<String> lines) {
        List<String> result = new ArrayList<>();
        for (String line : lines) result.add(color(line));
        return result;
    }

    private void send(CommandSender sender, String key, String... replacements) {
        String prefix = getConfig().getString("messages.prefix", "&dGhostCandy &8» &r");
        String message = getConfig().getString("messages." + key, "&cНе найдено сообщение: " + key);
        for (int i = 0; i + 1 < replacements.length; i += 2) message = message.replace(replacements[i], replacements[i + 1]);
        sender.sendMessage(color(prefix + message));
    }

    // ---------------------------------------------------------------------
    // Player events
    // ---------------------------------------------------------------------

    @EventHandler
    public void onPlayerJoin(PlayerJoinEvent event) {
        UUID uuid = event.getPlayer().getUniqueId();
        Bukkit.getScheduler().runTaskLater(this, () -> {
            Player player = event.getPlayer();
            if (!player.isOnline()) return;
            migrateLegacyPhysicalKey(player);
            if (playerData.contains(playerPath(uuid) + ".pending.stage")) send(player, "pending-on-join");
        }, 1L);
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        BukkitTask task = animationTasks.remove(event.getPlayer().getUniqueId());
        if (task != null) task.cancel();
    }

    @EventHandler
    public void onInventoryClose(InventoryCloseEvent event) {
        // Pending stage and costs are stored in players.yml, so closing the GUI never deletes the opening.
    }

    // ---------------------------------------------------------------------
    // GUI holder
    // ---------------------------------------------------------------------

    private static final class GuiHolder implements InventoryHolder {
        private enum View { MAIN, HATCH, CHOICE, CLAIM }
        private final UUID owner;
        private final View view;
        private final String tier;
        private final Map<Integer, String> actions = new HashMap<>();
        private String petId;
        private Inventory inventory;

        private GuiHolder(UUID owner, View view, String tier) {
            this.owner = owner;
            this.view = view;
            this.tier = tier;
        }

        private void setInventory(Inventory inventory) {
            this.inventory = inventory;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
