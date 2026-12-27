package fr.box;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.*;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.PigZombie;
import org.bukkit.entity.Player;
import org.bukkit.entity.Zombie;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

public class BoxPlugin extends JavaPlugin implements Listener {

    private record Reward(ItemStack item, int weight) {}

    /** Sert a reconnaitre nos menus. */
    private static class Menu implements InventoryHolder {
        final String box;
        final boolean animation;
        Inventory inv;
        Menu(String box, boolean animation) { this.box = box; this.animation = animation; }
        @Override public Inventory getInventory() { return inv; }
    }

    private final Map<String, List<Reward>> boxes = new HashMap<>();
    // Recompenses tirees mais pas encore donnees (animation en cours)
    private final Map<UUID, List<ItemStack>> pending = new HashMap<>();
    private NamespacedKey keyTag;
    private NamespacedKey recipeKey;
    private NamespacedKey minerRecipeKey;
    private NamespacedKey helmetTag;
    // Joueurs qui ont la vision nocturne grace au casque
    private final Set<UUID> helmetUsers = new HashSet<>();
    private static final int VISION_TICKS = 320; // > 10 s pour eviter le clignotement

    @Override
    public void onEnable() {
        saveDefaultConfig();
        keyTag = NamespacedKey.fromString("boxplugin:clef");
        recipeKey = NamespacedKey.fromString("boxplugin:clef_fermier");
        helmetTag = NamespacedKey.fromString("boxplugin:casque_mine");
        loadRewards();
        Bukkit.getScheduler().runTaskTimer(this, this::updateHelmets, 20, 20);

        ShapedRecipe recipe = new ShapedRecipe(recipeKey, createKey("fermier"));
        recipe.shape("CPC", "P P", "CPC");
        recipe.setIngredient('C', Material.PUMPKIN);
        recipe.setIngredient('P', Material.MELON);
        Bukkit.addRecipe(recipe);

        minerRecipeKey = NamespacedKey.fromString("boxplugin:clef_mineur");
        ShapedRecipe miner = new ShapedRecipe(minerRecipeKey, createKey("mineur"));
        miner.shape("FDF", "OPO", "R R");
        miner.setIngredient('F', Material.IRON_INGOT);
        miner.setIngredient('D', Material.LAPIS_LAZULI);
        miner.setIngredient('O', Material.GOLD_INGOT);
        miner.setIngredient('P', Material.STONE_PICKAXE);
        miner.setIngredient('R', Material.REDSTONE);
        Bukkit.addRecipe(miner);

        Bukkit.getPluginManager().registerEvents(this, this);
    }

