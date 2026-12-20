/*
 * Pixel Dungeon
 * Copyright (C) 2012-2015 Oleg Dolya
 *
 * Shattered Pixel Dungeon
 * Copyright (C) 2014-2026 Evan Debenham
 *
 * LAN multiplayer code
 * Copyright (C) 2026 lennyface
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>
 */

package com.shatteredpixel.shatteredpixeldungeon.actors.hero;

import com.shatteredpixel.shatteredpixeldungeon.Dungeon;
import com.shatteredpixel.shatteredpixeldungeon.actors.Actor;
import com.shatteredpixel.shatteredpixeldungeon.actors.Char;
import com.shatteredpixel.shatteredpixeldungeon.actors.buffs.Hunger;
import com.shatteredpixel.shatteredpixeldungeon.actors.buffs.Light;
import com.shatteredpixel.shatteredpixeldungeon.actors.mobs.Mob;
import com.shatteredpixel.shatteredpixeldungeon.items.Heap;
import com.shatteredpixel.shatteredpixeldungeon.items.Item;
import com.shatteredpixel.shatteredpixeldungeon.items.food.Food;
import com.shatteredpixel.shatteredpixeldungeon.items.food.MysteryMeat;
import com.shatteredpixel.shatteredpixeldungeon.items.potions.PotionOfHealing;
import com.shatteredpixel.shatteredpixeldungeon.levels.Level;
import com.shatteredpixel.shatteredpixeldungeon.levels.Terrain;
import com.shatteredpixel.shatteredpixeldungeon.levels.traps.Trap;
import com.shatteredpixel.shatteredpixeldungeon.messages.Messages;
import com.shatteredpixel.shatteredpixeldungeon.net.Lan;
import com.shatteredpixel.shatteredpixeldungeon.scenes.GameScene;
import com.shatteredpixel.shatteredpixeldungeon.utils.GLog;
import com.watabou.utils.PathFinder;
import com.watabou.utils.Random;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;

/**
 * Plays a hero of the party on behalf of a computer, which is how a party is tried out before
 * there is anyone else around. Such a hero is ordered about just like one played at another
 * machine will be: by handing them a cell to go to, the same way a tap does for the player.
 *
 * A companion plays by themselves. Every quarter of a second in which they have nothing queued
 * they look around and make up their mind: they fight what they can see, pick up what they find
 * and go looking around the level, and only come back to the player's own hero when they have
 * strayed too far from them, or while that hero rests.
 */
public final class HeroBot {

	//how often a companion with nothing queued looks around and makes up their mind
	private static final float THINK_DELAY = 0.25f;

	//how far off, in steps along a way they would walk, an enemy still is worth going for
	private static final int HUNT_RANGE = 8;

	//the same for something lying around that is worth a look
	private static final int LOOT_RANGE = 10;

	//how far off a companion goes looking around on their own, and from which distance to the
	//player's own hero they turn back to them
	private static final int EXPLORE_RANGE = 10;
	private static final int RETURN_RANGE = 14;

	//for how long, in seconds, a target that got a companion nowhere is left alone
	private static final float GIVE_UP_FOR = 5f;

	//below this share of their health a companion backs off from a fight they needn't take
	private static final float BOLD_UNTIL = 0.34f;

	private static float delay;

	//what each companion is after right now
	private static final IdentityHashMap<Hero, Plan> plans = new IdentityHashMap<>();

	private HeroBot() {}

	/** Called every frame by the game scene, with the logic lock held. */
	public static void tick( float elapsed ) {
		//where there is only a picture of the game, the host's machine does all the thinking
		if (Dungeon.level == null || Lan.mirroring()) return;

		delay -= elapsed;
		if (delay > 0) return;
		delay = THINK_DELAY;

		List<Hero> heroes = Party.heroes();
		for (int i = 1; i < heroes.size(); i++) {
			Hero hero = heroes.get( i );
			Plan plan = plan( hero );
			plan.pass( THINK_DELAY );
			if (hero.bot && hero.isAlive() && Party.isIdle( hero )) decide( hero, plan );
		}
	}

