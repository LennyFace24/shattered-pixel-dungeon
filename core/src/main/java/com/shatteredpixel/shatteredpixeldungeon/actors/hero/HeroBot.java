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
import com.shatteredpixel.shatteredpixeldungeon.actors.buffs.Light;
import com.shatteredpixel.shatteredpixeldungeon.actors.mobs.Mob;
import com.shatteredpixel.shatteredpixeldungeon.items.Heap;
import com.shatteredpixel.shatteredpixeldungeon.items.potions.PotionOfHealing;
import com.shatteredpixel.shatteredpixeldungeon.levels.Level;
import com.shatteredpixel.shatteredpixeldungeon.messages.Messages;
import com.shatteredpixel.shatteredpixeldungeon.scenes.GameScene;
import com.shatteredpixel.shatteredpixeldungeon.utils.GLog;

/**
 * Plays a hero of the party on behalf of a computer, which is how a party is tried out before
 * there is anyone else around. Such a hero is ordered about just like one played at another
 * machine will be: by handing them a cell to go to, the same way a tap does for the player.
 */
public final class HeroBot {

	//how often a companion with nothing queued looks around and makes up their mind
	private static final float THINK_DELAY = 0.25f;

	//how far off an enemy is still worth going for, in steps
	private static final int HUNT_RANGE = 8;

	private static float delay;

	private HeroBot() {}

	/** Called every frame by the game scene, with the logic lock held. */
	public static void tick( float elapsed ) {
		if (Dungeon.level == null) return;

		delay -= elapsed;
		if (delay > 0) return;
		delay = THINK_DELAY;

		for (Hero hero : Party.others()) {
			if (hero.bot && hero.isAlive() && Party.isIdle( hero )) {
				decide( hero );
			}
		}
	}

	/** Adds a companion next to the player's own hero, the classes going round. False if there is no room or nobody to join. */
	public static boolean join() {
		Hero local = Party.local();
		if (local == null || !local.isAlive() || Party.isFull() || Dungeon.level == null) {
			return false;
		}

		Level level = Dungeon.level;
		final Hero bot = new Hero();
		bot.live();
		bot.bot = true;
		bot.pos = Dungeon.freeCellBeside( level, local.pos );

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
		Actor.add( bot );
		GameScene.addPartySprite( bot );

		GLog.i( Messages.get(HeroBot.class, "joined"), cls.title() );
		return true;
	}

	private static void decide( Hero hero ) {
		Dungeon.asHero( hero, () -> {
			Level level = Dungeon.level;
			level.updateFieldOfView( hero, hero.fieldOfView );

			Mob enemy = nearestEnemy( hero );
			Heap heap = level.heaps.get( hero.pos );

			boolean ordered;
			if (enemy != null && level.adjacent( hero.pos, enemy.pos )) {
				//never turns their back on an enemy right next to them
				ordered = hero.handle( enemy.pos );
			} else if (heal( hero )) {
				//drinking hands the turn on by itself, once its animation is over
				return;
			} else if (enemy != null) {
				ordered = hero.handle( enemy.pos );
			} else if (heap != null && heap.type == Heap.Type.HEAP) {
				ordered = hero.handle( hero.pos );
			} else {
				ordered = follow( hero );
			}

			if (ordered) hero.next();
		} );
	}

	//the closest enemy the hero can see, if there is one within hunting range
	private static Mob nearestEnemy( Hero hero ) {
		Mob nearest = null;
		int best = HUNT_RANGE;
		for (Mob mob : Dungeon.level.mobs) {
			if (!mob.isAlive() || mob.alignment != Char.Alignment.ENEMY) continue;
			if (mob.invisible > 0 || !hero.fieldOfView[mob.pos]) continue;
			int distance = Dungeon.level.distance( hero.pos, mob.pos );
			if (distance <= best) {
				best = distance;
				nearest = mob;
			}
		}
		return nearest;
	}

	//drinks a healing potion when down to half of their health or less and carrying one
	private static boolean heal( Hero hero ) {
		if (hero.HP * 2 >= hero.HT) return false;
		PotionOfHealing potion = hero.belongings.getItem( PotionOfHealing.class );
		if (potion == null) return false;
		hero.useItem( potion, potion.defaultAction() );
		return true;
	}

	//walks up to the player's own hero, unless already next to them or there is nowhere to stand
	private static boolean follow( Hero hero ) {
		Hero local = Party.local();
		if (local == null || Dungeon.level.adjacent( hero.pos, local.pos )) return false;
		int cell = Dungeon.freeCellBeside( Dungeon.level, local.pos );
		if (cell == local.pos || cell == hero.pos) return false;
		return hero.handle( cell );
	}
}
