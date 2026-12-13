package dev.bloodmoonplus;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Animals;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitTask;

public final class BlessingManager implements Listener {
   private final BloodMoonPlus plugin;

   private int defaultDurationMinutes = 15;
   private int spawnIntervalSeconds = 12;
   private int maxPerPlayer = 4;
   private int maxTotalSpawned = 40;
   private double blessedMobChanceMultiplier = 2.0;
   private boolean buffsEnabled = true;
   private boolean announceRareDrops = true;
   private final List<EntityType> spawnTypes = new ArrayList<>();
   private final List<DropEntry> lootTable = new ArrayList<>();

   private boolean active = false;
   private long startMs = 0L;
   private long endMs = 0L;
   private long lastSpawnMs = 0L;
   private BossBar bossBar;
   private BukkitTask tickTask;

   private final Set<UUID> spawnedMobs = ConcurrentHashMap.newKeySet();
   private int totalAnimalsKilled = 0;
   private int totalItemsDropped = 0;
   private final Map<String, Integer> itemCounts = new LinkedHashMap<>();
   private final Map<String, Integer> playerDrops = new HashMap<>();

   public record DropEntry(Material material, String displayName, double chance, int min, int max, boolean rare) {
   }

   public BlessingManager(BloodMoonPlus plugin) {
      this.plugin = plugin;
      this.reload();
   }

   public void reload() {
      FileConfiguration cfg = this.plugin.getConfig();
      this.defaultDurationMinutes = Math.max(1, cfg.getInt("blessing.default-duration-minutes", 15));
      this.spawnIntervalSeconds = Math.max(3, cfg.getInt("blessing.spawn-interval-seconds", 12));
      this.maxPerPlayer = Math.max(0, cfg.getInt("blessing.max-per-player", 4));
      this.maxTotalSpawned = Math.max(0, cfg.getInt("blessing.max-total-spawned", 40));
      this.blessedMobChanceMultiplier = Math.max(1.0, cfg.getDouble("blessing.blessed-mob-chance-multiplier", 2.0));
      this.buffsEnabled = cfg.getBoolean("blessing.buffs-enabled", true);
      this.announceRareDrops = cfg.getBoolean("blessing.announce-rare-drops", true);

      this.spawnTypes.clear();
      List<String> types = cfg.getStringList("blessing.animals");
      if (types != null && !types.isEmpty()) {
         for (String name : types) {
            try {
               EntityType et = EntityType.valueOf(name.trim().toUpperCase(Locale.ROOT));
               this.spawnTypes.add(et);
            } catch (IllegalArgumentException ex) {
               this.plugin.getLogger().warning("blessing.animals: unknown entity type " + name);
            }
         }
      }
      if (this.spawnTypes.isEmpty()) {
         for (String def : new String[]{"SHEEP", "COW", "PIG", "CHICKEN", "RABBIT", "FOX", "MOOSHROOM", "GOAT"}) {
            try {
               this.spawnTypes.add(EntityType.valueOf(def));
            } catch (IllegalArgumentException ignored) {
            }
         }
      }

      this.lootTable.clear();
      List<Map<?, ?>> rawLoot = cfg.getMapList("blessing.loot");
      if (rawLoot != null && !rawLoot.isEmpty()) {
         for (Map<?, ?> entry : rawLoot) {
            Object matObj = entry.get("material");
            if (matObj == null) continue;
            Material mat = Material.matchMaterial(matObj.toString().trim());
            if (mat == null || !mat.isItem()) {
               this.plugin.getLogger().warning("blessing.loot: unknown material " + matObj);
               continue;
            }
            String displayName = entry.get("name") != null ? entry.get("name").toString() : formatMaterialName(mat);
            double chance = Util.num(entry, "chance", 0.05);
            int min = Math.max(1, (int)Util.num(entry, "min", 1.0));
            int max = Math.max(min, (int)Util.num(entry, "max", (double)min));
            boolean rare = Boolean.TRUE.equals(entry.get("rare"));
            this.lootTable.add(new DropEntry(mat, displayName, Math.max(0.0, Math.min(1.0, chance)), min, max, rare));
         }
      }
      if (this.lootTable.isEmpty()) {
         this.addDefaultLoot();
      }
   }

