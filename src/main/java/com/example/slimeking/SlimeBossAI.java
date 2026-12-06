package com.example.slimeking;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarFlag;
import org.bukkit.boss.BarStyle;
import org.bukkit.boss.BossBar;
import org.bukkit.entity.AbstractArrow;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Fireball;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.MagmaCube;
import org.bukkit.entity.Player;
import org.bukkit.entity.Slime;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityDamageEvent.DamageCause;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.Plugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.Vector;

public final class SlimeBossAI extends BukkitRunnable implements Listener {
   private static final String BOSS_NAME = ChatColor.GREEN + "史莱姆王";
   private static final String GUARD_NAME = ChatColor.RED + "岩浆护卫";
   private static final double BOSS_MAX_HEALTH = 2000.0;
   private static final double BOSS_ATTACK_DAMAGE = 25.0;
   private static final double SEARCH_RANGE = 60.0;
   private static final double CONTACT_RANGE = 6.0;
   private static final double IMPACT_RANGE = 9.0;
   private static final long DASH_COMBO_COOLDOWN_TICKS = 280L;
   private static final long SLIME_CAGE_COOLDOWN_TICKS = 240L;
   private static final long CONTACT_DAMAGE_COOLDOWN_TICKS = 10L;
   private static final Map<UUID, SlimeBossAI> ACTIVE_BOSSES = new ConcurrentHashMap<>();

   private final Plugin plugin;
   private final Slime boss;
   private final UUID bossId;
   private final BossBar bossBar;
   private final Map<UUID, Long> lastContactDamageTicks = new HashMap<>();
   private final Map<UUID, SlimeBossAI.MagmaGuardBrain> magmaGuardBrains = new HashMap<>();

   private ArmorStand crown;
   private SlimeBossAI.DashCombo activeCombo;
   private boolean phaseTwoTriggered;
   private boolean cleaned;
   private long currentTick;
   private long nextDashComboTick;
   private long nextSlimeCageTick;

   public SlimeBossAI(Plugin plugin, Slime boss) {
      this.plugin = plugin;
      this.boss = boss;
      this.bossId = boss == null ? null : boss.getUniqueId();
      this.bossBar = Bukkit.createBossBar(BOSS_NAME, BarColor.GREEN, BarStyle.SEGMENTED_20, new BarFlag[0]);
      if (plugin != null && plugin.isEnabled() && isUsable(boss) && this.bossId != null) {
         this.crown = this.createCrown(boss.getLocation());
         Bukkit.getPluginManager().registerEvents(this, plugin);
         ACTIVE_BOSSES.put(this.bossId, this);
      } else {
         this.cleaned = true;
         this.bossBar.removeAll();
      }
   }

   public static Slime spawnSlimeKing(Location spawnLoc, Plugin plugin) {
      if (plugin == null || !plugin.isEnabled() || spawnLoc == null || spawnLoc.getWorld() == null) {
         return null;
      }

      Slime slime;
      try {
         slime = spawnLoc.getWorld().spawn(spawnLoc.clone(), Slime.class);
      } catch (RuntimeException exception) {
         plugin.getLogger().warning("生成史莱姆王失败: " + exception.getMessage());
         return null;
      }

      if (!isUsable(slime)) {
         return null;
      }

      slime.setSize(10);
      AttributeInstance maxHealth = slime.getAttribute(Attribute.MAX_HEALTH);
      if (maxHealth != null) {
         maxHealth.setBaseValue(BOSS_MAX_HEALTH);
      }

      slime.setHealth(Math.min(BOSS_MAX_HEALTH, slime.getMaxHealth()));
      slime.setCustomName(BOSS_NAME);
      slime.setCustomNameVisible(true);
      slime.setPersistent(true);
      slime.setRemoveWhenFarAway(false);
      AttributeInstance attackDamage = slime.getAttribute(Attribute.ATTACK_DAMAGE);
      if (attackDamage != null) {
         attackDamage.setBaseValue(BOSS_ATTACK_DAMAGE);
      }

      SlimeBossAI ai = new SlimeBossAI(plugin, slime);
      if (ai.cleaned) {
         if (isUsable(slime)) {
            slime.remove();
         }

         return null;
      }

      try {
         ai.runTaskTimer(plugin, 0L, 2L);
         return slime;
      } catch (RuntimeException exception) {
         ai.clean();
         if (isUsable(slime)) {
            slime.remove();
         }

         plugin.getLogger().warning("启动史莱姆王 AI 失败: " + exception.getMessage());
         return null;
      }
   }

