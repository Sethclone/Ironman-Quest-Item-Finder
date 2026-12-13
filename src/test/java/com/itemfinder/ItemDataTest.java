package com.itemfinder;

import com.google.gson.Gson;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import net.runelite.api.coords.WorldPoint;
import net.runelite.api.gameval.ItemID;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import org.junit.Test;

public class ItemDataTest
{
	private static final String JSON = "{"
		+ "\"tasks\":{\"Q\":{\"type\":\"quest\",\"items\":["
		+ "  {\"name\":\"Pot\",\"ids\":[1],\"qty\":1},"
		+ "  {\"name\":\"Bowl\",\"ids\":[2],\"qty\":1},"
		+ "  {\"name\":\"Bead\",\"ids\":[4],\"qty\":1},"
		+ "  {\"name\":\"Key\",\"ids\":[5],\"qty\":1,\"duringQuest\":true}]},"
		+ " \"C\":{\"type\":\"quest\",\"items\":["
		+ "  {\"name\":\"Cup\",\"ids\":[6],\"qty\":1},"
		+ "  {\"name\":\"Ring\",\"ids\":[7],\"qty\":1},"
		+ "  {\"name\":\"Horn\",\"ids\":[8],\"qty\":1}]},"
		+ " \"S\":{\"type\":\"quest\",\"items\":["
		+ "  {\"name\":\"String\",\"ids\":[9],\"qty\":3},"
		+ "  {\"name\":\"Gem\",\"ids\":[11],\"qty\":1}]}},"
		+ "\"sources\":{"
		+ "  \"1\":{\"spawns\":[[10,10,0]],\"shops\":[{\"name\":\"Shop\",\"price\":3,\"points\":[[20,20,0]],\"quests\":[{\"quest\":\"X\",\"state\":\"FINISHED\"}]}],"
		+ "        \"drops\":[{\"npc\":\"Imp\",\"rate\":1.0,\"points\":[[99,99,0]]}]},"
		+ "  \"2\":{\"recipes\":[{\"materials\":[{\"name\":\"Clay\",\"ids\":[3],\"qty\":1}],\"facility\":\"Wheel\",\"facilityPoints\":[[30,30,0]]}]},"
		+ "  \"3\":{\"spawns\":[[40,40,0]]},"
		+ "  \"4\":{\"drops\":[{\"npc\":\"Imp\",\"rate\":0.01,\"points\":[[50,50,0]]}]},"
		+ "  \"5\":{\"spawns\":[[60,60,0]]},"
		+ "  \"6\":{\"shops\":[{\"name\":\"Potter\",\"price\":5,\"points\":[[70,70,0]]}],"
		+ "        \"recipes\":[{\"materials\":[{\"name\":\"Clay\",\"ids\":[3],\"qty\":1}],\"facility\":\"Wheel\",\"facilityPoints\":[[30,30,0]],"
		+ "                     \"skills\":[{\"skill\":\"Crafting\",\"level\":50}]}]},"
		+ "  \"7\":{\"shops\":[{\"name\":\"Jeweller\",\"price\":9,\"points\":[[80,80,0]]}],"
		+ "        \"recipes\":[{\"materials\":[{\"name\":\"Clay\",\"ids\":[3],\"qty\":1}]}]},"
		+ "  \"8\":{\"drops\":[{\"npc\":\"Troll\",\"rate\":0.5,\"combat\":60,\"points\":[[90,90,0]]}]},"
		+ "  \"9\":{\"recipes\":[{\"materials\":[{\"name\":\"Flax\",\"ids\":[10],\"qty\":5}],\"makes\":5}],"
		+ "        \"drops\":[{\"npc\":\"Imp\",\"rate\":0.5,\"points\":[[95,95,0]]}]},"
		+ "  \"11\":{\"recipes\":[{\"materials\":[{\"name\":\"Unobtainium\",\"ids\":[12],\"qty\":1}]}],"
		+ "        \"drops\":[{\"npc\":\"Goblin\",\"rate\":0.5,\"points\":[[96,96,0]]}]}}}";

	private static final ItemData.Account ALL = new ItemData.Account()
	{
	};

	private final ItemData data = new Gson().fromJson(JSON, ItemData.class);