	/** Adds a companion next to the player's own hero, the classes going round. False if there is no room or nobody to join. */
	public static boolean join() {
		Hero local = Party.local();
		if (local == null || !local.isAlive() || Party.isFull() || Dungeon.level == null) {
			return false;
		}

		Level level = Dungeon.level;
		int cell = Dungeon.freeCellBeside( level, local.pos );
		if (cell == local.pos) return false;

		final Hero bot = new Hero();
		bot.live();
		bot.bot = true;
		bot.pos = cell;

		HeroClass[] classes = HeroClass.values();
		//the classes go round, starting with the one after the player's own
		final HeroClass cls = classes[(local.heroClass.ordinal() + 1 + Party.others().size()) % classes.length];

		//the class setup hands out starting gear, which takes the place of matching quickslot
		//placeholders, and the quickslots are the player's own
		Dungeon.asHero( bot, () -> Dungeon.keepQuickslots( () -> cls.initHero( bot ) ) );

		Light light = bot.buff( Light.class );
		bot.viewDistance = light == null ? level.viewDistance : Math.max( Light.DISTANCE, level.viewDistance );
		bot.fieldOfView = new boolean[level.length()];
		level.updateFieldOfView( bot, bot.fieldOfView );
		bot.ready = true;

		Party.add( bot );
		plans.keySet().retainAll( Party.heroes() );
		Actor.add( bot );
		GameScene.addPartySprite( bot );

		GLog.i( Messages.get(HeroBot.class, "joined"), cls.title() );
		return true;
	}

	//a trap a companion can see and would rather not step on, which is also what keeps their
	//own walking, in Hero.getCloser, away from it
	static boolean isTrap( int cell ) {
		Trap trap = Dungeon.level.traps.get( cell );
		return trap != null && trap.visible && trap.active;
	}

	private static Plan plan( Hero hero ) {
		Plan plan = plans.get( hero );
		if (plan == null) plans.put( hero, plan = new Plan() );
		return plan;
	}

	private static void decide( final Hero hero, final Plan plan ) {
		//a target that got them nowhere is left alone for a while
		if (plan.gotNowhere( hero.pos, Dungeon.depth )) plan.giveUp();

		Dungeon.asHero( hero, () -> {
			Level level = Dungeon.level;
			level.updateFieldOfView( hero, hero.fieldOfView );
			//how far everything is by a way the hero would walk
			PathFinder.buildDistanceMap( hero.pos, walkable( hero ) );

			Hero local = Party.local();
			boolean guarding = local != null && local.isAlive() && local.resting;
			Mob enemy = nearestEnemy( hero, plan, guarding ? local : null );
			Mob beside = adjacentEnemy( hero );

			if (heal( hero, 4 )) {
				//down to a quarter of their health, they drink first, whatever is next to them
				plan.askNothing();
			} else if (beside != null && attack( hero, plan, beside )) {
				//never turns their back on an enemy right next to them
			} else if (heal( hero, 2 ) || eat( hero )) {
				//drinking and eating hand the turn on by themselves, once the animation is over
				plan.askNothing();
			} else if (enemy != null && hero.HP >= hero.HT * BOLD_UNTIL) {
				attack( hero, plan, enemy );
			} else if (enemy != null) {
				//too weak for a fight they needn't take
				backOff( hero, plan, enemy.pos );
			} else if (beside != null) {
				//one they can't get at, so away from it
				backOff( hero, plan, beside.pos );
			} else if (guarding) {
				//the player's own hero rests, so the companion keeps close and to themselves
				standBeside( hero, plan, local );
			} else if (strayed( level, hero, local ) && standBeside( hero, plan, local )) {
				//too far from the player's own hero, so back to them first
			} else if (!loot( hero, plan )) {
				explore( hero, plan, local );
			}
		} );
	}

	//whether the companion has wandered off further from the player's own hero than they should
	private static boolean strayed( Level level, Hero hero, Hero local ) {
		return local != null && local.isAlive() && level.distance( hero.pos, local.pos ) > RETURN_RANGE;
	}

	//hands the hero a cell the way a tap would, unless it is a target given up on for now.
	//True if that set the hero going
	private static boolean order( Hero hero, Plan plan, int cell, String target ) {
		if (plan.isLeftAlone( target )) return false;
		if (!hero.handle( cell )) return false;
		plan.take( target, hero.pos, Dungeon.depth );
		hero.next();
		return true;
	}

	private static boolean attack( Hero hero, Plan plan, Mob enemy ) {
		if (!order( hero, plan, enemy.pos, "enemy " + enemy.id() )) return false;
		//hitting out where they stand isn't going anywhere, so it is no sign of getting nowhere
		if (Dungeon.level.adjacent( hero.pos, enemy.pos )) plan.askNothing();
		return true;
	}