   public static void shutdownAll(Plugin plugin) {
      for (SlimeBossAI ai : new ArrayList<>(ACTIVE_BOSSES.values())) {
         if (ai != null && (plugin == null || ai.plugin == plugin)) {
            ai.cancel();
         }
      }
   }

   public void run() {
      if (this.cleaned || !isUsable(this.boss) || this.bossId == null || !this.bossId.equals(this.boss.getUniqueId())) {
         this.cancel();
         return;
      }

      this.currentTick += 2L;
      this.updateCrown();
      this.updateBossBar();
      this.updateCombatTargetAndContactDamage();
      this.updatePhaseTwo();

      Location bossLocation = this.boss.getLocation();
      List<Player> nearbyPlayers = this.getPlayersInRange(bossLocation, SEARCH_RANGE);
      if (nearbyPlayers.isEmpty()) {
         return;
      }

      if (this.activeCombo == null && this.currentTick >= this.nextDashComboTick) {
         Player target = this.findNearestPlayer(nearbyPlayers, bossLocation);
         SlimeBossAI.DashCombo combo = new SlimeBossAI.DashCombo(target);
         this.nextDashComboTick = this.currentTick + DASH_COMBO_COOLDOWN_TICKS;
         if (combo.isReady()) {
            this.activeCombo = combo;
            combo.runTaskTimer(this.plugin, 0L, 1L);
         } else {
            combo.abort();
         }
      }

      if (this.currentTick >= this.nextSlimeCageTick) {
         this.nextSlimeCageTick = this.currentTick + SLIME_CAGE_COOLDOWN_TICKS;
         this.castSlimeCage(nearbyPlayers);
      }
   }

   private void updateCrown() {
      if (!isUsable(this.crown)) {
         this.crown = null;
      } else {
         this.crown.teleport(this.boss.getLocation().clone().add(0.0, 3.2, 0.0));
      }
   }

   private void updateBossBar() {
      double maximumHealth = Math.max(1.0, this.boss.getMaxHealth());
      this.bossBar.setTitle(BOSS_NAME);
      this.bossBar.setProgress(Math.max(0.0, Math.min(1.0, this.boss.getHealth() / maximumHealth)));
      List<Player> nearbyPlayers = this.getPlayersInRange(this.boss.getLocation(), SEARCH_RANGE);

      for (Player displayedPlayer : new ArrayList<>(this.bossBar.getPlayers())) {
         if (!nearbyPlayers.contains(displayedPlayer)) {
            this.bossBar.removePlayer(displayedPlayer);
         }
      }

      for (Player player : nearbyPlayers) {
         if (!this.bossBar.getPlayers().contains(player)) {
            this.bossBar.addPlayer(player);
         }
      }
   }

   private void updateCombatTargetAndContactDamage() {
      Location bossLocation = this.boss.getLocation();
      List<Player> nearbyPlayers = this.getPlayersInRange(bossLocation, SEARCH_RANGE);
      this.boss.setTarget(this.findNearestPlayer(nearbyPlayers, bossLocation));

      double contactSquared = CONTACT_RANGE * CONTACT_RANGE;
      for (Player player : nearbyPlayers) {
         if (player.getLocation().distanceSquared(bossLocation) > contactSquared) {
            continue;
         }

         long lastDamageTick = this.lastContactDamageTicks.getOrDefault(player.getUniqueId(), Long.MIN_VALUE);
         if (this.currentTick - lastDamageTick < CONTACT_DAMAGE_COOLDOWN_TICKS) {
            continue;
         }

         this.lastContactDamageTicks.put(player.getUniqueId(), this.currentTick);
         player.damage(BOSS_ATTACK_DAMAGE, this.boss);
         if (isUsablePlayer(player)) {
            this.knockBackPlayer(player, bossLocation, 1.25, 0.38);
         }
      }

      this.lastContactDamageTicks.entrySet().removeIf(entry -> this.currentTick - entry.getValue() > 200L);
   }

