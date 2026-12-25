package pl.skrzynki;

import java.io.File;
import java.io.IOException;
import java.util.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.scheduler.BukkitRunnable;
import java.util.concurrent.ThreadLocalRandom;
import net.kyori.adventure.text.Component;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

public final class Skrzynki extends JavaPlugin implements Listener {
    private NamespacedKey partKey, keyKey;
    private final Set<Location> busy = new HashSet<>();

    private File file;
    private final List<ItemStack> loot = new ArrayList<>();
    private Menu editor;
    private final Set<ItemDisplay> previews = new HashSet<>();

    private static final class Menu implements InventoryHolder {
        Inventory inventory;
        @Override public Inventory getInventory() { return inventory; }
    }

    @Override
    public void onEnable() {
        file = new File(getDataFolder(), "nagrody.yml");
        for (Object o : YamlConfiguration.loadConfiguration(file).getList("nagrody", List.of())) {
            if (o instanceof ItemStack item) loot.add(item);
        }
        editor = new Menu();
        editor.inventory = getServer().createInventory(editor, 54, Component.text("Nagrody ze skrzynki"));
        for (int i = 0; i < Math.min(loot.size(), 54); i++) editor.inventory.setItem(i, loot.get(i).clone());
        partKey = new NamespacedKey(this, "czesc");
        keyKey = new NamespacedKey(this, "klucz");
        getServer().getPluginManager().registerEvents(this, this);
    }

    private void saveLoot() {
        loot.clear();
        for (ItemStack item : editor.inventory.getContents()) {
            if (item != null && !item.isEmpty()) loot.add(item.clone());
        }
        YamlConfiguration yml = new YamlConfiguration();
        yml.set("nagrody", loot);
        try {
            yml.save(file);
        } catch (IOException ex) {
            getLogger().severe("Nie mozna zapisac nagrod: " + ex.getMessage());
        }
    }

    @EventHandler
    public void onClose(InventoryCloseEvent e) {
        if (e.getInventory().getHolder() == editor) saveLoot();
    }

    @Override
    public void onDisable() {
        saveLoot();
        previews.forEach(Entity::remove);
    }

    private List<ItemDisplay> parts(Block b) {
        List<ItemDisplay> list = new ArrayList<>();
        for (Entity e : b.getWorld().getNearbyEntities(b.getLocation().add(0.5, 0.5, 0.5), 0.2, 0.2, 0.2)) {
            if (e instanceof ItemDisplay d && d.getPersistentDataContainer().has(partKey)) list.add(d);
        }
        return list;
    }

    private void spawn(Block b, String name) {
        ItemStack item = new ItemStack(Material.PAPER);
        ItemMeta meta = item.getItemMeta();
        meta.setItemModel(new NamespacedKey("skrzynki", name));
        item.setItemMeta(meta);
        b.getWorld().spawn(b.getLocation().add(0.5, 0.5, 0.5), ItemDisplay.class, d -> {
            d.setItemStack(item);
            d.getPersistentDataContainer().set(partKey, PersistentDataType.STRING, name);
        });
    }

    /** Obraca klape wokol tylnej krawedzi. */
    private void setLid(Block b, float degrees) {
        Quaternionf rot = new Quaternionf().rotateX((float) Math.toRadians(degrees));
        Vector3f pivot = new Vector3f(0, 0, 0.34375f);
        Vector3f shift = new Vector3f(pivot).sub(rot.transform(new Vector3f(pivot)));
        for (ItemDisplay d : parts(b)) {
            if (!"klapa".equals(d.getPersistentDataContainer().get(partKey, PersistentDataType.STRING))) continue;
            d.setInterpolationDelay(0);
            d.setInterpolationDuration(10);
            d.setTransformation(new Transformation(shift, rot, new Vector3f(1, 1, 1), new Quaternionf()));
        }
    }

