package pl.skrzynki;

import java.io.File;
import java.io.IOException;
import java.util.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.scheduler.BukkitRunnable;
import java.util.concurrent.ThreadLocalRandom;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

public final class Skrzynki extends JavaPlugin implements Listener {
    private static final Map<String, String> TYPY = new LinkedHashMap<>();
    static {
        String[][] t = {{"rzadka", "Rzadka"}, {"petow", "Petów"}, {"kostiumow", "Kostiumów"},
                {"eventowa", "Eventowa"}, {"epicka", "Epicka"}, {"anarchiczna", "Anarchiczna"},
                {"endu", "Endu"}, {"piekielna", "Piekielna"}, {"afk", "AFK"}};
        for (String[] x : t) TYPY.put(x[0], x[1]);
    }
    private NamespacedKey partKey, keyKey, typeKey, chanceKey;
    private static final float SKALA = 1.6f;
    private static final float PODSTAWA = (SKALA - 1) / 2;
    private final Set<Location> busy = new HashSet<>();

    private File file;
    /** Frytki schowane na czas animacji. */
    private final Map<ItemDisplay, ItemStack> hidden = new HashMap<>();
    /** Nagrody, ktore czekaja na koniec animacji. */
    private final Map<UUID, List<ItemStack>> pending = new HashMap<>();
    private final Map<String, Menu> editors = new HashMap<>();
    private final Set<ItemDisplay> previews = new HashSet<>();

    private static final class Menu implements InventoryHolder {
        Inventory inventory;
        @Override public Inventory getInventory() { return inventory; }
    }

    @Override
    public void onEnable() {
        file = new File(getDataFolder(), "nagrody.yml");
        YamlConfiguration yml = YamlConfiguration.loadConfiguration(file);
        TYPY.forEach((id, name) -> {
            Menu menu = new Menu();
            menu.inventory = getServer().createInventory(menu, 54, Component.text("Nagrody: " + name));
            List<?> saved = yml.getList(id, List.of());
            for (int i = 0; i < Math.min(saved.size(), 54); i++) {
                if (saved.get(i) instanceof ItemStack item) menu.inventory.setItem(i, item);
            }
            editors.put(id, menu);
        });
        partKey = new NamespacedKey(this, "czesc");
        keyKey = new NamespacedKey(this, "klucz");
        typeKey = new NamespacedKey(this, "typ");
        chanceKey = new NamespacedKey(this, "szansa");
        getServer().getPluginManager().registerEvents(this, this);
    }

    private static List<ItemStack> items(Inventory inventory) {
        List<ItemStack> list = new ArrayList<>();
        for (ItemStack item : inventory.getContents()) {
            if (item != null && !item.isEmpty()) list.add(item.clone());
        }
        return list;
    }

    private void saveLoot() {
        YamlConfiguration yml = new YamlConfiguration();
        editors.forEach((id, menu) -> yml.set(id, items(menu.inventory)));
        try {
            yml.save(file);
        } catch (IOException ex) {
            getLogger().severe("Nie mozna zapisac nagrod: " + ex.getMessage());
        }
    }

    private int chance(ItemStack item) {
        if (!item.hasItemMeta()) return 10;
        return item.getItemMeta().getPersistentDataContainer()
                .getOrDefault(chanceKey, PersistentDataType.INTEGER, 10);
    }

    /** Kopia przedmiotu bez dopisku o szansie. */
    private ItemStack clean(ItemStack item) {
        ItemStack copy = item.clone();
        ItemMeta meta = copy.getItemMeta();
        if (meta == null || !meta.getPersistentDataContainer().has(chanceKey)) return copy;
        meta.getPersistentDataContainer().remove(chanceKey);
        List<Component> lore = new ArrayList<>(Objects.requireNonNullElse(meta.lore(), List.of()));
        if (!lore.isEmpty()) lore.remove(lore.size() - 1);
        meta.lore(lore.isEmpty() ? null : lore);
        copy.setItemMeta(meta);
        return copy;
    }