   private void updatePhaseTwo() {
      double maximumHealth = Math.max(1.0, this.boss.getMaxHealth());
      if (this.boss.getHealth() > maximumHealth * 2.0 / 3.0) {
         return;
      }

      if (this.currentTick % 20L == 0L) {
         this.boss.setHealth(Math.min(maximumHealth, this.boss.getHealth() + 5.0));
      }

      if (!this.phaseTwoTriggered) {
         this.phaseTwoTriggered = true;
         this.spawnMagmaGuards();
      }
   }

   private void castSlimeCage(List<Player> nearbyPlayers) {
      List<Player> targets = new ArrayList<>(nearbyPlayers);
      Collections.shuffle(targets);

      int applied = 0;
      for (Player target : targets) {
         if (applied >= 3) {
            break;
         }

         if (!isUsablePlayer(target)) {
            continue;
         }

         target.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 80, 1, true, true, true));
         applied++;
      }
   }

   private void spawnMagmaGuards() {
      if (!isUsable(this.boss)) {
         return;
      }

      World world = this.boss.getWorld();
      Location center = this.boss.getLocation();
      if (world == null || center == null) {
         return;
      }

      for (int index = 0; index < 2; index++) {
         double angle = Math.toRadians(35.0 + 180.0 * index);
         Location location = center.clone().add(Math.cos(angle) * 4.0, 0.25, Math.sin(angle) * 4.0);
         MagmaCube guard;
         try {
            guard = world.spawn(location, MagmaCube.class);
         } catch (RuntimeException exception) {
            continue;
         }

         if (!isUsable(guard)) {
            continue;
         }

         guard.setSize(4);
         guard.setCustomName(GUARD_NAME);
         guard.setCustomNameVisible(true);
         guard.setPersistent(false);
         guard.setRemoveWhenFarAway(false);
         AttributeInstance attackDamage = guard.getAttribute(Attribute.ATTACK_DAMAGE);
         if (attackDamage != null) {
            attackDamage.setBaseValue(12.0);
         }

         SlimeBossAI.MagmaGuardBrain brain = new SlimeBossAI.MagmaGuardBrain(guard);
         this.magmaGuardBrains.put(guard.getUniqueId(), brain);
         brain.runTaskTimer(this.plugin, 0L, 2L);
      }
   }

   private ArmorStand createCrown(Location location) {
      ArmorStand armorStand = this.createArmorStand(location, false);
      if (!isUsable(armorStand)) {
         return null;
      }

      EntityEquipment equipment = armorStand.getEquipment();
      if (equipment != null) {
         equipment.setHelmet(new ItemStack(Material.PACKED_ICE));
      }

      return armorStand;
   }

   private ArmorStand createMarkerArmorStand(Location location) {
      return this.createArmorStand(location, true);
   }

   private ArmorStand createArmorStand(Location location, boolean marker) {
      if (location == null || location.getWorld() == null) {
         return null;
      }

      ArmorStand armorStand;
      try {
         armorStand = location.getWorld().spawn(location.clone(), ArmorStand.class);
      } catch (RuntimeException exception) {
         return null;
      }

      if (!isUsable(armorStand)) {
         return null;
      }

      armorStand.setMarker(marker);
      armorStand.setVisible(false);
      armorStand.setBasePlate(false);
      armorStand.setArms(false);
      armorStand.setGravity(false);
      armorStand.setInvulnerable(true);
      armorStand.setPersistent(false);
      armorStand.setCollidable(false);
      armorStand.setSilent(true);
      return armorStand;
   }

   private void doGroundImpact() {
      if (!isUsable(this.boss)) {
         return;
      }

      Location center = this.boss.getLocation();
      World world = center.getWorld();
      if (world == null) {
         return;
      }

      for (int index = 0; index < 96; index++) {
         double angle = Math.toRadians(index * 13.75);
         double radius = 1.0 + index % 12 * 0.65;
         Location particleLocation = center.clone().add(Math.cos(angle) * radius, 0.25 + index % 3 * 0.08, Math.sin(angle) * radius);
         world.spawnParticle(Particle.BLOCK, particleLocation, 6, 0.18, 0.1, 0.18, 0.02, Material.DIRT.createBlockData());
      }

      double impactSquared = IMPACT_RANGE * IMPACT_RANGE;
      for (Player player : this.getPlayersInRange(center, IMPACT_RANGE)) {
         if (player.getLocation().distanceSquared(center) > impactSquared) {
            continue;
         }

         player.damage(35.0, this.boss);
         if (isUsablePlayer(player)) {
            this.knockBackPlayer(player, center, 1.65, 0.55);
         }
      }
   }

   private void knockBackPlayer(Player player, Location source, double horizontalPower, double verticalPower) {
      if (!isUsablePlayer(player) || source == null || source.getWorld() == null) {
         return;
      }

      Location playerLocation = player.getLocation();
      if (!source.getWorld().equals(playerLocation.getWorld())) {
         return;
      }

      Vector vector = playerLocation.toVector().subtract(source.toVector());
      vector.setY(0.0);
      if (vector.lengthSquared() < 1.0E-4) {
         vector = new Vector(0.0, 0.0, 1.0);
      } else {
         vector.normalize();
      }

      vector.multiply(horizontalPower);
      vector.setY(verticalPower);
      player.setVelocity(vector);
   }

   private Player findNearestPlayer(List<Player> players, Location origin) {
      if (players == null || players.isEmpty() || origin == null || origin.getWorld() == null) {
         return null;
      }

      Player nearest = null;
      double nearestDistance = Double.MAX_VALUE;
      for (Player player : players) {
         Location location = player.getLocation();
         if (!origin.getWorld().equals(location.getWorld())) {
            continue;
         }

         double distance = origin.distanceSquared(location);
         if (distance < nearestDistance) {
            nearestDistance = distance;
            nearest = player;
         }
      }

      return nearest;
   }

   private List<Player> getPlayersInRange(Location origin, double range) {
      List<Player> players = new ArrayList<>();
      if (origin == null || origin.getWorld() == null || range <= 0.0) {
         return players;
      }

      double rangeSquared = range * range;
      for (Player player : Bukkit.getOnlinePlayers()) {
         if (!isUsablePlayer(player)) {
            continue;
         }

         Location playerLocation = player.getLocation();
         if (origin.getWorld().equals(playerLocation.getWorld()) && origin.distanceSquared(playerLocation) <= rangeSquared) {
            players.add(player);
         }
      }

      return players;
   }

   @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
   public void onBossDamage(EntityDamageEvent event) {
      if (event != null && this.isBoss(event.getEntity()) && event.getCause() == DamageCause.FALL) {
         event.setCancelled(true);
      }
   }

   @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
   public void onBossDamagedByEntity(EntityDamageByEntityEvent event) {
      if (event == null || !this.isBoss(event.getEntity())) {
         return;
      }

      Entity damager = event.getDamager();
      if (damager instanceof AbstractArrow) {
         event.setCancelled(true);
         return;
      }

      if (damager instanceof LivingEntity attacker) {
         EntityEquipment equipment = attacker.getEquipment();
         ItemStack mainHand = equipment == null ? null : equipment.getItemInMainHand();
         if (mainHand != null && mainHand.getType() == Material.MACE) {
            event.setCancelled(true);
         }
      }
   }

   @EventHandler(priority = EventPriority.HIGHEST)
   public void onBossDeath(EntityDeathEvent event) {
      if (event == null || !this.isBoss(event.getEntity())) {
         return;
      }

      event.getDrops().clear();
      event.setDroppedExp(150);
      ItemStack slimeStar = new ItemStack(Material.NETHER_STAR);
      ItemMeta itemMeta = slimeStar.getItemMeta();
      if (itemMeta != null) {
         itemMeta.setDisplayName(ChatColor.GREEN + "史莱姆之星");
         slimeStar.setItemMeta(itemMeta);
      }

      event.getDrops().add(slimeStar);
      event.getDrops().add(new ItemStack(Material.SLIME_BALL, 24));
      event.getDrops().add(new ItemStack(Material.MAGMA_CREAM, 8));
      this.cancel();
      this.clean();
   }

   @Override
   public synchronized void cancel() {
      this.clean();

      try {
         if (!this.isCancelled()) {
            super.cancel();
         }
      } catch (IllegalStateException ignored) {
      }
   }

   public synchronized void clean() {
      if (this.cleaned) {
         return;
      }

      this.cleaned = true;
      if (this.activeCombo != null) {
         this.activeCombo.abort();
         this.activeCombo = null;
      }

      for (SlimeBossAI.MagmaGuardBrain brain : new ArrayList<>(this.magmaGuardBrains.values())) {
         if (brain != null) {
            brain.stopAndRemoveGuard();
         }
      }

      this.magmaGuardBrains.clear();
      this.lastContactDamageTicks.clear();
      if (isUsable(this.crown)) {
         this.crown.remove();
      }

      this.crown = null;
      this.bossBar.removeAll();
      HandlerList.unregisterAll(this);
      if (this.bossId != null) {
         ACTIVE_BOSSES.remove(this.bossId, this);
      }
   }

   private boolean isBoss(Entity entity) {
      return entity != null && this.bossId != null && this.bossId.equals(entity.getUniqueId());
   }

   private static boolean isUsable(Entity entity) {
      return entity != null && entity.isValid() && !entity.isDead();
   }

   private static boolean isUsablePlayer(Player player) {
      return isUsable(player) && player.isOnline() && player.getGameMode() != GameMode.SPECTATOR;
   }

   private enum ComboStage {
      JUMP_BACK,
      DASH,
      FALL;
   }

   private final class DashCombo extends BukkitRunnable {
      private final UUID targetId;
      private ArmorStand marker;
      private SlimeBossAI.ComboStage stage = SlimeBossAI.ComboStage.JUMP_BACK;
      private int stageTicks;
      private int totalTicks;
      private boolean finished;

      private DashCombo(Player target) {
         this.targetId = target == null ? null : target.getUniqueId();
         this.marker = isUsablePlayer(target) ? createMarkerArmorStand(target.getLocation().clone()) : null;
      }

      private boolean isReady() {
         return this.targetId != null && isUsable(this.marker);
      }

      @Override
      public void run() {
         Player target = this.targetId == null ? null : Bukkit.getPlayer(this.targetId);
         if (this.finished
            || SlimeBossAI.this.cleaned
            || !isUsable(SlimeBossAI.this.boss)
            || !isUsable(this.marker)
            || !isUsablePlayer(target)
            || this.totalTicks > 200) {
            this.abort();
            return;
         }

         this.totalTicks++;
         switch (this.stage) {
            case JUMP_BACK:
               this.jumpBack();
               break;
            case DASH:
               this.dashToMarker();
               break;
            case FALL:
               this.fallOntoMarker();
               break;
            default:
               this.abort();
         }
      }

      private void jumpBack() {
         this.stageTicks++;
         if (this.stageTicks == 1) {
            Vector vector = SlimeBossAI.this.boss.getLocation().toVector().subtract(this.marker.getLocation().toVector());
            vector.setY(0.0);
            if (vector.lengthSquared() < 1.0E-4) {
               vector = SlimeBossAI.this.boss.getLocation().getDirection().multiply(-1.0);
               vector.setY(0.0);
            }

            if (vector.lengthSquared() < 1.0E-4) {
               vector = new Vector(0.0, 0.0, 1.0);
            } else {
               vector.normalize();
            }

            vector.multiply(0.95);
            vector.setY(0.72);
            SlimeBossAI.this.boss.setVelocity(vector);
         }

         if (this.stageTicks >= 10) {
            this.stage = SlimeBossAI.ComboStage.DASH;
            this.stageTicks = 0;
         }
      }

      private void dashToMarker() {
         this.stageTicks++;
         Location bossLocation = SlimeBossAI.this.boss.getLocation();
         Location markerLocation = this.marker.getLocation();
         if (bossLocation.getWorld() == null || !bossLocation.getWorld().equals(markerLocation.getWorld())) {
            this.abort();
            return;
         }

         Vector vector = markerLocation.toVector().subtract(bossLocation.toVector());
         vector.setY(0.0);
         if (vector.lengthSquared() > 4.0 && this.stageTicks <= 34) {
            vector.normalize().multiply(2.15);
            vector.setY(0.0);
            SlimeBossAI.this.boss.setVelocity(vector);
            return;
         }

         Location dropLocation = markerLocation.clone().add(0.0, 7.0, 0.0);
         if (!SlimeBossAI.this.boss.teleport(dropLocation)) {
            this.abort();
            return;
         }

         SlimeBossAI.this.boss.setFallDistance(0.0F);
         SlimeBossAI.this.boss.setVelocity(new Vector(0.0, -1.35, 0.0));
         this.stage = SlimeBossAI.ComboStage.FALL;
         this.stageTicks = 0;
      }

      private void fallOntoMarker() {
         this.stageTicks++;
         SlimeBossAI.this.boss.setVelocity(new Vector(0.0, -1.35, 0.0));
         if (this.stageTicks >= 2 && SlimeBossAI.this.boss.isOnGround()) {
            doGroundImpact();
            this.abort();
            return;
         }

         if (this.stageTicks > 100) {
            this.abort();
         }
      }

      private void abort() {
         if (this.finished) {
            return;
         }

         this.finished = true;
         if (isUsable(this.marker)) {
            this.marker.remove();
         }

         this.marker = null;
         if (SlimeBossAI.this.activeCombo == this) {
            SlimeBossAI.this.activeCombo = null;
         }

         try {
            if (!this.isCancelled()) {
               super.cancel();
            }
         } catch (IllegalStateException ignored) {
         }
      }
   }

   private final class MagmaGuardBrain extends BukkitRunnable {
      private final MagmaCube guard;
      private final UUID guardId;
      private boolean stopped;
      private long guardTicks;

      private MagmaGuardBrain(MagmaCube guard) {
         this.guard = guard;
         this.guardId = guard == null ? null : guard.getUniqueId();
      }

      @Override
      public void run() {
         if (this.stopped
            || SlimeBossAI.this.cleaned
            || !isUsable(SlimeBossAI.this.boss)
            || !isUsable(this.guard)) {
            this.stopAndRemoveGuard();
            return;
         }

         this.guardTicks += 2L;
         Player target = SlimeBossAI.this.findNearestPlayer(
            SlimeBossAI.this.getPlayersInRange(this.guard.getLocation(), SEARCH_RANGE), this.guard.getLocation());
         this.guard.setTarget(target);
         if (isUsablePlayer(target) && this.guardTicks % 80L == 0L) {
            this.launchFireball(target);
         }
      }

      private void launchFireball(Player target) {
         if (!isUsable(this.guard) || !isUsablePlayer(target)) {
            return;
         }

         Location guardEye = this.guard.getEyeLocation();
         Location targetEye = target.getEyeLocation();
         if (guardEye.getWorld() == null || !guardEye.getWorld().equals(targetEye.getWorld())) {
            return;
         }

         Vector direction = targetEye.toVector().subtract(guardEye.toVector());
         if (direction.lengthSquared() < 1.0E-4) {
            return;
         }

         Fireball fireball;
         try {
            fireball = this.guard.launchProjectile(Fireball.class);
         } catch (RuntimeException exception) {
            return;
         }

         if (isUsable(fireball)) {
            fireball.setYield(0.0F);
            fireball.setIsIncendiary(false);
            fireball.setVelocity(direction.normalize().multiply(1.15));
         }
      }

      private void stopAndRemoveGuard() {
         if (this.stopped) {
            return;
         }

         this.stopped = true;
         if (this.guardId != null) {
            SlimeBossAI.this.magmaGuardBrains.remove(this.guardId, this);
         }

         if (isUsable(this.guard)) {
            this.guard.remove();
         }

         try {
            if (!this.isCancelled()) {
               super.cancel();
            }
         } catch (IllegalStateException ignored) {
         }
      }
   }
}