	//the closest enemy the hero can see and get at, unless it is best left alone: it is far off
	//while the player's own hero rests, or it is one the hero has given up on for now
	private static Mob nearestEnemy( Hero hero, Plan plan, Hero resting ) {
		Mob nearest = null;
		int best = HUNT_RANGE;
		for (Mob mob : Dungeon.level.mobs) {
			if (!isEnemy( mob ) || !hero.fieldOfView[mob.pos]) continue;
			//a fight away from a resting hero would only bring it to them
			if (resting != null && Dungeon.level.distance( resting.pos, mob.pos ) > 2) continue;
			if (plan.isLeftAlone( "enemy ", mob.id() )) continue;
			int steps = PathFinder.distance[mob.pos];
			if (steps > best) continue;
			best = steps;
			nearest = mob;
		}
		return nearest;
	}

	//an enemy right next to the hero, whoever it is
	private static Mob adjacentEnemy( Hero hero ) {
		for (Mob mob : Dungeon.level.mobs) {
			if (isEnemy( mob ) && hero.fieldOfView[mob.pos]
					&& Dungeon.level.adjacent( hero.pos, mob.pos )) return mob;
		}
		return null;
	}

	private static boolean isEnemy( Char ch ) {
		return ch.isAlive() && ch.alignment == Char.Alignment.ENEMY && ch.invisible == 0;
	}

	//too weak for a fight they needn't take: one step back from it, if there is anywhere to go
	private static boolean backOff( Hero hero, Plan plan, int from ) {
		int step = PathFinder.getStepBack( hero.pos, from, 8, walkable( hero ), true );
		return step != -1 && order( hero, plan, step, "away" );
	}

	//drinks a healing potion when down to the given share of their health, or less, and carrying one
	private static boolean heal( Hero hero, int share ) {
		if (hero.HP * share >= hero.HT) return false;
		PotionOfHealing potion = hero.belongings.getItem( PotionOfHealing.class );
		if (potion == null) return false;
		hero.useItem( potion, potion.defaultAction() );
		return true;
	}

	//eats when hungry and carrying something that can be eaten as it is
	private static boolean eat( Hero hero ) {
		Hunger hunger = hero.buff( Hunger.class );
		if (hunger == null || hunger.hunger() < Hunger.HUNGRY) return false;
		for (Item item : hero.belongings) {
			if (item instanceof Food && !(item instanceof MysteryMeat)) {
				hero.useItem( item, item.defaultAction() );
				return true;
			}
		}
		return false;
	}

	//the closest thing worth a look that the hero can see
	private static boolean loot( Hero hero, Plan plan ) {
		Heap nearest = null;
		int best = LOOT_RANGE;
		for (Heap heap : Dungeon.level.heaps.valueList()) {
			if (!worthOpening( heap ) || !hero.fieldOfView[heap.pos]) continue;
			if (plan.isLeftAlone( "heap ", heap.pos )) continue;
			int steps = PathFinder.distance[heap.pos];
			if (steps > best) continue;
			best = steps;
			nearest = heap;
		}
		if (nearest == null || !order( hero, plan, nearest.pos, "heap " + nearest.pos )) return false;
		//picking up what they stand on isn't going anywhere either
		if (nearest.pos == hero.pos) plan.askNothing();
		return true;
	}

	//shops are paid for, not looted, and locked chests would take a key the player may have
	//plans of their own for
	private static boolean worthOpening( Heap heap ) {
		switch (heap.type) {
			case HEAP:
			case CHEST:
			case TOMB:
			case SKELETON:
			case REMAINS:
				return true;
			default:
				return false;
		}
	}

	//goes looking around: one of the closest cells they know of that border on somewhere nobody
	//has seen yet, or, if the level holds no such place anymore, next to the player's own hero
	private static boolean explore( Hero hero, Plan plan, Hero local ) {
		Level level = Dungeon.level;
		ArrayList<Integer> choices = new ArrayList<>();
		int best = EXPLORE_RANGE + 1;
		for (int cell = 0; cell < level.length(); cell++) {
			int steps = PathFinder.distance[cell];
			if (steps > best || !isFrontier( cell ) || plan.isLeftAlone( "cell ", cell )) continue;
			if (steps < best) {
				best = steps;
				choices.clear();
			}
			choices.add( cell );
		}
		if (choices.isEmpty()) return standBeside( hero, plan, local );
		//any one of the equally close ones will do
		int cell = choices.get( Random.Int( choices.size() ) );
		return order( hero, plan, cell, "cell " + cell );
	}

