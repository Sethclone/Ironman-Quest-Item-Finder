package com.itemfinder;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.Value;
import net.runelite.api.coords.WorldPoint;
import net.runelite.api.gameval.ItemID;

/**
 * Bundled wiki data (built by scripts/build_data.py) and the gathering plan computed from it.
 */
final class ItemData
{
	static final int MAX_RECIPE_DEPTH = 3;

	/** Quests and achievement diary tiers by display name. */
	Map<String, Task> tasks;
	Map<String, Sources> sources;

	static class Task
	{
		/** "quest" or "diary". */
		String type;
		List<Req> items;
		/** Skill enum name to level. */
		Map<String, Integer> skills;
		int qp;
		int combat;
		List<QuestReq> quests;
		/** RuneLite Quest enum name of this quest itself, if any. */
		String quest;
		/** Diary tier done when this varbit is at least varbitValue. */
		int varbit = -1;
		int varbitValue;

		boolean isDiary()
		{
			return "diary".equals(type);
		}
	}

	static class QuestReq
	{
		/** RuneLite Quest enum name. */
		String quest;
		/** "FINISHED" or "IN_PROGRESS" (started is enough). */
		String state;
	}

	/** A task's state for the logged-in player. */
	@Value
	static class Status
	{
		boolean done;
		/** Requirements not met yet, as display text. */
		List<String> unmet;
	}

	static class Req
	{
		String name;
		List<Integer> ids;
		int qty;
		/** A recipe's tool (knife, axe): needed once, not per batch. */
		boolean tool;
		boolean duringQuest;
		/** Diary tasks this item is for; needed while any is not done. Null: needed until the whole tier is done. */
		List<TaskFlag> tasks;
	}

	/** A diary task's "not done yet" check: bit of a varp is 0, or a varbit compared with a value. */
	static class TaskFlag
	{
		int varp = -1;
		int bit;
		int varbit = -1;
		int value;
		/** EQUAL, LESS_EQUAL or NOT_EQUAL. */
		String op;
	}

	static class Sources
	{
		List<int[]> spawns;
		List<Shop> shops;
		List<Recipe> recipes;
		List<Drop> drops;
	}

	static class Shop
	{
		String name;
		int price;
		List<int[]> points;
		/** Quests that unlock this shop, if any. */
		List<QuestReq> quests;
	}

	static class Recipe
	{
		List<Req> materials;
		String facility;
		List<int[]> facilityPoints;
		List<SkillReq> skills;
		/** Items made per batch of materials (Spin Flax makes 5 bow strings); 0 means 1. */
		int makes;
		/** Set for gathering ("Chop", "Mine"): the facility is a resource node and the materials are tools. */
		String verb;

		int total(Req m, int batches)
		{
			return m.tool ? m.qty : m.qty * batches;
		}
	}

	static class SkillReq
	{
		/** Wiki skill name, e.g. "Crafting". */
		String skill;
		int level;
	}

	static class Drop
	{
		String npc;
		double rate;
		List<int[]> points;
		/** Monster combat level; 0 for unknown or not a monster (rocks, plants). */
		int combat;
		/** Set for a recommended farm ("wear a ring of wealth", "in the Abyss"): offered whatever its rate or level. */
		String tip;
	}

	/** What the plan needs to know about the player. The defaults (everything met) are for tests. */
	interface Account
	{
		default boolean questMet(QuestReq q)
		{
			return true;
		}

		/** Whether a diary task is still to do. */
		default boolean taskPending(TaskFlag f)
		{
			return true;
		}

		/** Real level of a skill by its wiki name, e.g. "Crafting". */
		default int level(String skill)
		{
			return 99;
		}

		default int combatLevel()
		{
			return 126;
		}

		/** Whether a stop may be routed to (false for the Wilderness when the player avoids it). */
		default boolean allowed(WorldPoint p)
		{
			return true;
		}
	}