    @Override
    public boolean onCommand(CommandSender s, Command c, String label, String[] args) {
        if (args.length == 0) return false;
        if (args[0].equalsIgnoreCase("klucz")) {
            Player target = args.length > 1 ? getServer().getPlayerExact(args[1])
                    : s instanceof Player self ? self : null;
            if (target == null) {
                s.sendMessage("Nie ma takiego gracza.");
                return true;
            }
            ItemStack key = new ItemStack(Material.TRIPWIRE_HOOK);
            ItemMeta meta = key.getItemMeta();
            meta.displayName(Component.text("Klucz do skrzynki F"));
            meta.getPersistentDataContainer().set(keyKey, PersistentDataType.BYTE, (byte) 1);
            key.setItemMeta(meta);
            target.getInventory().addItem(key);
            return true;
        }
        if (!(s instanceof Player p)) return true;
        if (args[0].equalsIgnoreCase("nagrody")) {
            p.openInventory(editor.inventory);
            return true;
        }
        Block b = p.getTargetBlockExact(5);
        if (b == null) {
            p.sendMessage("Popatrz na blok z bliska.");
            return true;
        }
        if (args[0].equalsIgnoreCase("postaw")) {
            Block above = b.getRelative(0, 1, 0);
            if (!above.getType().isAir()) {
                p.sendMessage("Nad tym blokiem nie ma miejsca.");
                return true;
            }
            above.setType(Material.BARRIER);
            spawn(above, "dol");
            spawn(above, "klapa");
            return true;
        }
        if (args[0].equalsIgnoreCase("usun")) {
            List<ItemDisplay> list = parts(b);
            if (list.isEmpty()) p.sendMessage("To nie jest skrzynka.");
            else {
                list.forEach(Entity::remove);
                b.setType(Material.AIR);
            }
            return true;
        }
        return false;
    }

    @EventHandler
    public void onClick(PlayerInteractEvent e) {
        Block b = e.getClickedBlock();
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK || e.getHand() != EquipmentSlot.HAND
                || b == null || b.getType() != Material.BARRIER || parts(b).isEmpty()) return;
        e.setCancelled(true);
        Player p = e.getPlayer();
        ItemStack hand = p.getInventory().getItemInMainHand();
        if (!hand.hasItemMeta() || !hand.getItemMeta().getPersistentDataContainer().has(keyKey)) {
            p.sendMessage("Potrzebujesz klucza!");
            return;
        }
        if (loot.isEmpty()) {
            p.sendMessage("Brak nagrod w skrzynce.");
            return;
        }
        if (!busy.add(b.getLocation())) return;
        // losujemy z kopii, zeby edycja w trakcie nic nie popsula
        List<ItemStack> pool = loot.stream().map(ItemStack::clone).toList();
        ThreadLocalRandom random = ThreadLocalRandom.current();
        ItemStack reward = pool.get(random.nextInt(pool.size())).clone();

        // nagroda trafia do gracza od razu, wiec nie przepadnie po wyjsciu
        hand.setAmount(hand.getAmount() - 1);
        p.getInventory().addItem(reward.clone()).values()
                .forEach(left -> p.getWorld().dropItemNaturally(p.getLocation(), left));

        Location center = b.getLocation().add(0.5, 1, 0.5);
        ItemDisplay show = b.getWorld().spawn(center, ItemDisplay.class, d -> {
            d.setPersistent(false);
            d.setBillboard(Display.Billboard.VERTICAL);
            d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.GROUND);
            d.setTeleportDuration(4);
        });
        previews.add(show);
        setLid(b, 100);
        b.getWorld().playSound(center, Sound.BLOCK_CHEST_OPEN, 1f, 1f);

        new BukkitRunnable() {
            int ticks;
            @Override
            public void run() {
                ticks += 4;
                if (ticks <= 60) {
                    show.setItemStack(pool.get(random.nextInt(pool.size())));
                    show.teleport(center.clone().add(0, ticks / 60.0, 0));
                    b.getWorld().playSound(center, Sound.UI_BUTTON_CLICK, 0.4f, 1.5f);
                }
                if (ticks == 60) {
                    show.setItemStack(reward);
                    b.getWorld().spawnParticle(Particle.HAPPY_VILLAGER, center.clone().add(0, 1, 0), 30, 0.3, 0.3, 0.3);
                    b.getWorld().playSound(center, Sound.ENTITY_PLAYER_LEVELUP, 1f, 1f);
                }
                if (ticks >= 100) {
                    show.remove();
                    previews.remove(show);
                    setLid(b, 0);
                    b.getWorld().playSound(center, Sound.BLOCK_CHEST_CLOSE, 1f, 1f);
                    busy.remove(b.getLocation());
                    cancel();
                }
            }
        }.runTaskTimer(this, 4L, 4L);
    }
}