    /** Dopisuje pod kazdym przedmiotem punkty i faktyczny procent. */
    private void refresh(Inventory inventory) {
        int total = items(inventory).stream().mapToInt(this::chance).sum();
        for (int i = 0; i < inventory.getSize(); i++) {
            ItemStack item = inventory.getItem(i);
            if (item == null || item.isEmpty()) continue;
            int points = chance(item);
            ItemStack copy = clean(item);
            ItemMeta meta = copy.getItemMeta();
            List<Component> lore = new ArrayList<>(Objects.requireNonNullElse(meta.lore(), List.of()));
            lore.add(Component.text(String.format("Szansa: %.1f%% (punkty: %d)",
                    100.0 * points / total, points), NamedTextColor.YELLOW));
            meta.lore(lore);
            meta.getPersistentDataContainer().set(chanceKey, PersistentDataType.INTEGER, points);
            copy.setItemMeta(meta);
            inventory.setItem(i, copy);
        }
    }

    @EventHandler
    public void onEditorClick(InventoryClickEvent e) {
        Inventory top = e.getView().getTopInventory();
        if (!(top.getHolder() instanceof Menu) || e.getClickedInventory() != top) return;
        ItemStack item = e.getCurrentItem();
        if (item == null || item.isEmpty() || !e.getCursor().isEmpty()) return;
        int change = switch (e.getClick()) {
            case RIGHT -> 5;
            case SHIFT_RIGHT -> -5;
            case DROP -> 1;
            case CONTROL_DROP -> -1;
            default -> 0;
        };
        if (change == 0) return;
        e.setCancelled(true);
        ItemMeta meta = item.getItemMeta();
        meta.getPersistentDataContainer().set(chanceKey, PersistentDataType.INTEGER,
                Math.max(1, Math.min(1000, chance(item) + change)));
        // clean() przy odswiezaniu usuwa ostatnia linie, wiec nowy przedmiot musi ja miec
        if (!item.getItemMeta().getPersistentDataContainer().has(chanceKey)) {
            List<Component> lore = new ArrayList<>(Objects.requireNonNullElse(meta.lore(), List.of()));
            lore.add(Component.empty());
            meta.lore(lore);
        }
        item.setItemMeta(meta);
        e.setCurrentItem(item);
        refresh(top);
    }

    @EventHandler
    public void onClose(InventoryCloseEvent e) {
        if (!(e.getInventory().getHolder() instanceof Menu)) return;
        saveLoot();
        // przedmioty wyjete z okna traca dopisek o szansie
        Inventory own = e.getPlayer().getInventory();
        for (int i = 0; i < own.getSize(); i++) {
            ItemStack item = own.getItem(i);
            if (item != null && item.hasItemMeta()
                    && item.getItemMeta().getPersistentDataContainer().has(chanceKey)) {
                own.setItem(i, clean(item));
            }
        }
    }

    /** Wydaje nagrode tylko raz: po animacji, przy wyjsciu lub przy wylaczeniu pluginu. */
    private void give(Player p, ItemStack reward) {
        List<ItemStack> list = pending.get(p.getUniqueId());
        if (list == null || !list.remove(reward)) return;
        p.getInventory().addItem(reward.clone()).values()
                .forEach(left -> p.getWorld().dropItemNaturally(p.getLocation(), left));
    }