   private void addDefaultLoot() {
      addDef("GOLDEN_APPLE", "Золотое яблоко", 0.06, 1, 1, false);
      addDef("ENCHANTED_GOLDEN_APPLE", "Зачарованное золотое яблоко", 0.008, 1, 1, true);
      addDef("TOTEM_OF_UNDYING", "Тотем бессмертия", 0.015, 1, 1, true);
      addDef("DIAMOND", "Алмаз", 0.07, 1, 2, false);
      addDef("EMERALD", "Изумруд", 0.09, 1, 3, false);
      addDef("NETHERITE_SCRAP", "Незеритовый лом", 0.012, 1, 1, true);
      addDef("EXPERIENCE_BOTTLE", "Пузырёк опыта", 0.12, 2, 5, false);
      addDef("GOLDEN_CARROT", "Золотая морковь", 0.12, 2, 4, false);
      addDef("ENDER_PEARL", "Жемчуг Края", 0.07, 1, 2, false);
      addDef("BLAZE_ROD", "Огненный стержень", 0.04, 1, 2, false);
      addDef("BREEZE_ROD", "Стержень вихря", 0.03, 1, 2, false);
      addDef("TRIAL_KEY", "Ключ испытаний", 0.02, 1, 1, true);
      addDef("NAME_TAG", "Бирка", 0.03, 1, 1, false);
      addDef("SLIME_BALL", "Сгусток слизи", 0.06, 1, 3, false);
      addDef("FIREWORK_ROCKET", "Фейерверк", 0.08, 2, 4, false);
   }

   private void addDef(String matName, String displayName, double chance, int min, int max, boolean rare) {
      Material mat = Material.matchMaterial(matName);
      if (mat != null && mat.isItem()) {
         this.lootTable.add(new DropEntry(mat, displayName, chance, min, max, rare));
      }
   }

   private static String formatMaterialName(Material mat) {
      String[] parts = mat.name().toLowerCase(Locale.ROOT).split("_");
      StringBuilder sb = new StringBuilder();
      for (int i = 0; i < parts.length; i++) {
         if (i > 0) sb.append(' ');
         if (!parts[i].isEmpty()) {
            sb.append(Character.toUpperCase(parts[i].charAt(0))).append(parts[i].substring(1));
         }
      }
      return sb.toString();
   }

   public boolean isActive() {
      return this.active;
   }

   public int defaultDurationMinutes() {
      return this.defaultDurationMinutes;
   }

   public long remainingMs() {
      if (!this.active) return 0L;
      return Math.max(0L, this.endMs - System.currentTimeMillis());
   }

   public int totalAnimalsKilled() {
      return this.totalAnimalsKilled;
   }

   public int totalItemsDropped() {
      return this.totalItemsDropped;
   }

   public boolean start(int durationMinutes) {
      if (this.active) {
         return false;
      }
      int dur = Math.max(1, durationMinutes);
      this.active = true;
      this.startMs = System.currentTimeMillis();
      this.endMs = this.startMs + (long)dur * 60000L;
      this.lastSpawnMs = 0L;
      this.spawnedMobs.clear();
      this.totalAnimalsKilled = 0;
      this.totalItemsDropped = 0;
      this.itemCounts.clear();
      this.playerDrops.clear();

      this.bossBar = BossBar.bossBar(
         Util.mini(this.formatBarTitle()),
         1.0F,
         BossBar.Color.YELLOW,
         BossBar.Overlay.PROGRESS
      );

      Title title = Title.title(
         Util.mini("<gold><bold>✦ БЛАГОСЛОВЕНИЕ ЛУНЫ ✦</bold></gold>"),
         Util.mini("<yellow>Охотьтесь на животных за редкими дарами (" + dur + " мин.)</yellow>"),
         Title.Times.times(Duration.ofMillis(500L), Duration.ofSeconds(4L), Duration.ofMillis(1000L))
      );

      Bukkit.broadcast(Util.mini(
         "<gold><bold>✦ Благословение Луны началось!</bold></gold> "
            + "<yellow>На ближайшие <white>" + dur + " мин.</white> мир наполнен сияющими животными. "
            + "Убивайте животных, чтобы выбить золотые яблоки, тотемы, алмазы и другие редкие дары!</yellow>"
      ));

      for (Player p : Bukkit.getOnlinePlayers()) {
         p.showBossBar(this.bossBar);
         p.showTitle(title);
         p.playSound(p.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.9F, 1.1F);
         p.getWorld().spawnParticle(Particle.HAPPY_VILLAGER, p.getLocation().add(0, 1.5, 0), 25, 1.2, 0.8, 1.2, 0.05);
      }

      this.tickTask = Bukkit.getScheduler().runTaskTimer(this.plugin, this::tick, 20L, 20L);
      return true;
   }

