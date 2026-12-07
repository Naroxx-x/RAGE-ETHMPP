# RageWeapons (Paper 1.21.11)

Add-on for RageSMP. `/rageitems` (permission `rageweapons.admin`, ops by default) opens a menu;
click an item to get a copy. `/rageitems reload` re-reads `config.yml`.

- **Rage Sword** (netherite sword, red bold name): Sharpness 8, Sweeping Edge 3, Looting 3, Unbreaking 3, Mending.
- **Rage Crown** (red bold name): worn on the head. With RageSMP installed it unlocks **Rage 6 and 7**
  (earned by kills at Rage 5+, Strength I at Rage 6, Strength II at Rage 7). It is shown as a 3D crown
  above the wearer's head when the **RageCrown resource pack** is installed on the server.

There is no crafting recipe: the menu is the only way to get them.

## Crown position (config.yml)

```yaml
crown-display:
  enabled: true
  height: 1.75            # height of the crown's bottom above the player's feet (raise / lower it)
  scale: 1.0              # size of the crown
  visible-to-wearer: false
```
After editing, run `/rageitems reload`.