	@Test
	public void tiersAndRecipes()
	{
		ItemData.Plan plan = data.plan("Q", new HashMap<>(), ALL, false, true, 128);

		// Pot: spawn + shop beat the drop; shop carries the coin requirement.
		assertTrue(plan.targets.contains(new ItemData.Target(new WorldPoint(10, 10, 0), "Pick up Pot", Collections.emptyMap())));
		assertTrue(plan.targets.contains(new ItemData.Target(new WorldPoint(20, 20, 0), "Buy 1 x Pot at Shop", Collections.singletonMap(ItemID.COINS, 3))));
		assertFalse(plan.targets.stream().anyMatch(t -> t.getAction().contains("for Pot")));
		// Bowl: no direct source, so route to the missing material first, not the wheel.
		assertTrue(plan.targets.contains(new ItemData.Target(new WorldPoint(40, 40, 0), "Pick up Clay", Collections.emptyMap())));
		assertFalse(plan.targets.stream().anyMatch(t -> t.getAction().startsWith("Make")));
		// Bead: 1/100 drop is within 1/128.
		assertTrue(plan.targets.stream().anyMatch(t -> t.getAction().equals("Get Bead from Imp (1/100)")));
		// Key: obtainable during the quest, so not routed by default.
		assertFalse(plan.targets.stream().anyMatch(t -> t.getAction().contains("Key")));
		assertEquals(4, plan.lines.size());

		// Shop locked behind an unfinished quest: skipped, the spawn remains.
		plan = data.plan("Q", new HashMap<>(), new ItemData.Account()
		{
			public boolean questMet(ItemData.QuestReq q)
			{
				return false;
			}
		}, false, true, 128);
		assertTrue(plan.targets.contains(new ItemData.Target(new WorldPoint(10, 10, 0), "Pick up Pot", Collections.emptyMap())));
		assertFalse(plan.targets.stream().anyMatch(t -> t.getAction().contains("at Shop")));
	}

	@Test
	public void ownedItemsAndFacility()
	{
		Map<Integer, Integer> have = new HashMap<>();
		have.put(1, 1);
		have.put(3, 1);
		ItemData.Plan plan = data.plan("Q", have, ALL, true, false, 64);

		assertFalse(plan.targets.stream().anyMatch(t -> t.getAction().contains("Pot")));
		assertTrue(plan.targets.contains(new ItemData.Target(new WorldPoint(30, 30, 0), "Make Bowl at Wheel (bring 1 x Clay)", Collections.singletonMap(3, 1))));
		assertTrue(plan.notes.contains("No known source for Bead")); // drops disabled
		assertTrue(plan.targets.stream().anyMatch(t -> t.getAction().equals("Pick up Key")));
	}

	@Test
	public void shopsAndRecipesCompeteAndLevelsCount()
	{
		// Nothing owned: the Cup shop and the Cup recipe's material are both candidates; Ring likewise.
		ItemData.Plan plan = data.plan("C", new HashMap<>(), ALL, false, true, 128);
		assertTrue(plan.targets.stream().anyMatch(t -> t.getAction().equals("Buy 1 x Cup at Potter")));
		assertTrue(plan.targets.stream().anyMatch(t -> t.getAction().equals("Pick up Clay")));
		assertTrue(plan.notes.isEmpty());
		// Troll (level 60) is fine at 126 combat.
		assertTrue(plan.targets.stream().anyMatch(t -> t.getAction().equals("Kill Troll (level 60) for Horn (1/2)")));

		// Clay owned: Cup can be made at the wheel or bought; Ring needs no trip at all.
		Map<Integer, Integer> clay = Collections.singletonMap(3, 1);
		plan = data.plan("C", clay, ALL, false, true, 128);
		assertTrue(plan.targets.stream().anyMatch(t -> t.getAction().equals("Make Cup at Wheel (bring 1 x Clay)")));
		assertTrue(plan.targets.stream().anyMatch(t -> t.getAction().equals("Buy 1 x Cup at Potter")));
		assertTrue(plan.notes.contains("Combine materials to make Ring"));
		assertEquals(Collections.singleton(3), plan.combine); // clay gets highlighted
		assertFalse(plan.targets.stream().anyMatch(t -> t.getAction().contains("Jeweller")));

		// Level 1 Crafting and combat 3: no Cup recipe, no Troll.
		ItemData.Account weak = new ItemData.Account()
		{
			public int level(String skill)
			{
				return 1;
			}

			public int combatLevel()
			{
				return 3;
			}
		};
		plan = data.plan("C", clay, weak, false, true, 128);
		assertFalse(plan.targets.stream().anyMatch(t -> t.getAction().startsWith("Make Cup")));
		assertTrue(plan.targets.stream().anyMatch(t -> t.getAction().equals("Buy 1 x Cup at Potter")));
		assertTrue(plan.notes.contains("No known source for Horn"));
	}