   public boolean stop(boolean announceSummary) {
      if (!this.active) {
         return false;
      }
      this.active = false;
      if (this.tickTask != null) {
         this.tickTask.cancel();
         this.tickTask = null;
      }
      if (this.bossBar != null) {
         for (Player p : Bukkit.getOnlinePlayers()) {
            p.hideBossBar(this.bossBar);
         }
         this.bossBar = null;
      }

      this.despawnBlessedMobs();

      if (announceSummary) {
         this.broadcastSummary();
      }
      return true;
   }

   public void shutdown() {
      this.stop(false);
   }

   private void despawnBlessedMobs() {
      Set<UUID> copy = new HashSet<>(this.spawnedMobs);
      this.spawnedMobs.clear();
      for (UUID id : copy) {
         Entity ent = Bukkit.getEntity(id);
         if (ent != null && ent.isValid() && !ent.isDead()) {
            ent.getWorld().spawnParticle(Particle.END_ROD, ent.getLocation().add(0, 0.8, 0), 10, 0.3, 0.3, 0.3, 0.02);
            ent.remove();
         }
      }
   }

   private void tick() {
      if (!this.active) {
         return;
      }
      long now = System.currentTimeMillis();
      if (now >= this.endMs) {
         this.stop(true);
         return;
      }

      long total = Math.max(1L, this.endMs - this.startMs);
      float progress = (float)Math.max(0.0, Math.min(1.0, (double)(this.endMs - now) / (double)total));
      if (this.bossBar != null) {
         this.bossBar.progress(progress);
         this.bossBar.name(Util.mini(this.formatBarTitle()));
      }

      if (this.buffsEnabled) {
         for (Player p : Bukkit.getOnlinePlayers()) {
            if (p.getGameMode() == GameMode.SURVIVAL || p.getGameMode() == GameMode.ADVENTURE) {
               p.addPotionEffect(new PotionEffect(PotionEffectType.LUCK, 60, 0, true, false, true));
            }
         }
      }

      if (now - this.lastSpawnMs >= (long)this.spawnIntervalSeconds * 1000L) {
         this.lastSpawnMs = now;
         this.spawnBlessedAnimals();
      }
   }

