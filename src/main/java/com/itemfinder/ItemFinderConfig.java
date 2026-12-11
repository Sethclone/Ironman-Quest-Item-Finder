package com.itemfinder;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import net.runelite.client.config.Config;
import net.runelite.client.config.ConfigGroup;
import net.runelite.client.config.ConfigItem;
import net.runelite.client.config.Range;

@ConfigGroup(ItemFinderPlugin.GROUP)
public interface ItemFinderConfig extends Config
{
	@Getter
	@RequiredArgsConstructor
	enum TeleportItems
	{
		SHORTEST_PATH("Use Shortest Path's setting", null),
		INVENTORY_AND_BANK("Inventory and Bank", "Inventory and Bank"),
		INVENTORY_AND_BANK_PERM("Inventory and Bank (no tablets)", "Inventory and Bank (perm)");

		private final String label;
		/** The option's name in Shortest Path's settings; null keeps the user's own. */
		private final String shortestPathValue;

		@Override
		public String toString()
		{
			return label;
		}
	}

	@ConfigItem(
		keyName = "useHouse",
		name = "Use house teleports",
		description = "Remember the jewellery box, fairy ring, spirit tree, obelisk and mounted items in your house each time you"
			+ " visit it, and let Shortest Path use them. Portal nexus portals still come from Shortest Path's own settings",
		position = 2
	)
	default boolean useHouse()
	{
		return true;
	}

	@ConfigItem(
		keyName = "includeDuringQuest",
		name = "Route quest-obtainable items",
		description = "Also gather items the wiki says can be obtained during the quest",
		position = 3
	)
	default boolean includeDuringQuest()
	{
		return false;
	}

	@ConfigItem(
		keyName = "allowDrops",
		name = "Use monster drops",
		description = "Route to monsters when an item has no spawn, shop or recipe",
		position = 4
	)
	default boolean allowDrops()
	{
		return true;
	}

	@ConfigItem(
		keyName = "forceDrawing",
		name = "Force route drawing",
		description = "While routing, turn on Shortest Path's tile, minimap, world map and teleport highlights even if they are off in its settings",
		position = 0
	)
	default boolean forceDrawing()
	{
		return true;
	}

	@ConfigItem(
		keyName = "teleportItems",
		name = "Teleport items",
		description = "Which teleport items Shortest Path may use for Item Finder routes; bank items are fetched on the way",
		position = 1
	)
	default TeleportItems teleportItems()
	{
		return TeleportItems.INVENTORY_AND_BANK;
	}

	@ConfigItem(
		keyName = "avoidWilderness",
		name = "Avoid the Wilderness",
		description = "Never route to spawns, shops, monsters or workstations in the Wilderness",
		position = 6
	)
	default boolean avoidWilderness()
	{
		return true;
	}

	@Range(min = 1, max = 100000)
	@ConfigItem(
		keyName = "dropOneIn",
		name = "Rarest drop (1 in N)",
		description = "Ignore monster drops rarer than 1 in N",
		position = 5
	)
	default int dropOneIn()
	{
		return 128;
	}
}
