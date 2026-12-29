package pl.skrzynki;

import java.io.File;
import java.io.IOException;
import java.util.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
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
    private final Set<UUID> busy = new HashSet<>();

    private File file;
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
        if (args.length == 1) return List.of("postaw", "usun", "nagrody", "klucz", "obroc");
        if (args.length == 2 && args[0].equalsIgnoreCase("obroc")) return List.of("45", "90", "180", "270");
        if (args.length == 2) return TYPY.keySet().stream().filter(t -> t.startsWith(args[1])).toList();
        return null;
    }

    /** Ustawia kat skrzynki, na ktora patrzy gracz. Bez liczby obraca o 90 stopni. */
    private void rotate(Player p, String[] args) {
        Block b = p.getTargetBlockExact(5);
        if (b == null || b.getType() != Material.BARRIER || parts(b).isEmpty()) {
            p.sendMessage("Popatrz z bliska na skrzynke.");
            return;
        }
        Float degrees = null;
        if (args.length > 1) {
            try {
                degrees = Float.parseFloat(args[1]);
            } catch (NumberFormatException ex) {
                p.sendMessage("Uzycie: /skrzynka obroc <stopnie>, np. /skrzynka obroc 90");
                return;
            }
        }
        for (Display d : parts(b)) {
            float yaw = degrees != null ? degrees : d.getLocation().getYaw() + 90;
            d.setRotation(((yaw % 360) + 360) % 360, 0);
        }
        p.sendMessage("Obrocono skrzynke.");
    }

    @Override
    public boolean onCommand(CommandSender s, Command c, String label, String[] args) {
        if (args.length == 0) return false;
        String action = args[0].toLowerCase(Locale.ROOT);
        String type = args.length > 1 ? args[1].toLowerCase(Locale.ROOT) : "";
        if (action.equals("obroc")) {
            if (s instanceof Player p) rotate(p, args);
            return true;
        }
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

    /** Ustawia prywatna gore skrzynki: wysokosc, obrot i przechyl. */
    private void pose(Display d, double up, double spin, double tilt) {
        if (d == null) return;
        Quaternionf rot = new Quaternionf().rotateY((float) spin).rotateZ((float) tilt);
        d.setInterpolationDelay(0);
        d.setInterpolationDuration(4);
        d.setTransformation(new Transformation(new Vector3f(0, PODSTAWA + (float) up, 0), rot,
                new Vector3f(SKALA, SKALA, SKALA), new Quaternionf()));
    }

    private void animate(Player p, Display lid, String type, int t, Location at) {
        double rise = Math.min(1.0, t / 20.0);
        double hop = Math.abs(Math.sin(t / 8.0));
        double shake = (t / 4 % 2 == 0) ? 0.2 : -0.2;
        switch (type) {
            case "epicka" -> { // gorna bulka unosi sie i powoli kreci
                pose(lid, 0.6 * rise, t / 12.0, 0);
                p.spawnParticle(Particle.HAPPY_VILLAGER, at, 3, 0.5, 0.2, 0.5);
            }
            case "petow" -> { // parowka skacze
                pose(lid, 0.6 * hop, 0, shake / 2);
                p.spawnParticle(Particle.HEART, at, 1, 0.5, 0.3, 0.5);
            }
            case "kostiumow" -> { // donut wiruje i faluje
                pose(lid, 0.3 * rise + 0.2 * hop, t / 6.0, 0.25);
                p.spawnParticle(Particle.END_ROD, at, 3, 0.6, 0.3, 0.6, 0.01);
            }
            case "eventowa" -> { // deser strzela fajerwerkami
                pose(lid, 0.4 * hop, t / 10.0, 0);
                p.spawnParticle(Particle.FIREWORK, at.clone().add(0, 0.6, 0), 8, 0.2, 0.2, 0.2, 0.08);
            }
            case "anarchiczna" -> { // pizza lata jak podrzucone ciasto
                pose(lid, 0.7 * hop, t / 4.0, 0);
                p.spawnParticle(Particle.SMOKE, at, 6, 0.4, 0.1, 0.4, 0.01);
            }
            case "endu" -> { // cola tryska ze slomki i rozlewa sie wokol
                Particle.DustOptions cola = new Particle.DustOptions(Color.fromRGB(75, 35, 12), 1.5f);
                Location top = at.clone().add(0, 0.2, 0);
                for (int stream = 0; stream < 8; stream++) {
                    double angle = stream * Math.PI / 4 + t / 30.0;
                    for (double k = 0; k <= 1.0; k += 0.1) {
                        double r = 1.3 * k * rise;
                        p.spawnParticle(Particle.DUST, top.clone().add(Math.cos(angle) * r,
                                2.4 * k * (1 - k) - 1.6 * k * k, Math.sin(angle) * r), 1, 0, 0, 0, 0, cola);
                    }
                }
                p.spawnParticle(Particle.DUST, at.clone().add(0, -1.3, 0), (int) (40 * rise),
                        0.8 * rise, 0.02, 0.8 * rise, 0, cola);
            }
            case "piekielna" -> { // taco drzy w ogniu
                pose(lid, 0.3 * rise, shake, shake / 2);
                p.spawnParticle(Particle.FLAME, at, 10, 0.5, 0.2, 0.5, 0.02);
            }
            default -> { // nuggetsy podskakuja
                pose(lid, 0.5 * hop, 0, shake / 2);
                p.spawnParticle(Particle.CLOUD, at, 3, 0.4, 0.1, 0.4, 0.01);
            }
        }
    }

    private ItemDisplay floating(Player p, Location at, ItemDisplay.ItemDisplayTransform transform, ItemStack item) {
        ItemDisplay display = at.getWorld().spawn(at, ItemDisplay.class, d -> {
            d.setPersistent(false);
            d.setVisibleByDefault(false);
            d.setItemStack(item);
            d.setItemDisplayTransform(transform);
            d.setTeleportDuration(4);
            if (transform == ItemDisplay.ItemDisplayTransform.GROUND) d.setBillboard(Display.Billboard.VERTICAL);
        });
        p.showEntity(this, display);
        previews.add(display);
        return display;
    }

    private static final class MassMenu implements InventoryHolder {
        String type;
        Block block;
        boolean choose;
        boolean reels;
        Inventory inventory;
        @Override public Inventory getInventory() { return inventory; }
    }

    private ItemStack draw(List<ItemStack> pool) {
        int roll = ThreadLocalRandom.current().nextInt(pool.stream().mapToInt(this::chance).sum());
        for (ItemStack item : pool) {
            roll -= chance(item);
            if (roll < 0) return clean(item);
        }
        return clean(pool.get(0));
    }

    private boolean isKey(ItemStack item, String type) {
        return item != null && item.hasItemMeta() && type.equals(item.getItemMeta()
                .getPersistentDataContainer().get(keyKey, PersistentDataType.STRING));
    }

    private int countKeys(Player p, String type) {
        int count = 0;
        for (ItemStack item : p.getInventory().getStorageContents()) {
            if (isKey(item, type)) count += item.getAmount();
        }
        return count;
    }

    /** Niewidzialny przedmiot: przycisk jest namalowany w tle, tu zostaje tylko opis. */
    private void takeKeys(Player p, String type, int left) {
        ItemStack[] contents = p.getInventory().getStorageContents();
        for (int i = 0; i < contents.length && left > 0; i++) {
            if (!isKey(contents[i], type)) continue;
            int take = Math.min(left, contents[i].getAmount());
            contents[i].setAmount(contents[i].getAmount() - take);
            left -= take;
        }
        p.getInventory().setStorageContents(contents);
    }

    private static ItemStack button(String name, NamedTextColor color) {
        ItemStack item = new ItemStack(Material.PAPER);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(Component.text(name, color));
        meta.setItemModel(new NamespacedKey("skrzynki", "pusty"));
        item.setItemMeta(meta);
        return item;
    }

    private ItemStack counter(Player p, String type) {
        int keys = countKeys(p, type);
        ItemStack item = button("Twoje klucze: " + keys, NamedTextColor.GOLD);
        ItemMeta meta = item.getItemMeta();
        meta.setItemModel(new NamespacedKey("skrzynki", "klucz_" + type));
        meta.setMaxStackSize(99);
        item.setItemMeta(meta);
        item.setAmount(Math.max(1, Math.min(99, keys)));
        return item;
    }

    private void openMass(Player p, Block block, String type) {
        MassMenu menu = new MassMenu();
        menu.type = type;
        menu.block = block;
        Component title = Component.text("\uE001\uE000", NamedTextColor.WHITE)
                .font(net.kyori.adventure.key.Key.key("skrzynki", "gui"));
        menu.inventory = getServer().createInventory(menu, 54, title);

        // podglad nagrod z procentami
        List<ItemStack> pool = items(editors.get(type).inventory);
        int total = pool.stream().mapToInt(this::chance).sum();
        for (int i = 0; i < Math.min(pool.size(), 45); i++) {
            ItemStack shown = clean(pool.get(i));
            ItemMeta meta = shown.getItemMeta();
            List<Component> lore = new ArrayList<>(Objects.requireNonNullElse(meta.lore(), List.of()));
            lore.add(Component.text(String.format("Szansa: %.1f%%", 100.0 * chance(pool.get(i)) / total),
                    NamedTextColor.YELLOW));
            meta.lore(lore);
            shown.setItemMeta(meta);
            menu.inventory.setItem(i, shown);
        }
        for (int slot = 45; slot <= 47; slot++) menu.inventory.setItem(slot, button("Otwórz 1", NamedTextColor.GREEN));
        menu.inventory.setItem(48, button("Otwórz kilka (2-6)", NamedTextColor.RED));
        menu.inventory.setItem(50, button("Otwórz kilka (2-6)", NamedTextColor.RED));
        menu.inventory.setItem(49, counter(p, type));
        for (int slot = 51; slot <= 53; slot++) {
            menu.inventory.setItem(slot, button("Otwórz wszystkie (max 64)", NamedTextColor.RED));
        }
        p.openInventory(menu.inventory);
    }

    /** Drugie okno: ile skrzynek otworzyc naraz. */
    private void openChooser(Player p, Block block, String type) {
        MassMenu menu = new MassMenu();
        menu.type = type;
        menu.block = block;
        menu.choose = true;
        menu.inventory = getServer().createInventory(menu, 27,
                Component.text("Ile otworzyć? Klucze: " + countKeys(p, type)));
        for (int n = 2; n <= 6; n++) {
            ItemStack item = new ItemStack(Material.LIME_DYE, n);
            ItemMeta meta = item.getItemMeta();
            meta.displayName(Component.text("Otwórz " + n, NamedTextColor.GREEN));
            item.setItemMeta(meta);
            menu.inventory.setItem(9 + n, item);
        }
        ItemStack back = new ItemStack(Material.ARROW);
        ItemMeta meta = back.getItemMeta();
        meta.displayName(Component.text("Wróć", NamedTextColor.GRAY));
        back.setItemMeta(meta);
        menu.inventory.setItem(22, back);
        p.openInventory(menu.inventory);
    }

    private static ItemStack pane(Material material) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(Component.empty());
        item.setItemMeta(meta);
        return item;
    }

    /** Animacja losowania kilku skrzynek naraz: kazda ma swoja kolumne. */
    private void openReels(Player p, Block block, String type, int wanted) {
        List<ItemStack> pool = items(editors.get(type).inventory);
        int amount = Math.min(wanted, countKeys(p, type));
        if (pool.isEmpty() || amount == 0) {
            p.sendMessage(pool.isEmpty() ? "Brak nagrod w skrzynce." : "Nie masz kluczy!");
            return;
        }
        if (!busy.add(p.getUniqueId())) return;
        takeKeys(p, type, amount);

        int[][] layouts = {{4}, {3, 5}, {2, 4, 6}, {1, 3, 5, 7}, {2, 3, 4, 5, 6}, {1, 2, 3, 5, 6, 7}};
        int[] columns = layouts[amount - 1];
        List<ItemStack> rewards = new ArrayList<>();
        for (int i = 0; i < amount; i++) rewards.add(draw(pool));
        pending.computeIfAbsent(p.getUniqueId(), id -> new ArrayList<>()).addAll(rewards);

        MassMenu menu = new MassMenu();
        menu.type = type;
        menu.block = block;
        menu.reels = true;
        menu.inventory = getServer().createInventory(menu, 45, Component.text("Losowanie x" + amount));
        for (int i = 0; i < 45; i++) menu.inventory.setItem(i, pane(Material.BLACK_STAINED_GLASS_PANE));
        for (int c : columns) {
            menu.inventory.setItem(c, pane(Material.RED_STAINED_GLASS_PANE));
            menu.inventory.setItem(36 + c, pane(Material.RED_STAINED_GLASS_PANE));
        }
        p.openInventory(menu.inventory);

        ThreadLocalRandom random = ThreadLocalRandom.current();
        new BukkitRunnable() {
            int ticks;
            int stopped;
            @Override
            public void run() {
                ticks += 2;
                // kolumny zatrzymuja sie jedna po drugiej, co pol sekundy
                for (int i = stopped; i < columns.length; i++) {
                    int c = columns[i];
                    menu.inventory.setItem(27 + c, menu.inventory.getItem(18 + c));
                    menu.inventory.setItem(18 + c, menu.inventory.getItem(9 + c));
                    menu.inventory.setItem(9 + c, clean(pool.get(random.nextInt(pool.size()))));
                }
                p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 0.3f, 1.4f);
                if (stopped < columns.length && ticks >= 50 + stopped * 10) {
                    int c = columns[stopped];
                    menu.inventory.setItem(18 + c, rewards.get(stopped));
                    menu.inventory.setItem(c, pane(Material.LIME_STAINED_GLASS_PANE));
                    menu.inventory.setItem(36 + c, pane(Material.LIME_STAINED_GLASS_PANE));
                    p.playSound(p.getLocation(), Sound.BLOCK_NOTE_BLOCK_PLING, 1f, 1f + stopped * 0.15f);
                    stopped++;
                }
                if (stopped == columns.length) {
                    rewards.forEach(reward -> give(p, reward));
                    p.playSound(p.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 1f, 1f);
                    busy.remove(p.getUniqueId());
                    cancel();
                }
            }
        }.runTaskTimer(Skrzynki.this, 2L, 2L);
    }

    @EventHandler
    public void onMassDrag(InventoryDragEvent e) {
        if (e.getView().getTopInventory().getHolder() instanceof MassMenu) e.setCancelled(true);
    }

    @EventHandler
    public void onMassClick(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder() instanceof MassMenu menu)) return;
        e.setCancelled(true);
        if (e.getClickedInventory() != menu.inventory || !(e.getWhoClicked() instanceof Player p)) return;
        int slot = e.getSlot();
        if (menu.reels) return;
        if (!menu.choose && (slot == 48 || slot == 50)) {
            getServer().getScheduler().runTask(this, () -> openChooser(p, menu.block, menu.type));
            return;
        }
        if (menu.choose && slot == 22) {
            getServer().getScheduler().runTask(this, () -> openMass(p, menu.block, menu.type));
            return;
        }
        int wanted = menu.choose
                ? (slot >= 11 && slot <= 15 ? slot - 9 : 0)
                : switch (slot) {
                    case 45, 46, 47 -> 1;
                    case 51, 52, 53 -> 64;
                    default -> 0;
                };
        if (wanted == 0) return;
        if (menu.choose) {
            getServer().getScheduler().runTask(this, () -> openReels(p, menu.block, menu.type, wanted));
            return;
        }
        if (wanted == 1) {
            // okno zamykamy w nastepnym ticku i odpalamy animacje
            getServer().getScheduler().runTask(this, () -> {
                p.closeInventory();
                openOne(p, menu.block, menu.type);
            });
            return;
        }
        List<ItemStack> pool = items(editors.get(menu.type).inventory);
        int amount = Math.min(wanted, countKeys(p, menu.type));
        if (pool.isEmpty() || amount == 0) {
            p.sendMessage(pool.isEmpty() ? "Brak nagrod w skrzynce." : "Nie masz kluczy!");
            return;
        }
        // najpierw zabieramy klucze, potem dajemy nagrody
        takeKeys(p, menu.type, amount);

        Map<ItemStack, Integer> won = new LinkedHashMap<>();
        for (int n = 0; n < amount; n++) {
            ItemStack reward = draw(pool);
            won.merge(reward.asOne(), reward.getAmount(), Integer::sum);
            p.getInventory().addItem(reward).values()
                    .forEach(rest -> p.getWorld().dropItemNaturally(p.getLocation(), rest));
        }
        p.sendMessage(Component.text("Otworzono skrzynek: " + amount, NamedTextColor.GOLD));
        won.forEach((item, count) -> {
            ItemMeta meta = item.getItemMeta();
            Component name = meta.hasDisplayName() ? meta.displayName() : Component.translatable(item.getType());
            p.sendMessage(Component.text("- ").append(name).append(Component.text(" x" + count)));
        });
        p.playSound(p.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 1f, 1f);
        menu.inventory.setItem(49, counter(p, menu.type));
    }

    @EventHandler
    public void onClick(PlayerInteractEvent e) {
        Block b = e.getClickedBlock();
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK || e.getHand() != EquipmentSlot.HAND
                || b == null || b.getType() != Material.BARRIER || parts(b).isEmpty()) return;
        e.setCancelled(true);
        Player p = e.getPlayer();
        openMass(p, b, typeOf(b));
    }

    /** Jedna skrzynka z animacja. */
    private void openOne(Player p, Block b, String type) {
        if (b.getType() != Material.BARRIER || parts(b).isEmpty()) return;
        if (countKeys(p, type) == 0) {
            p.sendMessage("Potrzebujesz klucza: " + TYPY.get(type));
            return;
        }
        List<ItemStack> pool = items(editors.get(type).inventory);
        if (pool.isEmpty()) {
            p.sendMessage("Brak nagrod w skrzynce.");
            return;
        }
        if (!busy.add(p.getUniqueId())) return;
        // losujemy z kopii, zeby edycja w trakcie nic nie popsula
        ThreadLocalRandom random = ThreadLocalRandom.current();
        ItemStack reward = draw(pool);

        takeKeys(p, type, 1);
        pending.computeIfAbsent(p.getUniqueId(), id -> new ArrayList<>()).add(reward);

        Location center = b.getLocation().add(0.5, 1.4, 0.5);
        ItemDisplay show = floating(p, center, ItemDisplay.ItemDisplayTransform.GROUND, new ItemStack(Material.AIR));
        p.playSound(center, Sound.BLOCK_CHEST_OPEN, 1f, 1f);

        ItemDisplay found = null;
        for (Display d : parts(b)) {
            if (d instanceof ItemDisplay part && "klapa".equals(
                    d.getPersistentDataContainer().get(partKey, PersistentDataType.STRING))) found = part;
        }
        // prawdziwa gora zostaje dla innych, otwierajacy widzi wlasna kopie
        ItemDisplay real = found;
        if (real != null) p.hideEntity(this, real);

        boolean frytki = type.equals("rzadka");
        List<ItemDisplay> fries = new ArrayList<>();
        List<ItemDisplay> ring = new ArrayList<>();
        ItemDisplay copy = null;
        if (frytki) {
            ItemStack fry = new ItemStack(Material.PAPER);
            ItemMeta meta = fry.getItemMeta();
            meta.setItemModel(new NamespacedKey("skrzynki", "frytka"));
            fry.setItemMeta(meta);
            for (int i = 0; i < 6; i++) {
                fries.add(floating(p, center, ItemDisplay.ItemDisplayTransform.NONE, fry));
                ring.add(floating(p, center, ItemDisplay.ItemDisplayTransform.GROUND,
                        clean(pool.get(random.nextInt(pool.size())))));
            }
        } else if (real != null) {
            copy = floating(p, real.getLocation(), ItemDisplay.ItemDisplayTransform.NONE, real.getItemStack());
            copy.setTransformation(real.getTransformation());
        }
        ItemDisplay lid = copy;

        new BukkitRunnable() {
            int ticks;
            @Override
            public void run() {
                ticks += 4;
                if (!frytki && ticks < 100) animate(p, lid, type, ticks, center);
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
                    p.playSound(center, Sound.UI_BUTTON_CLICK, 0.4f, 1.5f);
                }
                if (ticks == 60) {
                    show.setItemStack(reward);
                    give(p, reward);
                    ring.forEach(d -> {
                        d.remove();
                        previews.remove(d);
                    });
                    ring.clear();
                    p.spawnParticle(Particle.HAPPY_VILLAGER, center.clone().add(0, 1, 0), 30, 0.3, 0.3, 0.3);
                    p.playSound(center, Sound.ENTITY_PLAYER_LEVELUP, 1f, 1f);
                }
                if (ticks >= 100) {
                    show.remove();
                    previews.remove(show);
                    fries.forEach(d -> {
                        d.remove();
                        previews.remove(d);
                    });
                    if (lid != null) {
                        lid.remove();
                        previews.remove(lid);
                    }
                    if (real != null && real.isValid()) p.showEntity(Skrzynki.this, real);
                    p.playSound(center, Sound.BLOCK_CHEST_CLOSE, 1f, 1f);
                    busy.remove(p.getUniqueId());
                    cancel();
                }
            }
        }.runTaskTimer(this, 4L, 4L);
    }
}
