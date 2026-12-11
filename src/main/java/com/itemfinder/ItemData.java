package com.itemfinder;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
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
	}

	static final class Plan
	{
		final List<Line> lines = new ArrayList<>();
		final List<Target> targets = new ArrayList<>();
		/** Missing items with no place to route to: combine in inventory, bring coins, unknown source. */
		final List<String> notes = new ArrayList<>();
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
			plan.lines.add(new Line(r.name, owned, r.qty, r.duringQuest));
			if (owned < r.qty && (includeDuringQuest || !r.duringQuest))
			{
				addTargets(r, r.qty - owned, have, account, 0, plan, allowDrops, dropOneIn);
			}
		}
		return plan;
	}

	static int count(Req r, Map<Integer, Integer> have)
	{
		return new LinkedHashSet<>(r.ids).stream().mapToInt(id -> have.getOrDefault(id, 0)).sum();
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

		for (Sources s : srcs)
		{
			for (int[] p : list(s.spawns))
			{
				plan.targets.add(new Target(point(p), "Pick up " + r.name, Collections.emptyMap()));
			}
			for (Shop shop : list(s.shops))
			{
				if (!list(shop.quests).stream().allMatch(account::questMet))
				{
					continue; // locked until a quest is done (or started)
				}
				for (int[] p : list(shop.points))
				{
					plan.targets.add(new Target(point(p), "Buy " + need + " x " + r.name + " at " + shop.name,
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
			List<Req> missing = rec.materials.stream().filter(m -> m.qty * batches > count(m, have)).collect(Collectors.toList());
			if (missing.isEmpty() && rec.facility == null)
			{
				plan.targets.subList(before, plan.targets.size()).clear(); // can be made right now: no trip
				plan.notes.add("Combine materials to make " + r.name);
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
					bring.merge(id, m.qty * batches, Integer::sum);
				}
				String materials = rec.materials.stream().map(m -> m.qty * batches + " x " + m.name).collect(Collectors.joining(", "));
				for (int[] p : list(rec.facilityPoints))
				{
					into.targets.add(new Target(point(p), "Make " + r.name + " at " + rec.facility + " (bring " + materials + ")", bring));
				}
			}
			for (Req m : missing)
			{
				addTargets(m, m.qty * batches - count(m, have), have, account, depth + 1, into, allowDrops, dropOneIn);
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
					if (d.rate * dropOneIn < 1 || d.combat > account.combatLevel())
					{
						continue; // too rare, or stronger than you
					}
					String action = (d.combat > 0 ? "Kill " + d.npc + " (level " + d.combat + ") for " + r.name : "Get " + r.name + " from " + d.npc)
						+ (d.rate < 1 ? " (1/" + Math.round(1 / d.rate) + ")" : "");
					for (int[] p : list(d.points))
					{
						plan.targets.add(new Target(point(p), action, Collections.emptyMap()));
					}
				}
			}
		}
		if (plan.targets.size() == before)
		{
			plan.notes.add("No known source for " + r.name);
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
