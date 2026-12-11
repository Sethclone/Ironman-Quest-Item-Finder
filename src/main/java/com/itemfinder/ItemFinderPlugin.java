package com.itemfinder;

import com.google.common.collect.ImmutableMap;
import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import com.google.inject.Provides;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import javax.inject.Inject;
import javax.swing.SwingUtilities;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Client;
import net.runelite.api.EnumComposition;
import net.runelite.api.EnumID;
import net.runelite.api.GameState;
import net.runelite.api.HintArrowType;
import net.runelite.api.Item;
import net.runelite.api.ItemContainer;
import net.runelite.api.NPC;
import net.runelite.api.Player;
import net.runelite.api.Quest;
import net.runelite.api.QuestState;
import net.runelite.api.Skill;
import net.runelite.api.coords.WorldPoint;
import net.runelite.api.events.DecorativeObjectSpawned;
import net.runelite.api.events.GameObjectSpawned;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.GameTick;
import net.runelite.api.events.ItemContainerChanged;
import net.runelite.api.events.StatChanged;
import net.runelite.api.events.VarbitChanged;
import net.runelite.api.events.WallObjectSpawned;
import net.runelite.api.gameval.InventoryID;
import net.runelite.api.gameval.ItemID;
import net.runelite.api.gameval.ObjectID;
import net.runelite.api.gameval.VarPlayerID;
import net.runelite.api.gameval.VarbitID;
import net.runelite.api.widgets.WidgetItem;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.eventbus.EventBus;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.events.ConfigChanged;
import net.runelite.client.events.PluginMessage;
import net.runelite.client.events.RuneScapeProfileChanged;
import net.runelite.client.game.ItemManager;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.plugins.PluginManager;
import net.runelite.client.ui.ClientToolbar;
import net.runelite.client.ui.NavigationButton;
import net.runelite.client.ui.overlay.OverlayManager;
import net.runelite.client.ui.overlay.WidgetItemOverlay;
import net.runelite.client.ui.overlay.worldmap.WorldMapPoint;
import net.runelite.client.ui.overlay.worldmap.WorldMapPointManager;
import net.runelite.client.util.ImageUtil;

@Slf4j
@PluginDescriptor(
	name = "Item Finder",
	description = "Shows where to get the missing items for an achievement diary or quest, routed by Shortest Path",
	tags = {"quest", "achievement", "diary", "items", "ironman", "route", "gather", "shortest path"}
)
public class ItemFinderPlugin extends Plugin
{
	static final String GROUP = "itemfinder";
	private static final String SP = "shortestpath";
	/** Containers only visible while open, remembered per account under these config keys. */
	private static final Map<Integer, String> STORED = ImmutableMap.of(
		InventoryID.BANK, "bank",
		InventoryID.LOOTING_BAG, "lootingbag",
		InventoryID.SEED_VAULT, "seedvault");
	private static final int[] POUCH_RUNES = {VarbitID.RUNE_POUCH_TYPE_1, VarbitID.RUNE_POUCH_TYPE_2, VarbitID.RUNE_POUCH_TYPE_3, VarbitID.RUNE_POUCH_TYPE_4};
	private static final int[] POUCH_AMOUNTS = {VarbitID.RUNE_POUCH_QUANTITY_1, VarbitID.RUNE_POUCH_QUANTITY_2, VarbitID.RUNE_POUCH_QUANTITY_3, VarbitID.RUNE_POUCH_QUANTITY_4};
	private static final Map<Integer, String> STORED_LABELS = ImmutableMap.of(
		InventoryID.BANK, "Bank",
		InventoryID.LOOTING_BAG, "Looting bag",
		InventoryID.SEED_VAULT, "Seed vault");
	private static final String KEY_QUEST = "quest";
	/** Shortest Path POH settings detected in the player's house, remembered per account. */
	private static final String KEY_HOUSE = "house";
	private static final Set<Integer> MOUNTED = new HashSet<>(Arrays.asList(ObjectID.POH_TROPHY_AMULETOFGLORY_4, ObjectID.POH_TROPHY_MYTHICAL_CAPE,
		33411, 33412, 33413, 33414, 33415, 33416, 33417, 33418, 33419, 33420)); // Xeric's talisman and digsite pendant mounts
	private static final Set<Integer> HOUSE_OBJECTS = new HashSet<>(Arrays.asList(ObjectID.POH_EXIT_PORTAL,
		ObjectID.POH_JEWELLERY_BOX_1, ObjectID.POH_JEWELLERY_BOX_2, ObjectID.POH_JEWELLERY_BOX_3,
		ObjectID.POH_FAIRY_RING, ObjectID.POH_SPIRIT_TREE, ObjectID.POH_SPIRIT_RING, ObjectID.POH_WILDERNESS_OBELISK));
	private static final Color HIGHLIGHT = Color.CYAN;
	/** Shortest Path settings that make our route visible even when the user turned its drawing off. */
	private static final Map<String, Object> DRAW_OVERRIDES = new HashMap<>();