    private void giveAll(Player p) {
        for (ItemStack reward : List.copyOf(pending.getOrDefault(p.getUniqueId(), List.of()))) {
            give(p, reward);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        giveAll(e.getPlayer());
    }

    @Override
    public void onDisable() {
        getServer().getOnlinePlayers().forEach(this::giveAll);
        saveLoot();
        previews.forEach(Entity::remove);
        hidden.forEach(ItemDisplay::setItemStack);
    }

    private List<Display> parts(Block b) {
        List<Display> list = new ArrayList<>();
        for (Entity e : b.getWorld().getNearbyEntities(b.getLocation().add(0.5, 0.5, 0.5), 0.2, 0.2, 0.2)) {
            if (e instanceof Display d && d.getPersistentDataContainer().has(partKey)) list.add(d);
        }
        return list;
    }

    private void spawn(Block b, String name, String type) {
        ItemStack item = new ItemStack(Material.PAPER);
        ItemMeta meta = item.getItemMeta();
        meta.setItemModel(new NamespacedKey("skrzynki", name + "_" + type));
        item.setItemMeta(meta);
        b.getWorld().spawn(b.getLocation().add(0.5, 0.5, 0.5), ItemDisplay.class, d -> {
            d.setItemStack(item);
            d.setTransformation(new Transformation(new Vector3f(0, PODSTAWA, 0), new Quaternionf(),
                    new Vector3f(SKALA, SKALA, SKALA), new Quaternionf()));
            d.getPersistentDataContainer().set(partKey, PersistentDataType.STRING, name);
            d.getPersistentDataContainer().set(typeKey, PersistentDataType.STRING, type);
        });
    }

    private String typeOf(Block b) {
        for (Display d : parts(b)) {
            String type = d.getPersistentDataContainer().get(typeKey, PersistentDataType.STRING);
            if (type != null) return type;
        }
        return "rzadka";
    }

    @Override
    public List<String> onTabComplete(CommandSender s, Command c, String alias, String[] args) {
        if (args.length == 1) return List.of("postaw", "usun", "nagrody", "klucz");
        if (args.length == 2) return TYPY.keySet().stream().filter(t -> t.startsWith(args[1])).toList();
        return null;
    }

    /** Obraca klape wokol tylnej krawedzi. */
    private void setLid(Block b, float degrees) {
        Quaternionf rot = new Quaternionf().rotateX((float) Math.toRadians(degrees));
        Vector3f pivot = new Vector3f(0, 0, 0.34375f * SKALA);
        Vector3f shift = new Vector3f(pivot).sub(rot.transform(new Vector3f(pivot)));
        shift.y += PODSTAWA;
        for (Display d : parts(b)) {
            if (!"klapa".equals(d.getPersistentDataContainer().get(partKey, PersistentDataType.STRING))) continue;
            d.setInterpolationDelay(0);
            d.setInterpolationDuration(10);
            d.setTransformation(new Transformation(shift, rot, new Vector3f(SKALA, SKALA, SKALA), new Quaternionf()));
        }
    }

    @Override
    public boolean onCommand(CommandSender s, Command c, String label, String[] args) {
        if (args.length == 0) return false;
        String action = args[0].toLowerCase(Locale.ROOT);
        String type = args.length > 1 ? args[1].toLowerCase(Locale.ROOT) : "";
        if (!action.equals("usun") && !TYPY.containsKey(type)) {
            s.sendMessage("Podaj rodzaj: " + String.join(", ", TYPY.keySet()));
            return true;
        }
        if (action.equals("klucz")) {
            Player target = args.length > 2 ? getServer().getPlayerExact(args[2])
                    : s instanceof Player self ? self : null;
            if (target == null) {
                s.sendMessage("Nie ma takiego gracza.");
                return true;
            }
            ItemStack key = new ItemStack(Material.TRIPWIRE_HOOK);
            ItemMeta meta = key.getItemMeta();
            meta.displayName(Component.text("Klucz: " + TYPY.get(type), NamedTextColor.GOLD));
            meta.getPersistentDataContainer().set(keyKey, PersistentDataType.STRING, type);
            meta.setItemModel(new NamespacedKey("skrzynki", "klucz_" + type));
            key.setItemMeta(meta);
            target.getInventory().addItem(key);
            return true;
        }
        if (!(s instanceof Player p)) return true;
        if (action.equals("nagrody")) {
            refresh(editors.get(type).inventory);
            p.openInventory(editors.get(type).inventory);
            return true;
        }
        Block b = p.getTargetBlockExact(5);
        if (b == null) {
            p.sendMessage("Popatrz na blok z bliska.");
            return true;
        }
        if (action.equals("postaw")) {
            Block above = b.getRelative(0, 1, 0);
            if (!above.getType().isAir()) {
                p.sendMessage("Nad tym blokiem nie ma miejsca.");
                return true;
            }
            above.setType(Material.BARRIER);
            spawn(above, "dol", type);
            spawn(above, "klapa", type);
            return true;
        }
        if (action.equals("usun")) {
            List<Display> list = parts(b);
            // napis wisi blok wyzej
            for (Entity e : b.getWorld().getNearbyEntities(b.getLocation().add(0.5, 1.9, 0.5), 0.2, 0.2, 0.2)) {
                if (e instanceof TextDisplay d && d.getPersistentDataContainer().has(partKey)) list.add(d);
            }
            if (b.getType() != Material.BARRIER || list.isEmpty()) p.sendMessage("To nie jest skrzynka.");
            else {
                list.forEach(Entity::remove);
                b.setType(Material.AIR);
            }
            return true;
        }
        return false;
    }

    /** Ustawia gore skrzynki: wysokosc, obrot wokol osi i przechyl. */
    private void pose(Block b, double up, double spin, double tilt) {
        Quaternionf rot = new Quaternionf().rotateY((float) spin).rotateZ((float) tilt);
        for (Display d : parts(b)) {
            if (!"klapa".equals(d.getPersistentDataContainer().get(partKey, PersistentDataType.STRING))) continue;
            d.setInterpolationDelay(0);
            d.setInterpolationDuration(4);
            d.setTransformation(new Transformation(new Vector3f(0, PODSTAWA + (float) up, 0), rot,
                    new Vector3f(SKALA, SKALA, SKALA), new Quaternionf()));
        }
    }

    private void animate(Block b, String type, int t, Location at) {
        double rise = Math.min(1.0, t / 20.0);
        double hop = Math.abs(Math.sin(t / 8.0));
        double shake = (t / 4 % 2 == 0) ? 0.2 : -0.2;
        World w = b.getWorld();
        switch (type) {
            case "epicka" -> { // gorna bulka unosi sie i powoli kreci
                pose(b, 0.6 * rise, t / 12.0, 0);
                w.spawnParticle(Particle.HAPPY_VILLAGER, at, 3, 0.5, 0.2, 0.5);
            }
            case "petow" -> { // parowka skacze
                pose(b, 0.6 * hop, 0, shake / 2);
                w.spawnParticle(Particle.HEART, at, 1, 0.5, 0.3, 0.5);
            }
            case "kostiumow" -> { // donut wiruje i faluje
                pose(b, 0.3 * rise + 0.2 * hop, t / 6.0, 0.25);
                w.spawnParticle(Particle.END_ROD, at, 3, 0.6, 0.3, 0.6, 0.01);
            }
            case "eventowa" -> { // deser strzela fajerwerkami
                pose(b, 0.4 * hop, t / 10.0, 0);
                w.spawnParticle(Particle.FIREWORK, at.clone().add(0, 0.6, 0), 8, 0.2, 0.2, 0.2, 0.08);
            }
            case "anarchiczna" -> { // pizza lata jak podrzucone ciasto
                pose(b, 0.7 * hop, t / 4.0, 0);
                w.spawnParticle(Particle.SMOKE, at, 6, 0.4, 0.1, 0.4, 0.01);
            }
            case "endu" -> { // napoj trzesie sie, portalowe czasteczki
                pose(b, 0.3 * rise, 0, shake);
                w.spawnParticle(Particle.PORTAL, at, 25, 0.3, 0.3, 0.3, 0.5);
            }
            case "piekielna" -> { // taco drzy w ogniu
                pose(b, 0.3 * rise, shake, shake / 2);
                w.spawnParticle(Particle.FLAME, at, 10, 0.5, 0.2, 0.5, 0.02);
            }
            default -> { // nuggetsy podskakuja
                pose(b, 0.5 * hop, 0, shake / 2);
                w.spawnParticle(Particle.CLOUD, at, 3, 0.4, 0.1, 0.4, 0.01);
            }
        }
    }

    private ItemDisplay floating(Location at, ItemDisplay.ItemDisplayTransform transform, ItemStack item) {
        ItemDisplay display = at.getWorld().spawn(at, ItemDisplay.class, d -> {
            d.setPersistent(false);
            d.setItemStack(item);
            d.setItemDisplayTransform(transform);
            d.setTeleportDuration(4);
            if (transform == ItemDisplay.ItemDisplayTransform.GROUND) d.setBillboard(Display.Billboard.VERTICAL);
        });
        previews.add(display);
        return display;
    }

    @EventHandler
    public void onClick(PlayerInteractEvent e) {
        Block b = e.getClickedBlock();
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK || e.getHand() != EquipmentSlot.HAND
                || b == null || b.getType() != Material.BARRIER || parts(b).isEmpty()) return;
        e.setCancelled(true);
        Player p = e.getPlayer();
        ItemStack hand = p.getInventory().getItemInMainHand();
        String type = typeOf(b);
        if (!hand.hasItemMeta() || !type.equals(hand.getItemMeta().getPersistentDataContainer()
                .get(keyKey, PersistentDataType.STRING))) {
            p.sendMessage("Potrzebujesz klucza: " + TYPY.get(type));
            return;
        }
        List<ItemStack> pool = items(editors.get(type).inventory);
        if (pool.isEmpty()) {
            p.sendMessage("Brak nagrod w skrzynce.");
            return;
        }
        if (!busy.add(b.getLocation())) return;
        // losujemy z kopii, zeby edycja w trakcie nic nie popsula
        ThreadLocalRandom random = ThreadLocalRandom.current();
        int roll = random.nextInt(pool.stream().mapToInt(this::chance).sum());
        ItemStack won = pool.get(0);
        for (ItemStack item : pool) {
            roll -= chance(item);
            if (roll < 0) {
                won = item;
                break;
            }
        }
        ItemStack reward = clean(won);

        hand.setAmount(hand.getAmount() - 1);
        pending.computeIfAbsent(p.getUniqueId(), id -> new ArrayList<>()).add(reward);

        Location center = b.getLocation().add(0.5, 1.4, 0.5);
        ItemDisplay show = b.getWorld().spawn(center, ItemDisplay.class, d -> {
            d.setPersistent(false);
            d.setBillboard(Display.Billboard.VERTICAL);
            d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.GROUND);
            d.setTeleportDuration(4);
        });
        previews.add(show);