    @Override
    public void onDisable() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            deliver(p);
            if (helmetUsers.remove(p.getUniqueId())) removeVision(p);
            if (p.getOpenInventory().getTopInventory().getHolder() instanceof Menu) p.closeInventory();
        }
        Bukkit.removeRecipe(recipeKey);
        Bukkit.removeRecipe(minerRecipeKey);
    }

    private void updateHelmets() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            ItemStack helmet = p.getInventory().getHelmet();
            if (helmet != null && helmet.hasItemMeta()
                    && helmet.getItemMeta().getPersistentDataContainer().has(helmetTag, PersistentDataType.BYTE)) {
                p.addPotionEffect(new PotionEffect(PotionEffectType.NIGHT_VISION, VISION_TICKS, 0, true, false, true));
                helmetUsers.add(p.getUniqueId());
            } else if (helmetUsers.remove(p.getUniqueId())) {
                removeVision(p);
            }
        }
    }

    // Ne retire pas une potion plus longue bue par le joueur
    private void removeVision(Player p) {
        PotionEffect effect = p.getPotionEffect(PotionEffectType.NIGHT_VISION);
        if (effect != null && !effect.isInfinite() && effect.getDuration() <= VISION_TICKS) {
            p.removePotionEffect(PotionEffectType.NIGHT_VISION);
        }
    }

    private void loadRewards() {
        boxes.clear();
        for (String box : List.of("hunter", "fermier", "mineur")) {
            List<Reward> list = new ArrayList<>();
            for (Map<?, ?> m : getConfig().getMapList("box." + box)) {
                Material mat = Material.matchMaterial(String.valueOf(m.get("item")));
                if (mat == null) {
                    getLogger().warning("Objet inconnu : " + m.get("item"));
                    continue;
                }
                ItemStack item = new ItemStack(mat, number(m.get("quantite"), 1));
                ItemMeta meta = item.getItemMeta();
                if (m.get("nom") != null) meta.displayName(text(m.get("nom").toString(), NamedTextColor.GOLD));
                if (m.get("enchantements") instanceof Map<?, ?> enchants) {
                    for (var e : enchants.entrySet()) {
                        Enchantment ench = Registry.ENCHANTMENT.get(NamespacedKey.minecraft(e.getKey().toString()));
                        if (ench != null) meta.addEnchant(ench, number(e.getValue(), 1), true);
                    }
                }
                if (box.equals("mineur") && mat == Material.IRON_HELMET) {
                    meta.getPersistentDataContainer().set(helmetTag, PersistentDataType.BYTE, (byte) 1);
                    meta.lore(List.of(text("Vision nocturne quand il est porte", NamedTextColor.AQUA)));
                }
                item.setItemMeta(meta);
                list.add(new Reward(item, Math.max(1, number(m.get("poids"), 1))));
            }
            boxes.put(box, list);
        }
    }

    private static int number(Object o, int def) {
        return o instanceof Number n ? n.intValue() : def;
    }

    private static Component text(String s, NamedTextColor color) {
        return Component.text(s, color).decoration(TextDecoration.ITALIC, false);
    }

    private static ItemStack icon(Material mat, Component name, Component... lore) {
        ItemStack item = new ItemStack(mat);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(name);
        meta.lore(List.of(lore));
        item.setItemMeta(meta);
        return item;
    }

    private static String boxName(String box) {
        return Character.toUpperCase(box.charAt(0)) + box.substring(1);
    }

    private ItemStack createKey(String box) {
        ItemStack key = icon(Material.TRIPWIRE_HOOK,
                text("Clef " + boxName(box), box.equals("hunter") ? NamedTextColor.RED
                        : box.equals("fermier") ? NamedTextColor.GREEN : NamedTextColor.AQUA),
                text("Clic droit pour ouvrir la box", NamedTextColor.GRAY));
        ItemMeta meta = key.getItemMeta();
        meta.getPersistentDataContainer().set(keyTag, PersistentDataType.STRING, box);
        meta.setEnchantmentGlintOverride(true);
        key.setItemMeta(meta);
        return key;
    }

    private String keyType(ItemStack item) {
        if (item == null || !item.hasItemMeta()) return null;
        return item.getItemMeta().getPersistentDataContainer().get(keyTag, PersistentDataType.STRING);
    }

    // ---------- Drop et craft ----------

    @EventHandler
    public void onZombieDeath(EntityDeathEvent e) {
        if (!(e.getEntity() instanceof Zombie) || e.getEntity() instanceof PigZombie) return;
        if (getConfig().getBoolean("joueur-requis") && e.getEntity().getKiller() == null) return;
        if (ThreadLocalRandom.current().nextDouble() < getConfig().getDouble("chance-clef-hunter")) {
            e.getDrops().add(createKey("hunter"));
        }
    }

    // Empeche d'utiliser une clef comme ingredient (ex : arbalete)
    @EventHandler
    public void onCraft(PrepareItemCraftEvent e) {
        for (ItemStack item : e.getInventory().getMatrix()) {
            if (keyType(item) != null) {
                e.getInventory().setResult(null);
                return;
            }
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        e.getPlayer().discoverRecipe(recipeKey);
        e.getPlayer().discoverRecipe(minerRecipeKey);
    }

    // ---------- Interface ----------

    @EventHandler
    public void onInteract(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_AIR && e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        String box = keyType(e.getItem());
        if (box == null) return;
        e.setCancelled(true); // la clef ne doit pas etre posee
        openPreview(e.getPlayer(), box);
    }

    private void openPreview(Player p, String box) {
        Menu menu = new Menu(box, false);
        menu.inv = Bukkit.createInventory(menu, 54, Component.text("Box " + boxName(box)));
        List<Reward> rewards = boxes.getOrDefault(box, List.of());
        int total = rewards.stream().mapToInt(Reward::weight).sum();
        for (int i = 0; i < Math.min(45, rewards.size()); i++) {
            ItemStack shown = rewards.get(i).item().clone();
            ItemMeta meta = shown.getItemMeta();
            String chance = String.format("Chance : %.1f%%", rewards.get(i).weight() * 100.0 / total);
            List<Component> lore = meta.hasLore() ? new ArrayList<>(meta.lore()) : new ArrayList<>();
            lore.add(text(chance, NamedTextColor.YELLOW));
            meta.lore(lore);
            shown.setItemMeta(meta);
            menu.inv.setItem(i, shown);
        }
        menu.inv.setItem(49, icon(Material.LIME_CONCRETE, text("OUVRIR LA BOX", NamedTextColor.GREEN),
                text("Consomme 1 clef", NamedTextColor.GRAY)));
        menu.inv.setItem(51, icon(Material.EMERALD_BLOCK, text("OUVRIR 5 BOX", NamedTextColor.GOLD),
                text("Consomme 5 clefs", NamedTextColor.GRAY)));
        p.openInventory(menu.inv);
    }

    private int countKeys(Player p, String box) {
        int total = 0;
        for (ItemStack item : p.getInventory().getContents()) {
            if (box.equals(keyType(item))) total += item.getAmount();
        }
        return total;
    }

    private void openFive(Player p, String box) {
        List<Reward> rewards = boxes.getOrDefault(box, List.of());
        if (!p.isOnline() || p.isDead() || rewards.isEmpty() || pending.containsKey(p.getUniqueId())) return;
        if (countKeys(p, box) < 5) {
            p.sendMessage(text("Il te faut 5 clefs !", NamedTextColor.RED));
            return;
        }
        List<ItemStack> won = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            takeKey(p, box);
            won.add(draw(rewards));
        }
        pending.put(p.getUniqueId(), won);

        Menu menu = new Menu(box, true);
        menu.inv = Bukkit.createInventory(menu, 27, Component.text("Ouverture de 5 box..."));
        ItemStack glass = icon(Material.GRAY_STAINED_GLASS_PANE, Component.text(" "));
        for (int i = 0; i < 27; i++) menu.inv.setItem(i, glass);
        p.openInventory(menu.inv);
        reveal(p, won, menu.inv, 0);
    }

    // Devoile les 5 recompenses une par une (cases 11 a 15)
    private void reveal(Player p, List<ItemStack> won, Inventory inv, int index) {
        Bukkit.getScheduler().runTaskLater(this, () -> {
            if (pending.get(p.getUniqueId()) != won) return;
            if (index < won.size()) {
                inv.setItem(11 + index, won.get(index));
                p.playSound(p.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 1f, 1f);
                reveal(p, won, inv, index + 1);
            } else {
                deliver(p);
            }
        }, 15);
    }

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder() instanceof Menu menu)) return;
        e.setCancelled(true);
        int slot = e.getRawSlot();
        if (menu.animation || (slot != 49 && slot != 51) || !(e.getWhoClicked() instanceof Player p)) return;
        // Au tick suivant : on ne change pas d'inventaire pendant un clic
        Bukkit.getScheduler().runTask(this, () -> {
            if (slot == 49) open(p, menu.box);
            else openFive(p, menu.box);
        });
    }

    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        if (e.getView().getTopInventory().getHolder() instanceof Menu) e.setCancelled(true);
    }

    private boolean takeKey(Player p, String box) {
        PlayerInventory inv = p.getInventory();
        for (int i = 0; i < inv.getSize(); i++) { // inclut la main secondaire
            ItemStack item = inv.getItem(i);
            if (box.equals(keyType(item))) {
                item.setAmount(item.getAmount() - 1);
                inv.setItem(i, item);
                return true;
            }
        }
        return false;
    }

    private ItemStack draw(List<Reward> rewards) {
        int roll = ThreadLocalRandom.current().nextInt(rewards.stream().mapToInt(Reward::weight).sum());
        for (Reward r : rewards) {
            roll -= r.weight();
            if (roll < 0) return r.item().clone();
        }
        throw new IllegalStateException();
    }

    private void open(Player p, String box) {
        List<Reward> rewards = boxes.getOrDefault(box, List.of());
        if (!p.isOnline() || p.isDead() || rewards.isEmpty() || pending.containsKey(p.getUniqueId())) return;
        if (!takeKey(p, box)) {
            p.sendMessage(text("Tu n'as plus de clef !", NamedTextColor.RED));
            p.closeInventory();
            return;
        }

        int steps = 30;
        List<ItemStack> strip = new ArrayList<>();
        for (int i = 0; i < steps + 9; i++) strip.add(draw(rewards));
        ItemStack won = draw(rewards);
        strip.set(steps + 4, won); // sera au centre a la fin
        List<ItemStack> prize = List.of(won);
        pending.put(p.getUniqueId(), prize);

        Menu menu = new Menu(box, true);
        menu.inv = Bukkit.createInventory(menu, 27, Component.text("Ouverture..."));
        ItemStack glass = icon(Material.GRAY_STAINED_GLASS_PANE, Component.text(" "));
        for (int i = 0; i < 27; i++) menu.inv.setItem(i, glass);
        ItemStack pointer = icon(Material.HOPPER, text("Ta recompense", NamedTextColor.GOLD));
        menu.inv.setItem(4, pointer);
        menu.inv.setItem(22, pointer);
        p.openInventory(menu.inv);
        animate(p, prize, menu.inv, strip, 0, steps);
    }

    private void animate(Player p, List<ItemStack> won, Inventory inv, List<ItemStack> strip, int step, int steps) {
        // Arret si la recompense a deja ete donnee (mort, deconnexion)
        if (pending.get(p.getUniqueId()) != won) return;
        for (int i = 0; i < 9; i++) inv.setItem(9 + i, strip.get(step + i));
        p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 0.4f, 1.5f);
        if (step < steps) {
            long delay = 1 + (step * step) / 150; // ralentit progressivement
            Bukkit.getScheduler().runTaskLater(this, () -> animate(p, won, inv, strip, step + 1, steps), delay);
        } else {
            Bukkit.getScheduler().runTaskLater(this, () -> {
                if (pending.get(p.getUniqueId()) == won) deliver(p);
            }, 20);
        }
    }

    private void deliver(Player p) {
        List<ItemStack> prizes = pending.remove(p.getUniqueId());
        if (prizes == null) return;
        for (ItemStack won : prizes) {
            p.getInventory().addItem(won.clone()).values()
                    .forEach(rest -> p.getWorld().dropItem(p.getLocation(), rest));
            p.sendMessage(text("Tu as gagne : " + won.getAmount() + "x ", NamedTextColor.GREEN).append(won.displayName()));
        }
        p.playSound(p.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 1f, 1f);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        deliver(e.getPlayer());
        if (helmetUsers.remove(e.getPlayer().getUniqueId())) removeVision(e.getPlayer());
    }

    @EventHandler
    public void onPlayerDeath(PlayerDeathEvent e) {
        if (e.getKeepInventory()) {
            deliver(e.getEntity());
        } else {
            List<ItemStack> prizes = pending.remove(e.getEntity().getUniqueId());
            if (prizes != null) e.getDrops().addAll(prizes);
        }
    }

    // ---------- Commandes ----------

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (args.length == 1 && args[0].equalsIgnoreCase("reload")) {
            reloadConfig();
            loadRewards();
            sender.sendMessage("Config rechargee.");
            return true;
        }
        if (args.length < 3 || !args[0].equalsIgnoreCase("give")) return false;
        Player target = Bukkit.getPlayerExact(args[1]);
        String box = args[2].toLowerCase(Locale.ROOT);
        if (target == null || !boxes.containsKey(box)) return false;
        int amount = 1;
        if (args.length > 3) {
            try {
                amount = Math.max(1, Math.min(64, Integer.parseInt(args[3])));
            } catch (NumberFormatException ex) {
                return false;
            }
        }
        ItemStack key = createKey(box);
        key.setAmount(amount);
        target.getInventory().addItem(key).values()
                .forEach(rest -> target.getWorld().dropItem(target.getLocation(), rest));
        sender.sendMessage(amount + " clef(s) " + box + " donnee(s) a " + target.getName());
        return true;
    }
}