   private void spawnBlessedAnimals() {
      if (this.maxPerPlayer <= 0 || this.maxTotalSpawned <= 0 || this.spawnTypes.isEmpty()) {
         return;
      }
      // Prune dead/removed tracked mobs
      this.spawnedMobs.removeIf(id -> {
         Entity ent = Bukkit.getEntity(id);
         return ent == null || !ent.isValid() || ent.isDead();
      });
      if (this.spawnedMobs.size() >= this.maxTotalSpawned) {
         return;
      }

      ThreadLocalRandom rnd = ThreadLocalRandom.current();
      for (Player p : Bukkit.getOnlinePlayers()) {
         if (this.spawnedMobs.size() >= this.maxTotalSpawned) {
            break;
         }
         if (p.getGameMode() != GameMode.SURVIVAL && p.getGameMode() != GameMode.ADVENTURE) {
            continue;
         }
         World w = p.getWorld();
         if (w.getEnvironment() != World.Environment.NORMAL) {
            continue;
         }
         int nearby = 0;
         for (Entity ent : p.getNearbyEntities(36.0, 20.0, 36.0)) {
            if (ent.getPersistentDataContainer().has(Keys.BLESSED_MOB, PersistentDataType.BYTE)) {
               nearby++;
            }
         }
         if (nearby >= this.maxPerPlayer) {
            continue;
         }

         Location spot = this.findSafeSpot(p.getLocation(), 10.0, 24.0);
         if (spot == null) {
            continue;
         }
         EntityType type = this.spawnTypes.get(rnd.nextInt(this.spawnTypes.size()));
         Entity spawned = w.spawnEntity(spot, type);
         if (spawned instanceof LivingEntity le) {
            le.getPersistentDataContainer().set(Keys.BLESSED_MOB, PersistentDataType.BYTE, (byte)1);
            le.setGlowing(true);
            le.customName(Util.mini("<gold>✦ Благословенное животное</gold>"));
            le.setCustomNameVisible(false);
            le.setRemoveWhenFarAway(true);
            w.spawnParticle(Particle.HAPPY_VILLAGER, spot.clone().add(0, 0.8, 0), 12, 0.4, 0.4, 0.4, 0.05);
            this.spawnedMobs.add(le.getUniqueId());
         }
      }
   }

   private Location findSafeSpot(Location center, double minR, double maxR) {
      World w = center.getWorld();
      if (w == null) return null;
      ThreadLocalRandom rnd = ThreadLocalRandom.current();
      for (int attempt = 0; attempt < 12; attempt++) {
         double angle = rnd.nextDouble() * Math.PI * 2.0;
         double dist = minR + rnd.nextDouble() * (maxR - minR);
         int x = (int)Math.floor(center.getX() + Math.cos(angle) * dist);
         int z = (int)Math.floor(center.getZ() + Math.sin(angle) * dist);
         if (!w.isChunkLoaded(x >> 4, z >> 4)) {
            continue;
         }
         int y = w.getHighestBlockYAt(x, z);
         Block ground = w.getBlockAt(x, y, z);
         Block above1 = w.getBlockAt(x, y + 1, z);
         Block above2 = w.getBlockAt(x, y + 2, z);
         if (ground.getType().isSolid() && !ground.isLiquid() && above1.isPassable() && !above1.isLiquid() && above2.isPassable()) {
            return new Location(w, x + 0.5, y + 1.0, z + 0.5);
         }
      }
      return null;
   }

   @EventHandler(priority = EventPriority.MONITOR)
   public void onJoin(PlayerJoinEvent e) {
      if (this.active && this.bossBar != null) {
         e.getPlayer().showBossBar(this.bossBar);
      }
   }

   @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
   public void onEntityDeath(EntityDeathEvent e) {
      if (!this.active) {
         return;
      }
      LivingEntity ent = e.getEntity();
      boolean isBlessed = ent.getPersistentDataContainer().has(Keys.BLESSED_MOB, PersistentDataType.BYTE);
      if (isBlessed) {
         this.spawnedMobs.remove(ent.getUniqueId());
      }
      if (!isBlessed && !(ent instanceof Animals)) {
         return;
      }
      Player killer = ent.getKiller();
      if (killer == null) {
         return;
      }

      this.totalAnimalsKilled++;
      double mult = isBlessed ? this.blessedMobChanceMultiplier : 1.0;
      ThreadLocalRandom rnd = ThreadLocalRandom.current();
      Location loc = ent.getLocation();
      World w = loc.getWorld();

      boolean droppedAny = false;
      for (DropEntry entry : this.lootTable) {
         double chance = Math.min(1.0, entry.chance() * mult);
         if (rnd.nextDouble() < chance) {
            int qty = entry.min() == entry.max() ? entry.min() : rnd.nextInt(entry.min(), entry.max() + 1);
            e.getDrops().add(new ItemStack(entry.material(), qty));
            this.totalItemsDropped += qty;
            this.itemCounts.merge(entry.displayName(), qty, Integer::sum);
            this.playerDrops.merge(killer.getName(), qty, Integer::sum);
            droppedAny = true;

            if (entry.rare()) {
               if (w != null) {
                  w.spawnParticle(Particle.TOTEM_OF_UNDYING, loc.clone().add(0, 0.8, 0), 35, 0.4, 0.5, 0.4, 0.15);
                  w.playSound(loc, Sound.ENTITY_PLAYER_LEVELUP, 1.0F, 1.25F);
               }
               if (this.announceRareDrops) {
                  Bukkit.broadcast(Util.mini(
                     "<gold>✦</gold> <white><bold>" + killer.getName() + "</bold></white> "
                        + "<yellow>получил редкий дар Благословения:</yellow> "
                        + "<gold><bold>" + entry.displayName() + (qty > 1 ? " x" + qty : "") + "</bold></gold>!"
                  ));
               }
            }
         }
      }

      if (droppedAny && w != null) {
         w.spawnParticle(Particle.HAPPY_VILLAGER, loc.clone().add(0, 0.6, 0), 15, 0.4, 0.4, 0.4, 0.05);
         killer.playSound(loc, Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.8F, 1.4F);
      }
   }