	static
	{
		HOUSE_OBJECTS.addAll(MOUNTED);
		for (String key : new String[]{"drawTiles", "drawMinimap", "drawMap", "showTransportInfo", "showBankPickupInfo",
			"highlightSpellbookSpells", "highlightInventoryItems", "highlightBankPickupItems", "showTeleportPulse"})
		{
			DRAW_OVERRIDES.put(key, true);
		}
	}

	@Inject
	private Client client;
	@Inject
	private ClientThread clientThread;
	@Inject
	private EventBus eventBus;
	@Inject
	private ItemManager itemManager;
	@Inject
	private ConfigManager configManager;
	@Inject
	private ItemFinderConfig config;
	@Inject
	private ClientToolbar clientToolbar;
	@Inject
	private PluginManager pluginManager;
	@Inject
	private Gson gson;
	@Inject
	private OverlayManager overlayManager;
	@Inject
	private WorldMapPointManager worldMapPointManager;

	private ItemData data;
	private ItemFinderPanel panel;
	private NavigationButton navButton;

	// All state below is only touched on the client thread.
	/** Container id to its items as last seen. */
	private final Map<Integer, Map<Integer, Integer>> stored = new HashMap<>();
	private String quest;
	private boolean active;
	private ItemData.Plan plan = new ItemData.Plan();
	/** Targets grouped by tile, as last sent to Shortest Path. */
	private Map<WorldPoint, List<ItemData.Target>> stops = null; // null = unknown, so the next route() always posts (even when there are no stops)
	private int queryId;
	private String status;
	private boolean bankSeenThisSession;
	/** Ticks until requirement/completion statuses are recomputed. */
	private int statusCountdown = 1;
	/** Per place (Inventory, Bank, ...) the items counted there, for the panel's "where" tooltips. */
	private Map<String, Map<Integer, Integer>> where = Collections.emptyMap();
	/** The stop Shortest Path routes to now, and what to do there. */
	private WorldPoint nextPoint;
	private List<ItemData.Target> nextAt = Collections.emptyList();
	private WorldMapPoint marker;
	/** The NPC or WorldPoint our hint arrow is on; null when the arrow isn't ours. */
	private Object arrow;
	/** Item ids to outline in the inventory: materials to combine and items to bring to the next stop. */
	private Set<Integer> highlight = Collections.emptySet();
	private BufferedImage icon;
	/** POH objects of interest in the loaded scene. */
	private final Set<Integer> sceneObjects = new HashSet<>();
	private Map<String, Object> house;

	private final WidgetItemOverlay highlighter = new WidgetItemOverlay()
	{
		{
			showOnInventory();
		}

		@Override
		public void renderItemOverlay(Graphics2D g, int itemId, WidgetItem item)
		{
			if (highlight.contains(itemManager.canonicalize(itemId)))
			{
				Rectangle b = item.getCanvasBounds();
				g.drawImage(itemManager.getItemOutline(itemId, item.getQuantity(), HIGHLIGHT), b.x, b.y, null);
			}
		}
	};

