# Wither Tyrant Boss (Paper 1.21.11)

**Dreadmaw** – a three-phase, three-realm boss – plus six single-use fishing rods.

## Fishing rods

Six single-use fishing rods (1 durability), each in its own category in one GUI.

| Rod | What it does when reeled in |
|---|---|
| **SMP Kit Rod** | Wipes inventory, armor and offhand, gives a full diamond SMP PvP kit |
| **Cart Kit Rod** | Wipes inventory, armor and offhand, gives a high-tier cart kit (netherite, 16 TNT minecarts, 128 rails, flame bow, loaded crossbow, 8 totems) |
| **Wind Rod** | Detonates 128 wind charges at your feet and rockets you ~230 blocks up. No fall damage on landing |
| **Warden Rod** | Summons a Buffed Warden (Strength II, Speed II) at the bobber |
| **Army Rod** | Summons 48 Piglin Brutes + 10 maxed netherite Zombies that never hit you |
| **Nazdragon Rod** | Summons a rideable Ender Dragon that never hurts you |

## Nazdragon controls
| Key | Action |
|---|---|
| Mouse | Steer – the dragon flies where you look |
| W | Fly forward (Ctrl / sprint = boost) |
| Space | Climb |
| S | Brake / reverse |
| A / D | Strafe |
| F | Shoot a dragon ball at your crosshair |
| Shift | Dismount (the dragon leaves, no fall damage) |

It smashes through terrain when you fly into it (skips bedrock, liquids and chests/containers).

## Commands (`/rods`, aliases `/wardenrod`, `/wrod`, `/fishingrods`)
| Command | Who | What |
|---|---|---|
| `/rods` | player | Opens the GUI (pick a category, click the rod) |
| `/rods open <player>` | player or console | Opens the GUI for that player |
| `/rods give <player> <kit\|cart\|wind\|warden\|army\|nazdragon>` | player or console | Gives a rod directly |

## Permissions
- `rods.use` – use the command (default: op)
- `rods.others` – target other players (default: op)

## Tweaks
- Kit contents: `KitGiver.java`
- Army size: `BRUTE_COUNT` / `ZOMBIE_COUNT` in `ArmySpawner.java`
- Wind launch height: `PUSHING_CHARGES` in `WindLauncher.java`
- Dragon speeds, smoothing and fireball cooldown: constants at the top of `NazdragonController.java`

## The boss: Dreadmaw (`/witherboss`, aliases `/wtb`, `/dreadmaw`, `/tyrant`)
Needs **WitherTyrantPack.zip** (see *Resource pack setup*) – without it the model and GUI icons show as missing textures.

### Commands
| Command | Permission | What |
|---|---|---|
| `/witherboss help` | use | Command list |
| `/witherboss summon` | admin | Bursts out of the ground where you stand |
| `/witherboss summon <player>` / `summon <x> <y> <z> [world]` | admin | Console-friendly summon |
| `/witherboss settings` | admin | Icon GUI: tankier / less tanky, stronger / weaker (shift-click = big steps) |
| `/witherboss despawn` | admin | Banish it and send everyone home |
| `/witherboss status` | use | Phase, HP and where the rift is |
| `/witherboss join` | admin | Step into the active realm |
| `/witherboss leave` | use | Escape a realm |
| `/witherboss rebuild` | admin | Rebuild the three realm arenas |
| `/witherboss reload` | admin | Reload config.yml |

Permissions: `withertyrant.use` (everyone), `withertyrant.admin` (op – also lets you build inside the realms).

### The fight
1. **Emergence (10 s):** the real ground blocks around the summon point tremble, heave up into a dome and
   burst apart as tumbling debris; Dreadmaw claws its way out of the crater, hauls itself up and roars.
   Title + layered sounds for everyone within 500 blocks. The overworld around the crater is permanently infected.
2. **The rift:** a portal tears open and drags **every player within 100 blocks** into the first realm.
   The rift stays open at the summon point – walk into it to join later. Chat announces the rift every minute.
3. **Phase I – The Hollow Deep** (ancient-city cavern): sonic beam, spike lines, ground smash.
   The terrain attacks: spikes burst up around players, the ceiling caves in, sculk shriekers scream shockwaves.
4. **Phase II – The Molten Maw** (≤66% HP, island in a lava lake): fire beam, magma spikes, eruptions.
   The floor melts into lava under players, geysers, ember rain, and **blazes** join the fight.
5. **Phase III – The Withered Throne** (≤33% HP, blackstone throne under a giant ribcage, over the void):
   shoulder skulls, withering beam, wither spikes. Pillar turrets fire wither skulls, soul fire bursts,
   the floor crumbles into the void, and **wither skeletons** join the fight.
6. **Death:** loot (2 nether stars, 2 netherite ingots, echo shards, a wither skull, XP). After 20 s everyone is
   returned to where they were pulled from, items left in the realm are thrown out at the rift, and the realms rebuild.

No blindness or darkness anywhere. Dying in a realm respawns you at home – use the rift to go back in.

### config.yml
```yaml
boss:
  name: Dreadmaw              # shown in titles, chat and the boss bar
  health: 1500.0
  damage-multiplier: 1.0
realms:
  pull-radius: 100            # blocks around the emergence that get dragged in
  return-delay-seconds: 20    # loot time after the kill
```
The realm worlds (`wtb_deepdark`, `wtb_molten`, `wtb_wither`) are created automatically on first start.

## Resource pack setup
1. Upload `WitherTyrantPack.zip` to your GitHub repo (or any direct-download host).
2. In `server.properties` set
   `resource-pack=https://raw.githubusercontent.com/<you>/<repo>/main/WitherTyrantPack.zip`
   `resource-pack-sha1=<sha1 of the zip>`
   and optionally `require-resource-pack=true`.
3. Restart the server.

`resourcepack-source/` contains the Python generator (`python3 gen.py`) that builds the models, textures and GUI icons.
