# Item Finder

A RuneLite plugin for ironman accounts. Pick an achievement diary tier or a quest in the Item Finder
side panel, and it lists the required items you don't own yet. It looks in your inventory, worn
equipment and rune pouch, and in your bank, looting bag and seed vault as they were the last time you
opened them. Press **Start route** and it uses the
[Shortest Path](https://github.com/Skretzo/shortest-path) plugin to guide you to the nearest place to
get each missing item.

## Picking a diary or quest

- **Search** by name, and show **Achievement diaries**, **Quests** or **All**.
- **Meets requirements** hides entries whose skill, quest point, combat or quest requirements you
  don't meet. Skills are checked at your real (unboosted) level.
- **Hide completed** hides finished quests and diary tiers. A tier counts as finished once its reward
  is claimed, as in Quest Helper.
- The selected entry shows whether its requirements are met, or lists the missing ones.
- Diary items are tracked per task: once you finish a task, the items only it needed leave the list.
  Items Quest Helper doesn't tie to a task stay until the whole tier is done.

## How it works

- Ground spawns, shops and a crafting recipe all compete, and the nearest wins. A recipe routes you
  to its missing materials first, then to the furnace, range or other workstation. Recipes you
  don't have the level for are skipped, and so are shops you haven't unlocked with a quest. A
  recipe that needs no workstation and whose materials you own is shown as a note: no trip needed.
- Logs, ores and some fish are gathered: you're sent to a tree or rock (after an axe or pickaxe if
  you have none), so oak planks come from an oak tree and the sawmill, not from implings.
- **Avoid the Wilderness** (on by default) leaves out every stop in the Wilderness; an item found only
  there is listed as "Only in the Wilderness".
- Monster drops are used only when there is nothing else. Drops rarer than the configured *1 in N*
  and monsters with a higher combat level than yours are skipped. Drops can be turned off.
  Two farms are always offered whatever the rate: rare drop table items (key halves, shield left
  half) from Goraks with a ring of wealth, and talismans from the creatures in the Abyss.
- Item Finder asks Shortest Path which of all candidate spots is cheapest to reach, including
  teleports, then draws the path to that one spot. When the item lands in your inventory, it picks
  the next one.
- Shop stops ask Shortest Path to bring the coins, and workstation stops to bring the materials, so
  it adds a bank stop when they're in your bank. Shortest Path only knows your bank after you open
  it once per session; the panel reminds you.
- At the stop, a hint arrow points at the monster or NPC named in the step (else at the tile), and a
  marker shows the stop on the world map. Another plugin's hint arrow, such as Quest Helper's, is left
  alone.
- Materials to combine in your inventory, and materials to bring to a workstation, are outlined in
  your inventory.
- **House teleports:** each time you enter your house, Item Finder notes its jewellery box tier, fairy
  ring, spirit tree, obelisk and mounted items, and lets Shortest Path use them while routing. Portal
  nexus portals still come from Shortest Path's own POH settings. Visiting someone else's house
  overwrites this until you go home again.
- Hover an item row to see where its count comes from (inventory, bank, ...). Bank, looting bag and
  seed vault counts only update while Item Finder is running, so the panel asks you to open your bank
  when a count relies on an older bank snapshot.
- Items the wiki marks as "can be obtained during the quest" are listed but not routed, unless you
  turn on **Route quest-obtainable items**.

Shortest Path keeps one path at a time. Quest Helper's *Use Shortest Path* option also sends paths,
so turn it off while you gather.

## Data

`src/main/resources/com/itemfinder/data.json` is built by the script below from these sources:

- **Quests:** item lists and requirements from the [OSRS Wiki](https://oldschool.runescape.wiki)
  (CC BY-NC-SA 3.0).
- **Achievement diaries:** item lists, requirements and completion varbits taken from the
  [Quest Helper](https://github.com/Zoinkwiz/quest-helper) source (BSD 2-Clause, see
  `LICENSE-QuestHelper`). The script clones it into `.cache/`.
- **Item sources** (spawns, shops, recipes, drops): the OSRS Wiki.
- **Item IDs, varbits and quests:** RuneLite's API source.

Commands:

    python -I scripts/build_data.py            # reuses .cache/
    python -I scripts/build_data.py --refresh  # downloads everything again

The script ends with a self-check. Quests whose wiki item list parses badly can be replaced by hand
in `scripts/overrides.json`, using the same format as `data.json`'s `quests` entries:
`{"Quest name": [{"name": "...", "ids": [..], "qty": 1, "duringQuest": false}]}`.

Shops locked behind a quest are read from the intro of each shop's wiki page (sentences such as
"…must be completed to access the store"). The script prints every lock it finds. Fix wrong ones
under `"shops"` in the same file: `{"shops": {"Shop page name": [{"quest": "QUEST_ENUM", "state": "FINISHED"}]}}`,
or `[]` for no lock. Shops unlocked some other way (Uglug's stuffsies needs a Relicym's balm sold to
him) go in `"skipShops": ["Shop page name"]` and are never routed to.

## License

- The plugin code is under the BSD 2-Clause License (`LICENSE`).
- `data.json` holds item, quest, shop, spawn, recipe and drop data from the
  [Old School RuneScape Wiki](https://oldschool.runescape.wiki), licensed
  [CC BY-NC-SA 3.0](https://creativecommons.org/licenses/by-nc-sa/3.0/). It is redistributed with
  attribution, non-commercially, under the same license.
- The achievement diary item lists, requirements and varbits in `data.json` were extracted from
  [Quest Helper](https://github.com/Zoinkwiz/quest-helper), BSD 2-Clause (`LICENSE-QuestHelper`).

## Development

    gradlew.bat build   # compiles and runs the unit tests
    gradlew.bat run     # starts a developer RuneLite client with Item Finder loaded

In the developer client, install **Shortest Path** from the Plugin Hub. To log in with a Jagex
account, see https://github.com/runelite/runelite/wiki/Using-Jagex-Accounts.

## Known limits

- The wiki's quest item lists are free text, so some entries come out wrong. For example, Dragon
  Slayer I's "law and air rune **or** 10,000 coins" lists both runes. Fix these in the overrides file.
- Shops you haven't unlocked with a quest are skipped, but other source requirements aren't checked:
  item spawns behind a quest, or monsters in an area you can't enter yet.
- Diary requirements that are partial quest progress (e.g. "part of Fairytale II") aren't checked.
- The order is greedy (nearest spot next), not an optimal tour. A recipe is judged by its first stop
  only, so a nearby material can win over a shop that is a little farther away.
- Your spool, POH storage, tool leprechaun, STASH units and group storage aren't counted.
- The Reimagined World Map plugin only shows stops where nothing has to be brought: it doesn't read
  Shortest Path targets that carry bank requirements (shops, workstations).
- Herbs and seeds are only routed to monster drops: farming isn't planned, so Toadflax and most
  tree seeds show "No known source".
- Some workstations (altars, ...) have no location in the data, so recipes
  needing them are skipped. Add spots to `FACILITY_FALLBACK` in the build script.