	@Provides
	ItemFinderConfig provideConfig(ConfigManager configManager)
	{
		return configManager.getConfig(ItemFinderConfig.class);
	}

	@Override
	protected void startUp() throws Exception
	{
		try (Reader r = new InputStreamReader(getClass().getResourceAsStream("data.json"), StandardCharsets.UTF_8))
		{
			data = gson.fromJson(r, ItemData.class);
		}
		String saved = configManager.getConfiguration(GROUP, KEY_QUEST);
		quest = data.tasks.containsKey(saved) ? saved : "Ardougne Easy Diary";

		panel = new ItemFinderPanel(this, data.tasks, quest);
		icon = ImageUtil.loadImageResource(getClass(), "icon.png");
		overlayManager.add(highlighter);
		navButton = NavigationButton.builder()
			.tooltip("Item Finder")
			.icon(icon)
			.priority(7)
			.panel(panel)
			.build();
		clientToolbar.addNavigation(navButton);
		clientThread.invokeLater(() ->
		{
			loadStored();
			refresh();
		});
	}

	@Override
	protected void shutDown()
	{
		if (active)
		{
			eventBus.post(new PluginMessage(SP, "clear", new HashMap<>()));
		}
		active = false;
		stops = null;
		clientThread.invokeLater(() -> setNext(null, Collections.emptyList()));
		overlayManager.remove(highlighter);
		clientToolbar.removeNavigation(navButton);
		panel = null;
		data = null;
	}

	void selectQuest(String name)
	{
		clientThread.invokeLater(() ->
		{
			quest = name;
			configManager.setConfiguration(GROUP, KEY_QUEST, name);
			stops = null;
			refresh();
		});
	}

	void toggleRoute()
	{
		clientThread.invokeLater(() ->
		{
			active = !active;
			log.debug("Route {} for {} (Shortest Path enabled: {})", active ? "started" : "stopped", quest, shortestPathEnabled());
			stops = null;
			status = null;
			if (!active)
			{
				eventBus.post(new PluginMessage(SP, "clear", new HashMap<>()));
				setNext(null, Collections.emptyList());
			}
			else if (!shortestPathEnabled())
			{
				status = "Install and enable the Shortest Path plugin from the Plugin Hub to see routes.";
			}
			refresh();
		});
	}

	@Subscribe
	public void onItemContainerChanged(ItemContainerChanged e)
	{
		int id = e.getContainerId();
		String key = STORED.get(id);
		if (key != null)
		{
			Map<Integer, Integer> items = toMap(e.getItemContainer());
			stored.put(id, items);
			configManager.setRSProfileConfiguration(GROUP, key, gson.toJson(items));
		}
		if (id == InventoryID.BANK && !bankSeenThisSession)
		{
			bankSeenThisSession = true;
			stops = null; // Shortest Path can now use bank teleports: ask again
		}
		if (key != null || id == InventoryID.INV || id == InventoryID.WORN)
		{
			refresh();
		}
	}

	@Subscribe
	public void onGameStateChanged(GameStateChanged e)
	{
		if (e.getGameState() == GameState.LOADING)
		{
			sceneObjects.clear();
		}
		if (e.getGameState() == GameState.LOGGED_IN)
		{
			statusCountdown = 2; // quest and diary state is readable a tick or two after login
		}
	}

	@Subscribe
	public void onStatChanged(StatChanged e)
	{
		statusCountdown = Math.min(statusCountdown, 1);
		refresh(); // a level-up can unlock a recipe or a stronger monster
	}