        // rzadka (frytki): zamiast otwierania klapy frytki wylatuja i kraza
        boolean frytki = type.equals("rzadka");
        List<ItemDisplay> fries = new ArrayList<>();
        List<ItemDisplay> ring = new ArrayList<>();
        ItemDisplay lid = null;
        if (frytki) {
            for (Display d : parts(b)) {
                if (d instanceof ItemDisplay part && "klapa".equals(
                        d.getPersistentDataContainer().get(partKey, PersistentDataType.STRING))) lid = part;
            }
            if (lid != null) {
                hidden.put(lid, lid.getItemStack());
                lid.setItemStack(new ItemStack(Material.AIR));
            }
            ItemStack fry = new ItemStack(Material.PAPER);
            ItemMeta meta = fry.getItemMeta();
            meta.setItemModel(new NamespacedKey("skrzynki", "frytka"));
            fry.setItemMeta(meta);
            for (int i = 0; i < 6; i++) {
                fries.add(floating(center, ItemDisplay.ItemDisplayTransform.NONE, fry));
                ring.add(floating(center, ItemDisplay.ItemDisplayTransform.GROUND,
                        clean(pool.get(random.nextInt(pool.size())))));
            }
        }
        ItemDisplay hiddenLid = lid;
        b.getWorld().playSound(center, Sound.BLOCK_CHEST_OPEN, 1f, 1f);