	@Test
	public void wilderness()
	{
		assertTrue(ItemData.inWilderness(new WorldPoint(3075, 3748, 0)));
		assertTrue(ItemData.inWilderness(new WorldPoint(3040, 10300, 0))); // wilderness dungeon
		assertFalse(ItemData.inWilderness(new WorldPoint(3130, 3630, 0))); // Ferox Enclave
		assertFalse(ItemData.inWilderness(new WorldPoint(3093, 3493, 0))); // Edgeville

		// Everything off limits: the spawn-only Key gets a Wilderness note instead of "no known source".
		ItemData.Plan plan = data.plan("Q", new HashMap<>(), new ItemData.Account()
		{
			public boolean allowed(WorldPoint p)
			{
				return false;
			}
		}, true, true, 128);
		assertTrue(plan.targets.isEmpty());
		assertTrue(plan.notes.contains("Only in the Wilderness: Key"));
	}

	@Test
	public void batchesAndDeadEndRecipes()
	{
		// 3 strings from a 5-per-batch recipe: one batch of 5 flax, combined in the inventory.
		ItemData.Plan plan = data.plan("S", Collections.singletonMap(10, 5), ALL, false, true, 128);
		assertTrue(plan.notes.contains("Combine materials to make String"));
		// Gem's recipe needs an item with no source: fall back to the drop.
		assertTrue(plan.targets.stream().anyMatch(t -> t.getAction().equals("Get Gem from Goblin (1/2)")));
	}

	@Test
	public void bundledDataCoversCooksAssistant() throws Exception
	{
		ItemData real;
		try (Reader r = new InputStreamReader(ItemFinderPlugin.class.getResourceAsStream("data.json"), StandardCharsets.UTF_8))
		{
			real = new Gson().fromJson(r, ItemData.class);
		}
		ItemData.Plan plan = real.plan("Cook's Assistant", new HashMap<>(), ALL, true, true, 128);
		assertEquals(3, plan.lines.size());
		for (String item : new String[]{"Egg", "Bucket of milk", "Pot of flour"})
		{
			assertTrue(item, plan.targets.stream().anyMatch(t -> t.getAction().contains(item)));
		}

		ItemData.Task ardy = real.tasks.get("Ardougne Medium Diary");
		assertTrue(ardy.isDiary());
		assertEquals(Integer.valueOf(51), ardy.skills.get("MAGIC"));
		plan = real.plan("Ardougne Medium Diary", new HashMap<>(), ALL, false, true, 128);
		assertTrue(plan.targets.stream().anyMatch(t -> t.getAction().contains("Law rune")));

		// Oak planks: chop oak logs with the axe you own (one axe, not one per log), never chase implings.
		Map<Integer, Integer> logsAndAxe = new HashMap<>();
		logsAndAxe.put(ItemID.BRONZE_AXE, 1);
		logsAndAxe.put(ItemID.COINS, 10000);
		plan = real.plan("Cold War", logsAndAxe, ALL, false, true, 128);
		assertTrue(plan.targets.stream().anyMatch(t -> t.getAction().equals("Chop 10 x Oak logs at Oak tree (bring Axe)")
			&& t.getBring().equals(Collections.singletonMap(ItemID.BRONZE_AXE, 1))));
		assertTrue(plan.targets.stream().noneMatch(t -> t.getAction().contains("impling")));

		// Bow string: Uglug's shop is skipped (unlocked by a balm sale we can't see), so spin flax.
		plan = real.plan("Western Provinces Easy Diary", new HashMap<>(), ALL, false, true, 128);
		assertTrue(plan.targets.stream().anyMatch(t -> t.getAction().equals("Pick up Flax")));
		assertTrue(plan.targets.stream().noneMatch(t -> t.getAction().contains("Uglug")));

		// Per-task diary tracking: with the oak shortbow task done, its bow string and unstrung bow drop off.
		plan = real.plan("Western Provinces Easy Diary", new HashMap<>(), new ItemData.Account()
		{
			public boolean taskPending(ItemData.TaskFlag f)
			{
				return f.bit != 10;
			}
		}, false, true, 128);
		assertTrue(plan.lines.stream().noneMatch(l -> l.getName().equals("Bow string") || l.getName().equals("Oak shortbow (u)")));
		assertTrue(plan.lines.stream().anyMatch(l -> l.getName().equals("Ogre bow")));
	}
}