	/** A diary task of the selected tier got done: drop the items only it needed. */
	@Subscribe
	public void onVarbitChanged(VarbitChanged e)
	{
		for (int i = 0; i < POUCH_RUNES.length; i++)
		{
			if (e.getVarbitId() == POUCH_RUNES[i] || e.getVarbitId() == POUCH_AMOUNTS[i])
			{
				refresh();
				return;
			}
		}
		ItemData.Task t = data == null ? null : data.tasks.get(quest);
		if (t == null || !t.isDiary())
		{
			return;
		}
		for (ItemData.Req r : t.items)
		{
			for (ItemData.TaskFlag f : r.tasks == null ? Collections.<ItemData.TaskFlag>emptyList() : r.tasks)
			{
				if (f.varp >= 0 ? f.varp == e.getVarpId() : f.varbit == e.getVarbitId())
				{
					refresh();
					return;
				}
			}
		}
	}

	/** Recompute statuses after login, level-ups, and every 30 seconds (quest/diary completion). */
	@Subscribe
	public void onGameTick(GameTick e)
	{
		rememberHouse();
		updateArrow();
		if (--statusCountdown > 0 || data == null)
		{
			return;
		}
		statusCountdown = 50;
		Map<String, ItemData.Status> statuses = new HashMap<>();
		data.tasks.forEach((name, t) -> statuses.put(name, status(t)));
		ItemFinderPanel ui = panel;
		if (ui != null)
		{
			SwingUtilities.invokeLater(() -> ui.setStatuses(statuses));
		}
	}

	/** Which of a task's skill, quest point, combat and quest requirements are unmet, and whether it is done. */
	private ItemData.Status status(ItemData.Task t)
	{
		List<String> unmet = new ArrayList<>();
		if (t.skills != null)
		{
			t.skills.forEach((name, level) ->
			{
				Skill skill = skill(name);
				if (skill != null && client.getRealSkillLevel(skill) < level)
				{
					unmet.add(level + " " + skill.getName());
				}
			});
		}
		if (t.qp > 0 && client.getVarpValue(VarPlayerID.QP) < t.qp)
		{
			unmet.add(t.qp + " Quest points");
		}
		Player player = client.getLocalPlayer();
		if (t.combat > 0 && player != null && player.getCombatLevel() < t.combat)
		{
			unmet.add("Combat level " + t.combat);
		}
		if (t.quests != null)
		{
			for (ItemData.QuestReq q : t.quests)
			{
				Quest quest = quest(q.quest);
				if (!questMet(q))
				{
					unmet.add(("IN_PROGRESS".equals(q.state) ? "Start " : "") + quest.getName());
				}
			}
		}
		Quest own = quest(t.quest);
		boolean done = t.isDiary()
			? t.varbit >= 0 && client.getVarbitValue(t.varbit) >= t.varbitValue
			: own != null && own.getState(client) == QuestState.FINISHED;
		return new ItemData.Status(done, unmet);
	}

	private final ItemData.Account account = new ItemData.Account()
	{
		@Override
		public boolean questMet(ItemData.QuestReq q)
		{
			return ItemFinderPlugin.this.questMet(q);
		}

		@Override
		public boolean taskPending(ItemData.TaskFlag f)
		{
			return ItemFinderPlugin.this.taskPending(f);
		}

		@Override
		public int level(String name)
		{
			Skill skill = skill(name.toUpperCase().replace(' ', '_'));
			return skill == null || client.getGameState() != GameState.LOGGED_IN ? 99 : client.getRealSkillLevel(skill);
		}

		@Override
		public int combatLevel()
		{
			Player p = client.getLocalPlayer();
			return p == null ? 126 : p.getCombatLevel();
		}

		@Override
		public boolean allowed(WorldPoint p)
		{
			return !config.avoidWilderness() || !ItemData.inWilderness(p);
		}
	};