        new BukkitRunnable() {
            int ticks;
            @Override
            public void run() {
                ticks += 4;
                if (!frytki && ticks < 100) animate(b, type, ticks, center);
                double grow = Math.min(1.0, ticks / 24.0);
                for (int i = 0; i < fries.size(); i++) {
                    double angle = ticks / 10.0 + i * Math.PI / 3;
                    fries.get(i).teleport(center.clone().add(Math.cos(angle) * 0.55 * grow,
                            grow * (0.5 + 0.15 * Math.sin(angle * 2)), Math.sin(angle) * 0.55 * grow));
                }
                for (int i = 0; i < ring.size(); i++) {
                    double angle = -ticks / 14.0 + i * Math.PI / 3;
                    ring.get(i).teleport(center.clone().add(Math.cos(angle) * 1.2 * grow,
                            0.4 * grow, Math.sin(angle) * 1.2 * grow));
                    if (ticks < 60 && ticks % 8 == 0) {
                        ring.get(i).setItemStack(clean(pool.get(random.nextInt(pool.size()))));
                    }
                }
                if (ticks <= 60) {
                    show.setItemStack(clean(pool.get(random.nextInt(pool.size()))));
                    show.teleport(center.clone().add(0, ticks / 60.0, 0));
                    b.getWorld().playSound(center, Sound.UI_BUTTON_CLICK, 0.4f, 1.5f);
                }
                if (ticks == 60) {
                    show.setItemStack(reward);
                    give(p, reward);
                    ring.forEach(d -> {
                        d.remove();
                        previews.remove(d);
                    });
                    ring.clear();
                    b.getWorld().spawnParticle(Particle.HAPPY_VILLAGER, center.clone().add(0, 1, 0), 30, 0.3, 0.3, 0.3);
                    b.getWorld().playSound(center, Sound.ENTITY_PLAYER_LEVELUP, 1f, 1f);
                }
                if (ticks >= 100) {
                    show.remove();
                    previews.remove(show);
                    fries.forEach(d -> {
                        d.remove();
                        previews.remove(d);
                    });
                    if (hiddenLid != null) hiddenLid.setItemStack(hidden.remove(hiddenLid));
                    if (!frytki) setLid(b, 0);
                    b.getWorld().playSound(center, Sound.BLOCK_CHEST_CLOSE, 1f, 1f);
                    busy.remove(b.getLocation());
                    cancel();
                }
            }
        }.runTaskTimer(this, 4L, 4L);
    }
}