	//a cell to stand on that borders on somewhere nobody has seen yet, so that going there shows it
	private static boolean isFrontier( int cell ) {
		if (!freeStanding( cell )) return false;
		Level level = Dungeon.level;
		for (int i : PathFinder.NEIGHBOURS8) {
			int neighbour = cell + i;
			if (neighbour < 0 || neighbour >= level.length()) continue;
			//walls are no reason to go anywhere, there is nothing more to see of them
			if (!(level.visited[neighbour] || level.mapped[neighbour]) && level.passable[neighbour]) return true;
		}
		return false;
	}

	//walks up to the player's own hero, unless already next to them or there is nowhere to stand
	private static boolean standBeside( Hero hero, Plan plan, Hero local ) {
		Level level = Dungeon.level;
		if (local == null || !local.isAlive() || level.adjacent( hero.pos, local.pos )) return false;

		int best = -1;
		int bestSteps = Integer.MAX_VALUE;
		for (int dx = -2; dx <= 2; dx++) {
			for (int dy = -2; dy <= 2; dy++) {
				int cell = local.pos + dx + dy * level.width();
				if (cell < 0 || cell >= level.length() || !freeStanding( cell )) continue;
				if (plan.isLeftAlone( "beside ", cell )) continue;
				int steps = PathFinder.distance[cell];
				if (steps < bestSteps) {
					bestSteps = steps;
					best = cell;
				}
			}
		}
		return best != -1 && order( hero, plan, best, "beside " + best );
	}

	//a cell anyone would be told to walk to: it can be walked on, nothing and nobody is on it,
	//and it is nothing in particular, neither a chasm edge, a well, a pot, a trap, nor a way out
	private static boolean freeStanding( int cell ) {
		Level level = Dungeon.level;
		return cell >= 0 && cell < level.length()
				&& level.passable[cell] && !level.avoid[cell] && !level.pit[cell] && !isTrap( cell )
				&& (level.visited[cell] || level.mapped[cell])
				&& level.map[cell] != Terrain.ALCHEMY
				&& level.getTransition( cell ) == null
				&& level.heaps.get( cell ) == null
				&& Actor.findChar( cell ) == null;
	}

	//the cells the hero would walk through as far as anyone knows, no chasms and no traps in sight
	private static boolean[] walkable( Hero hero ) {
		Level level = Dungeon.level;
		boolean[] passable = new boolean[level.length()];
		for (int i = 0; i < passable.length; i++) {
			passable[i] = level.passable[i] && (level.visited[i] || level.mapped[i])
					&& !level.pit[i] && !isTrap( i );
		}
		passable[hero.pos] = true;
		return passable;
	}

	/**
	 * What a companion last asked for, so that they can tell when it got them nowhere: they are
	 * still where they were when it was asked. Such a target is left alone for a while, so that
	 * they look for something else rather than run into the same wall forever.
	 */
	static final class Plan {
		private String target = "";
		private int askedAt = -1;
		private int askedOn = 0;
		private String givenUp = "";
		private float leftAlone = 0f;

		/** Lets the time pass for a target that was given up on. */
		void pass( float seconds ) {
			leftAlone = Math.max( 0, leftAlone - seconds );
		}

		/** Whether the companion still stands where they were when the target was given out. */
		boolean gotNowhere( int pos, int depth ) {
			return !target.isEmpty() && pos == askedAt && depth == askedOn;
		}

		/** Gives the target up, to be left alone for a while. */
		void giveUp() {
			givenUp = target;
			leftAlone = GIVE_UP_FOR;
			target = "";
		}

		boolean isLeftAlone( String candidate ) {
			return leftAlone > 0 && givenUp.equals( candidate );
		}

		//the same, for a target that is something at a place, which spares the string most of the time
		boolean isLeftAlone( String kind, int place ) {
			return leftAlone > 0 && givenUp.equals( kind + place );
		}

		void take( String candidate, int pos, int depth ) {
			target = candidate;
			askedAt = pos;
			askedOn = depth;
		}

		/** The companion got busy with something that is no order to go anywhere. */
		void askNothing() {
			target = "";
		}
	}
}