	private boolean taskPending(ItemData.TaskFlag f)
	{
		if (f.varp >= 0)
		{
			return (client.getVarpValue(f.varp) >> f.bit & 1) == 0;
		}
		int v = client.getVarbitValue(f.varbit);
		return "LESS_EQUAL".equals(f.op) ? v <= f.value : "NOT_EQUAL".equals(f.op) ? v != f.value : v == f.value;
	}

	/** Unknown quests (newer than this RuneLite) count as met. */
	private boolean questMet(ItemData.QuestReq q)
	{
		Quest quest = quest(q.quest);
		if (quest == null)
		{
			return true;
		}
		QuestState state = quest.getState(client);
		return "IN_PROGRESS".equals(q.state) ? state != QuestState.NOT_STARTED : state == QuestState.FINISHED;
	}

	private static Skill skill(String name)
	{
		try
		{
			return Skill.valueOf(name);
		}
		catch (IllegalArgumentException e)
		{
			return null; // e.g. a skill this RuneLite version doesn't know
		}
	}

	private static Quest quest(String name)
	{
		try
		{
			return name == null ? null : Quest.valueOf(name);
		}
		catch (IllegalArgumentException e)
		{
			return null;
		}
	}

	@Subscribe
	public void onRuneScapeProfileChanged(RuneScapeProfileChanged e)
	{
		bankSeenThisSession = false;
		loadStored();
		refresh();
	}

	@Subscribe
	public void onConfigChanged(ConfigChanged e)
	{
		if (GROUP.equals(e.getGroup()) && !STORED.containsValue(e.getKey()) && !KEY_QUEST.equals(e.getKey()) && !KEY_HOUSE.equals(e.getKey()))
		{
			clientThread.invokeLater(() ->
			{
				if (active)
				{
					// Drop our old Shortest Path overrides; route() sends the current ones again.
					eventBus.post(new PluginMessage(SP, "clear", new HashMap<>()));
				}
				stops = null;
				refresh();
			});
		}
	}

	/** Shortest Path's answer to our query: show the path to the cheapest stop only. */
	@Subscribe
	public void onPluginMessage(PluginMessage e)
	{
		if (!active || !SP.equals(e.getNamespace()) || !"result".equals(e.getName())
			|| !Integer.valueOf(queryId).equals(e.getData().get("id")))
		{
			return;
		}
		Object reason = e.getData().get("reason");
		log.debug("SP result id={} reached={} bankVisited={} target={} reason={}", queryId, e.getData().get("reached"), e.getData().get("bankVisited"), e.getData().get("target"), reason);
		if ("CANCELLED".equals(reason))
		{
			return; // another plugin replaced the path; the next inventory change re-routes
		}
		Object target = e.getData().get("target");
		WorldPoint point = !(target instanceof WorldPoint) || stops == null ? null : stops.keySet().stream()
			.min(Comparator.comparingInt(p -> p.distanceTo2D((WorldPoint) target) + (p.getPlane() == ((WorldPoint) target).getPlane() ? 0 : 10000)))
			.orElse(null);
		List<ItemData.Target> at = point == null ? null : stops.get(point);
		if (at == null)
		{
			status = "No route found (" + reason + ").";
		}
		else
		{
			Map<String, Object> msg = new HashMap<>();
			msg.put("target", target(point, at));
			eventBus.post(new PluginMessage(SP, "path", msg));
			setNext(point, at);
			status = "Next: " + at.stream().map(ItemData.Target::getAction).distinct().collect(Collectors.joining("; "))
				+ (Boolean.TRUE.equals(e.getData().get("bankVisited")) ? " (via bank)" : "")
				+ (Boolean.TRUE.equals(e.getData().get("reached")) ? "" : " (may be unreachable)")
				// Shortest Path only counts bank teleports from a bank opened this session.
				+ (config.teleportItems().getShortestPathValue() != null && client.getItemContainer(InventoryID.BANK) == null
					? ". Open your bank once so Shortest Path can use bank teleports." : "");
		}
		updatePanel();
	}