	/** Shortest Path's Wilderness bounds (its WildernessChecker), as x, y, width, height. */
	private static final int[][] WILDERNESS = {{2944, 3525, 448, 448}, {2944, 9918, 518, 458}};
	/** Ferox Enclave and the strip south of the ditch: inside those bounds but safe. */
	private static final int[][] NOT_WILDERNESS = {{3123, 3622, 2, 10}, {3125, 3617, 16, 23}, {3138, 3636, 18, 10},
		{3141, 3625, 14, 11}, {3141, 3619, 7, 6}, {3158, 10022, 18, 23}, {2997, 3525, 34, 9}, {3005, 3534, 21, 10},
		{3000, 3534, 5, 5}, {3031, 3525, 2, 2}};

	static boolean inWilderness(WorldPoint p)
	{
		return in(p, WILDERNESS) && !in(p, NOT_WILDERNESS);
	}

	private static boolean in(WorldPoint p, int[][] areas)
	{
		for (int[] a : areas)
		{
			if (p.getX() >= a[0] && p.getX() < a[0] + a[2] && p.getY() >= a[1] && p.getY() < a[1] + a[3])
			{
				return true;
			}
		}
		return false;
	}

	/** A place to go, what to do there, and the items (id to quantity) to bring: Shortest Path detours via a bank for them. */
	@Value
	static class Target
	{
		WorldPoint point;
		String action;
		Map<Integer, Integer> bring;
	}

	@Value
	static class Line
	{
		String name;
		int have;
		int qty;
		boolean duringQuest;
		List<Integer> ids;
	}

	static final class Plan
	{
		final List<Line> lines = new ArrayList<>();
		final List<Target> targets = new ArrayList<>();
		/** Missing items with no place to route to: combine in inventory, bring coins, unknown source. */
		final List<String> notes = new ArrayList<>();
		/** Owned materials of the "Combine materials" notes, to highlight in the inventory. */
		final Set<Integer> combine = new HashSet<>();
		/** Stops left out because the account may not go there (the Wilderness). */
		int skipped;

		void add(Account account, Target t)
		{
			if (account.allowed(t.getPoint()))
			{
				targets.add(t);
			}
			else
			{
				skipped++;
			}
		}
	}

	Plan plan(String task, Map<Integer, Integer> have, Account account, boolean includeDuringQuest, boolean allowDrops, int dropOneIn)
	{
		Plan plan = new Plan();
		Task t = tasks.get(task);
		for (Req r : t == null ? Collections.<Req>emptyList() : t.items)
		{
			if (r.tasks != null && !r.tasks.isEmpty() && r.tasks.stream().noneMatch(account::taskPending))
			{
				continue; // only for diary tasks already done
			}
			int owned = count(r, have);
			plan.lines.add(new Line(r.name, owned, r.qty, r.duringQuest, r.ids));
			if (owned < r.qty && (includeDuringQuest || !r.duringQuest))
			{
				addTargets(r, r.qty - owned, have, account, 0, plan, allowDrops, dropOneIn);
			}
		}
		return plan;
	}

	static int count(Req r, Map<Integer, Integer> have)
	{
		return count(r.ids, have);
	}

	static int count(List<Integer> ids, Map<Integer, Integer> have)
	{
		return new LinkedHashSet<>(ids).stream().mapToInt(id -> have.getOrDefault(id, 0)).sum();
	}

