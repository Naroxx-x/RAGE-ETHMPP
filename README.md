# RageSMP

A Rage-based PvP progression plugin for Paper 1.21.1.

## Rage
- New players start at Rage 3 (`starting-rage`), and Rage can never go below 1 (`min-rage`).
- Death: -1 Rage (nothing is lost at Rage 1)
- Maximum: 5
- However a player dies (another player, fall damage, mobs, lava...), the Rage they lose
  drops as a **Rage Shard** where they died. Killers do not gain Rage directly: whoever picks
  the shard up and **right-clicks it** gets the Rage. At Rage 1 nothing drops.
- **Craft** (shows in the recipe book): diamond blocks in the 4 corners, netherite ingots on the
  4 sides (a cross), an enchanted golden apple in the middle = 1 Rage Shard. The whole craft can be
  changed in `config.yml` (`craft.shape` / `craft.ingredients`) without recompiling; the Rage the shard
  is worth is `craft-shard-rage-amount`.
- A Rage Shard can't be used while you're at max Rage: it stays in your inventory.
- `/rage withdraw <amount>` converts your own Rage into physical shards
  (never below Rage 1).
- Every Rage gain or loss is shown in **bold purple in chat** (in addition to
  the action bar).

## Passives per level
Every level keeps the passives of the levels below it.
- **Rage 1**: nothing.
- **Rage 2**: Speed I.
- **Rage 3**: +1 heart.
- **Rage 4**: your hits knock enemies back 15% harder.
- **Rage 5**: +2 more hearts (3 extra hearts in total, `extra-hearts`), and your diamond armor becomes netherite (see below).

## Ultimate (Rage 5)
1. Land **10 sword hits in a row without missing a swing**. **READY** appears in
   bold purple in chat. Your progress shows in the action bar (`ULTIMATE 4/10`).
2. **Sneak + right-click with a sword** to activate it.
3. For **10 seconds**, your sword hits **break shields** and you gain **Resistance I**.
   Purple particles surround you so your opponent can see it is active.

Dropping below Rage 5 (for example by dying) forfeits a READY Ultimate.
The hit count, duration, Resistance level and more are configurable in `config.yml`.

Blood Combo (crits after consecutive hits) still exists but is turned off by default:
set `blood-combo-enabled: true` to bring it back, and `ultimate-crits: true` to make
the Ultimate crit as well.

Commands:
- `/rage`
- `/rage <player>`
- `/rage withdraw <amount>`
- `/setrage <player> <1-5>` (admin)

## Build
Compiling requires downloading the `paper-api` dependency from
`repo.papermc.io`, so an internet connection is required.

```
./gradlew build
```

The compiled plugin will be at `build/libs/RageSMP-1.0.0.jar`.

## Invisible killers

If the killer is invisible, their name is replaced in the death message (`hide-invisible-killer`, `invisible-kill-message` in config.yml).

## Rage 5 armor upgrade

At Rage 5, the diamond armor you wear becomes netherite armor, with all its enchantments, trim and name.
It turns back into diamond if you drop it, store it in a chest, die, or go down to Rage 4.
Real netherite armor is never touched. Disable with `armor-upgrade-enabled: false`.

## Rage Crown (Rage 6 and 7)

With the **Rage Crown** from the RageWeapons plugin worn on your head, Rage can go up to 7.
At Rage 5, each kill gives +1 Rage (6, then 7). Rage 6 = Strength I, Rage 7 = Strength II, on top of
every Rage 5 passive. Rage Shards cannot be used above Rage 5. Taking the crown off or dropping it
sends you back to Rage 5. Dying at Rage 6 or 7 drops no shard.