	private void refresh()
	{
		if (data == null)
		{
			return;
		}
		Map<String, Map<Integer, Integer>> places = new LinkedHashMap<>();
		places.put("Inventory", toMap(client.getItemContainer(InventoryID.INV)));
		places.put("Worn", toMap(client.getItemContainer(InventoryID.WORN)));
		STORED_LABELS.forEach((id, label) -> places.put(label, stored.getOrDefault(id, Collections.emptyMap())));
		Map<Integer, Integer> pouch = new HashMap<>();
		if (client.getGameState() == GameState.LOGGED_IN)
		{
			EnumComposition runes = client.getEnum(EnumID.RUNEPOUCH_RUNE);
			for (int i = 0; i < POUCH_RUNES.length; i++)
			{
				int type = client.getVarbitValue(POUCH_RUNES[i]);
				int amount = client.getVarbitValue(POUCH_AMOUNTS[i]);
				if (type > 0 && amount > 0)
				{
					pouch.merge(runes.getIntValue(type), amount, Integer::sum);
				}
			}
		}
		places.put("Rune pouch", pouch);
		Map<Integer, Integer> have = new HashMap<>();
		places.values().forEach(m -> m.forEach((k, v) -> have.merge(k, v, Integer::sum)));
		where = places;
		plan = data.plan(quest, have, account, config.includeDuringQuest(), config.allowDrops(), config.dropOneIn());
		Map<Integer, Integer> bank = places.get("Bank");
		if (!bankSeenThisSession && plan.lines.stream().anyMatch(l -> ItemData.count(l.getIds(), bank) > 0))
		{
			// The saved bank only changes while Item Finder runs, so it can be out of date.
			plan.notes.add("Bank counts are remembered from an earlier session. If your bank changed since (mobile, plugin off), open it once to refresh.");
		}
		updateHighlight();
		if (active)
		{
			route();
		}
		updatePanel();
	}

	/**
	 * Ask Shortest Path which stop is cheapest to reach; {@link #onPluginMessage} draws the path to it.
	 * ponytail: greedy nearest-next, not an optimal tour. Order by query costs if routes zig-zag.
	 */
	private void route()
	{
		Map<WorldPoint, List<ItemData.Target>> next = new LinkedHashMap<>();
		for (ItemData.Target t : plan.targets)
		{
			next.computeIfAbsent(t.getPoint(), k -> new ArrayList<>()).add(t);
		}
		if (next.equals(stops))
		{
			return; // same missing items as before: keep the current path
		}
		stops = next;
		log.debug("{}: {} missing lines, {} stops, notes={}", quest, plan.lines.stream().filter(l -> l.getHave() < l.getQty()).count(), next.size(), plan.notes);
		if (next.isEmpty())
		{
			queryId++; // drop the answer to any query still in flight
			eventBus.post(new PluginMessage(SP, "clear", new HashMap<>()));
			setNext(null, Collections.emptyList());
			boolean allOwned = plan.lines.stream().allMatch(l -> l.getHave() >= l.getQty());
			status = allOwned ? "All items gathered."
				: "Nothing left to route to: the rest come during the quest or have no known source.";
			return;
		}
		Set<Object> targets = new HashSet<>();
		next.forEach((p, ts) -> targets.add(target(p, ts)));
		Map<String, Object> overrides = overrides();
		if (!overrides.isEmpty())
		{
			// Config-only path message: applies the overrides (until our "clear" on Stop) and changes nothing else.
			eventBus.post(new PluginMessage(SP, "path", Collections.singletonMap("config", overrides)));
		}
		Map<String, Object> msg = new HashMap<>();
		msg.put("id", ++queryId);
		msg.put("target", targets);
		eventBus.post(new PluginMessage(SP, "query", msg));
		log.debug("Sent SP query id={} with {} targets", queryId, targets.size());
		if (status == null || status.startsWith("Next:"))
		{
			status = "Finding the nearest source...";
		}
	}