   private String formatBarTitle() {
      long sec = this.remainingMs() / 1000L;
      long m = sec / 60L;
      long s = sec % 60L;
      return String.format(
         "<gold><bold>✦ Благословение Луны</bold></gold> <gray>|</gray> <yellow>%02d:%02d</yellow> <gray>|</gray> <green>Даров: %d</green>",
         m, s, this.totalItemsDropped
      );
   }

   private void broadcastSummary() {
      Bukkit.broadcast(Util.mini("<gold><bold>========================================</bold></gold>"));
      Bukkit.broadcast(Util.mini("<gold><bold>✦ Благословение Луны завершено! ✦</bold></gold>"));
      Bukkit.broadcast(Util.mini(
         "<yellow>Повержено животных:</yellow> <white><bold>" + this.totalAnimalsKilled + "</bold></white> "
            + "<gray>|</gray> <yellow>Всего добыто даров:</yellow> <green><bold>" + this.totalItemsDropped + "</bold></green>"
      ));

      if (this.itemCounts.isEmpty()) {
         Bukkit.broadcast(Util.mini("<gray>Бонусные предметы в этот раз не выпадали.</gray>"));
      } else {
         List<Map.Entry<String, Integer>> sortedItems = new ArrayList<>(this.itemCounts.entrySet());
         sortedItems.sort(Map.Entry.<String, Integer>comparingByValue(Comparator.reverseOrder())
            .thenComparing(Map.Entry::getKey));

         StringBuilder sb = new StringBuilder("<yellow>Собранный лут:</yellow> ");
         for (int i = 0; i < sortedItems.size(); i++) {
            Map.Entry<String, Integer> en = sortedItems.get(i);
            if (i > 0) sb.append("<gray>, </gray>");
            sb.append("<white>").append(en.getKey()).append("</white> <gold>x").append(en.getValue()).append("</gold>");
         }
         Bukkit.broadcast(Util.mini(sb.toString()));

         List<Map.Entry<String, Integer>> topPlayers = new ArrayList<>(this.playerDrops.entrySet());
         topPlayers.sort(Map.Entry.<String, Integer>comparingByValue(Comparator.reverseOrder())
            .thenComparing(Map.Entry::getKey));
         int limit = Math.min(5, topPlayers.size());
         if (limit > 0) {
            StringBuilder pb = new StringBuilder("<yellow>Самые удачливые игроки:</yellow> ");
            for (int i = 0; i < limit; i++) {
               Map.Entry<String, Integer> en = topPlayers.get(i);
               if (i > 0) pb.append("<gray> | </gray>");
               pb.append("<gold>#").append(i + 1).append("</gold> <white>").append(en.getKey())
                  .append("</white> <green>(").append(en.getValue()).append(")</green>");
            }
            Bukkit.broadcast(Util.mini(pb.toString()));
         }
      }
      Bukkit.broadcast(Util.mini("<gold><bold>========================================</bold></gold>"));

      for (Player p : Bukkit.getOnlinePlayers()) {
         p.playSound(p.getLocation(), Sound.BLOCK_BEACON_DEACTIVATE, 0.8F, 1.2F);
      }
   }
}