	/**
	 * Spawns, unlocked shops and one recipe you have the levels for all go in the target set, so Shortest Path
	 * picks the nearest. Drops only when there is nothing else.
	 * ponytail: a recipe's later legs (other materials, the facility) aren't counted, so a near material can beat
	 * a slightly farther shop. Score by SP query cost if routes look silly.
	 */
	private void addTargets(Req r, int need, Map<Integer, Integer> have, Account account, int depth, Plan plan, boolean allowDrops, int dropOneIn)
	{
		if (r.ids.contains(ItemID.COINS))
		{
			plan.notes.add("Bring " + need + " coins");
			return;
		}
		List<Sources> srcs = r.ids.stream().map(id -> sources.get(String.valueOf(id)))
			.filter(Objects::nonNull).collect(Collectors.toList());
		int before = plan.targets.size();
		int skippedBefore = plan.skipped;

		for (Sources s : srcs)
		{
			for (int[] p : list(s.spawns))
			{
				plan.add(account, new Target(point(p), "Pick up " + r.name, Collections.emptyMap()));
			}
			for (Shop shop : list(s.shops))
			{
				if (!list(shop.quests).stream().allMatch(account::questMet))
				{
					continue; // locked until a quest is done (or started)
				}
				for (int[] p : list(shop.points))
				{
					plan.add(account, new Target(point(p), "Buy " + need + " x " + r.name + " at " + shop.name,
						Collections.singletonMap(ItemID.COINS, (int) Math.min(Integer.MAX_VALUE, (long) shop.price * need))));
				}
			}
		}
		boolean direct = plan.targets.size() > before;

		Recipe rec = depth >= MAX_RECIPE_DEPTH ? null : srcs.stream().flatMap(s -> list(s.recipes).stream())
			.filter(x -> x.facility == null || !list(x.facilityPoints).isEmpty())
			.filter(x -> list(x.skills).stream().allMatch(k -> account.level(k.skill) >= k.level))
			.findFirst().orElse(null);
		if (rec != null)
		{
			int batches = (need + Math.max(rec.makes, 1) - 1) / Math.max(rec.makes, 1);
			List<Req> missing = rec.materials.stream().filter(m -> rec.total(m, batches) > count(m, have)).collect(Collectors.toList());
			if (missing.isEmpty() && rec.facility == null)
			{
				plan.targets.subList(before, plan.targets.size()).clear(); // can be made right now: no trip
				plan.notes.add("Combine materials to make " + r.name);
				rec.materials.forEach(m -> m.ids.stream().filter(i -> have.getOrDefault(i, 0) > 0).forEach(plan.combine::add));
				return;
			}
			Plan into = new Plan();
			if (missing.isEmpty())
			{
				// Everything is owned, maybe only in the bank: have Shortest Path fetch it on the way.
				Map<Integer, Integer> bring = new LinkedHashMap<>();
				for (Req m : rec.materials)
				{
					int id = m.ids.stream().filter(i -> have.getOrDefault(i, 0) > 0).findFirst().orElse(m.ids.get(0));
					bring.merge(id, rec.total(m, batches), Integer::sum);
				}
				String materials = rec.materials.stream().map(m -> rec.total(m, batches) + " x " + m.name).collect(Collectors.joining(", "));
				String action = rec.verb == null ? "Make " + r.name + " at " + rec.facility + " (bring " + materials + ")"
					: rec.verb + " " + need + " x " + r.name + " at " + rec.facility + " (bring "
					+ rec.materials.stream().map(m -> m.name).collect(Collectors.joining(", ")) + ")";
				for (int[] p : list(rec.facilityPoints))
				{
					into.add(account, new Target(point(p), action, bring));
				}
			}
			for (Req m : missing)
			{
				addTargets(m, rec.total(m, batches) - count(m, have), have, account, depth + 1, into, allowDrops, dropOneIn);
			}
			if (!into.targets.isEmpty())
			{
				plan.targets.addAll(into.targets);
				if (!direct)
				{
					plan.notes.addAll(into.notes); // e.g. another material with no known source
				}
			}
			// A recipe that leads nowhere falls through to drops.
		}
		if (plan.targets.size() > before)
		{
			return;
		}

		if (allowDrops)
		{
			for (Sources s : srcs)
			{
				for (Drop d : list(s.drops))
				{
					if (d.tip == null && (d.rate * dropOneIn < 1 || d.combat > account.combatLevel()))
					{
						continue; // too rare, or stronger than you
					}
					String action = (d.combat > 0 ? "Kill " + d.npc + " (level " + d.combat + ") for " + r.name : "Get " + r.name + " from " + d.npc)
						+ (d.rate < 1 ? " (1/" + Math.round(1 / d.rate) + (d.tip == null ? "" : ", " + d.tip) + ")" : "");
					for (int[] p : list(d.points))
					{
						plan.add(account, new Target(point(p), action, Collections.emptyMap()));
					}
				}
			}
		}
		if (plan.targets.size() == before)
		{
			plan.notes.add((plan.skipped > skippedBefore ? "Only in the Wilderness: " : "No known source for ") + r.name);
		}
	}

	private static WorldPoint point(int[] p)
	{
		return new WorldPoint(p[0], p[1], p[2]);
	}

	private static <T> List<T> list(List<T> l)
	{
		return l == null ? Collections.emptyList() : l;
	}
}