	private Map<String, Object> overrides()
	{
		Map<String, Object> m = new HashMap<>();
		if (config.forceDrawing())
		{
			m.putAll(DRAW_OVERRIDES);
		}
		if (config.teleportItems().getShortestPathValue() != null)
		{
			m.put("useTeleportationItems", config.teleportItems().getShortestPathValue());
			m.put("includeBankPath", true);
		}
		if (config.useHouse() && house != null)
		{
			m.putAll(house);
		}
		return m;
	}

	/**
	 * A Shortest Path target: the bare point when nothing is to be brought, as plugins that read SP's path messages
	 * (Reimagined World Map) only understand that form; else a map with the items to fetch from the bank.
	 */
	private static Object target(WorldPoint point, Collection<ItemData.Target> ts)
	{
		Map<Integer, Integer> bring = new HashMap<>();
		ts.forEach(t -> t.getBring().forEach((id, qty) -> bring.merge(id, qty, Integer::sum)));
		if (bring.isEmpty())
		{
			return point;
		}
		Map<String, Object> m = new HashMap<>();
		m.put("point", point);
		m.put("requirements", bring);
		return m;
	}

	private void updatePanel()
	{
		ItemData.Plan p = plan;
		boolean a = active;
		String s = status;
		Map<String, Map<Integer, Integer>> w = where;
		ItemFinderPanel ui = panel;
		if (ui != null)
		{
			SwingUtilities.invokeLater(() -> ui.show(p, a, s, w));
		}
	}

	private void loadStored()
	{
		stored.clear();
		STORED.forEach((id, key) ->
		{
			String json = configManager.getRSProfileConfiguration(GROUP, key);
			Map<Integer, Integer> saved = json == null ? null : gson.fromJson(json, new TypeToken<Map<Integer, Integer>>()
			{
			}.getType());
			if (saved != null)
			{
				stored.put(id, saved);
			}
		});
		String h = configManager.getRSProfileConfiguration(GROUP, KEY_HOUSE);
		house = h == null ? null : gson.fromJson(h, new TypeToken<Map<String, Object>>()
		{
		}.getType());
	}

	/** The stop being routed to: world map marker, inventory highlights, and (on the next tick) the hint arrow. */
	private void setNext(WorldPoint point, List<ItemData.Target> at)
	{
		nextPoint = point;
		nextAt = at;
		if (marker != null)
		{
			worldMapPointManager.remove(marker);
			marker = null;
		}
		if (point != null)
		{
			marker = WorldMapPoint.builder().worldPoint(point).image(ImageUtil.resizeImage(icon, 32, 32)).snapToEdge(true).jumpOnClick(true)
				.name("Item Finder").tooltip(at.stream().map(ItemData.Target::getAction).distinct().collect(Collectors.joining("; ")))
				.build();
			worldMapPointManager.add(marker);
		}
		updateHighlight();
		updateArrow();
	}

	private void updateHighlight()
	{
		Set<Integer> ids = new HashSet<>(plan.combine);
		nextAt.forEach(t -> ids.addAll(t.getBring().keySet()));
		ids.remove(ItemID.COINS);
		highlight = ids;
	}

	/**
	 * Hint arrow on the next stop once it is close: on an NPC near it whose name is in the action
	 * ("Kill Goblin ...", "... from Master Farmer"), else on the tile. Another plugin's arrow, such as
	 * Quest Helper's, is left alone.
	 */
	private void updateArrow()
	{
		boolean ours = arrow instanceof NPC
			? client.getHintArrowType() == HintArrowType.NPC && client.getHintArrowNpc() == arrow
			: arrow != null && client.getHintArrowType() == HintArrowType.COORDINATE && arrow.equals(client.getHintArrowPoint());
		if (client.hasHintArrow() && !ours)
		{
			arrow = null;
			return;
		}
		Object want = arrowTarget();
		if (Objects.equals(want, arrow))
		{
			return;
		}
		if (want instanceof NPC)
		{
			client.setHintArrow((NPC) want);
		}
		else if (want != null)
		{
			client.setHintArrow((WorldPoint) want);
		}
		else
		{
			client.clearHintArrow();
		}
		arrow = want;
	}

	private Object arrowTarget()
	{
		WorldPoint p = nextPoint;
		Player me = client.getLocalPlayer();
		if (!active || p == null || me == null || me.getWorldLocation().distanceTo(p) > 40)
		{
			return null;
		}
		List<ItemData.Target> at = nextAt;
		return client.getTopLevelWorldView().npcs().stream()
			.filter(n -> n.getName() != null && n.getWorldLocation().distanceTo(p) <= 10
				&& at.stream().anyMatch(t -> t.getAction().contains(n.getName())))
			.min(Comparator.comparingInt(n -> n.getWorldLocation().distanceTo(p)))
			.<Object>map(n -> n)
			.orElse(p);
	}

	@Subscribe
	public void onGameObjectSpawned(GameObjectSpawned e)
	{
		sawObject(e.getGameObject().getId());
	}

	@Subscribe
	public void onWallObjectSpawned(WallObjectSpawned e)
	{
		sawObject(e.getWallObject().getId());
	}

	@Subscribe
	public void onDecorativeObjectSpawned(DecorativeObjectSpawned e)
	{
		sawObject(e.getDecorativeObject().getId());
	}

	private void sawObject(int id)
	{
		if (HOUSE_OBJECTS.contains(id))
		{
			sceneObjects.add(id);
		}
	}

	/**
	 * In a house (its exit portal is loaded), turn what is built into Shortest Path's POH settings.
	 * ponytail: any house counts, so visiting a friend's house overwrites yours until you go home.
	 * Nexus portals aren't sent: SP only takes its portal list from its own settings.
	 */
	private void rememberHouse()
	{
		if (!sceneObjects.contains(ObjectID.POH_EXIT_PORTAL))
		{
			return;
		}
		Set<Integer> o = sceneObjects;
		Map<String, Object> h = new HashMap<>();
		h.put("usePoh", true);
		h.put("pohJewelleryBoxTier", o.contains(ObjectID.POH_JEWELLERY_BOX_3) ? "Ornate"
			: o.contains(ObjectID.POH_JEWELLERY_BOX_2) ? "Fancy"
			: o.contains(ObjectID.POH_JEWELLERY_BOX_1) ? "Basic" : "None");
		h.put("usePohFairyRing", o.contains(ObjectID.POH_FAIRY_RING) || o.contains(ObjectID.POH_SPIRIT_RING));
		h.put("usePohSpiritTree", o.contains(ObjectID.POH_SPIRIT_TREE) || o.contains(ObjectID.POH_SPIRIT_RING));
		h.put("usePohObelisk", o.contains(ObjectID.POH_WILDERNESS_OBELISK));
		h.put("usePohMountedItems", o.stream().anyMatch(MOUNTED::contains));
		if (!h.equals(house))
		{
			log.debug("House: {}", h);
			house = h;
			configManager.setRSProfileConfiguration(GROUP, KEY_HOUSE, gson.toJson(h));
			if (active)
			{
				stops = null;
				refresh();
			}
		}
	}

	private Map<Integer, Integer> toMap(ItemContainer c)
	{
		Map<Integer, Integer> m = new HashMap<>();
		if (c != null)
		{
			for (Item i : c.getItems())
			{
				if (i.getId() > 0 && i.getQuantity() > 0)
				{
					m.merge(itemManager.canonicalize(i.getId()), i.getQuantity(), Integer::sum);
				}
			}
		}
		return m;
	}

	private boolean shortestPathEnabled()
	{
		return pluginManager.getPlugins().stream()
			.anyMatch(p -> "Shortest Path".equals(p.getName()) && pluginManager.isPluginEnabled(p));
	}
}
