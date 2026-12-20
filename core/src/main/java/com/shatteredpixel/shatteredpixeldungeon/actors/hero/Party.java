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

import com.shatteredpixel.shatteredpixeldungeon.actors.Actor;
import com.watabou.utils.Bundlable;
import com.watabou.utils.Bundle;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * All the heroes of one run. The first of them is the one played at this machine, the others are
 * everyone else in a multiplayer room, or a computer teammate. The list is read by the actor
 * thread and changed by the render thread, hence the list type.
 */
public final class Party {

	public static final int MAX_SIZE = 4;

	/** The key the party is stored under in a run: the hero in the lead, and all the others. */
	public static final String HERO = "hero";
	private static final String OTHERS = "others";

	private static final List<Hero> heroes = new CopyOnWriteArrayList<>();

	private Party() {}

	/** Forgets everyone and starts again with just the player's own hero. */
	public static void reset( Hero local ) {
		heroes.clear();
		if (local != null) heroes.add( local );
	}

	/** The hero played at this machine. Null before a run starts. */
	public static Hero local() {
		return heroes.isEmpty() ? null : heroes.get(0);
	}

	public static List<Hero> heroes() {
		return Collections.unmodifiableList( heroes );
	}

	/** Everyone but the player's own hero. */
	public static List<Hero> others() {
		ArrayList<Hero> others = new ArrayList<>( heroes );
		if (!others.isEmpty()) others.remove( 0 );
		return others;
	}

	public static boolean isFull() {
		return heroes.size() >= MAX_SIZE;
	}

	public static void add( Hero hero ) {
		if (hero != null && !heroes.contains( hero )) heroes.add( hero );
	}

	/** Puts a hero where the same hero was a moment ago, such as one read back from the host of a LAN room. */
	public static void replace( Hero was, Hero now ) {
		for (int i = 0; i < heroes.size(); i++) {
			if (heroes.get( i ) == was) {
				heroes.set( i, now );
				return;
			}
		}
		heroes.add( now );
	}

	/**
	 * The hero through whose eyes the floor is shown: the one played at this machine while
	 * they live, and after they fall, the first of the others who still stands.
	 */
	public static Hero viewer() {
		Hero local = local();
		if ( local != null && local.isAlive() ) return local;
		ArrayList<Hero> alive = alive();
		return alive.isEmpty() ? local : alive.get( 0 );
	}

	public static boolean anyAlive() {
		for (Hero hero : heroes) {
			if (hero.isAlive()) return true;
		}
		return false;
	}

	public static ArrayList<Hero> alive() {
		ArrayList<Hero> alive = new ArrayList<>();
		for (Hero hero : heroes) {
			if (hero.isAlive()) alive.add( hero );
		}
		return alive;
	}

	/** Whether a hero is standing around with nothing queued, so that the world needn't wait for them. */
	public static boolean isIdle( Actor actor ) {
		if (!(actor instanceof Hero)) return false;
		Hero hero = (Hero) actor;
		//a dead hero waits for nothing either
		return !hero.isAlive() || hero.ready && hero.curAction == null;
	}

	/** Whether every hero stands idle, which is when the world stands idle too. */
	public static boolean allIdle() {
		for (Hero hero : heroes) {
			if (!isIdle( hero )) return false;
		}
		return true;
	}

	/**
	 * Whether any hero still has something to do, so that the world has to go on for them. A hero
	 * who has ended their turn without asking for the next one is waiting on something, and is
	 * counted as having nothing to do until they ask.
	 */
	public static boolean anyBusy() {
		for (Hero hero : heroes) {
			if (!hero.isWaiting() && !isIdle( hero )) return true;
		}
		return false;
	}

	/** Moves heroes waiting for their players on to the given time, so that they never act in the past. */
	public static void catchUpIdle( float time ) {
		for (Hero hero : heroes) {
			if (isIdle( hero )) hero.catchUp( time );
		}
	}

	/** Whether a hero is held up on something that hasn't let them go on yet, see Actor.isHeldUp. */
	public static boolean anyHeldUp() {
		for (Hero hero : heroes) {
			if (hero.isHeldUp()) return true;
		}
		return false;
	}

	/** The whole party, with the player's own hero in the lead. */
	public static void storeInBundle( Bundle bundle ) {
		storeInBundle( bundle, local() );
	}

	/** The whole party with the given hero in the lead, whoever plays them. */
	public static void storeInBundle( Bundle bundle, Hero lead ) {
		ArrayList<Hero> others = new ArrayList<>();
		for (Hero hero : heroes) {
			if (hero != lead) others.add( hero );
		}
		bundle.put( HERO, lead );
		bundle.put( OTHERS, others );
	}

	public static void restoreFromBundle( Bundle bundle, Hero local ) {
		reset( local );
		//a run from before there was a party was saved alone
		if (!bundle.contains( OTHERS )) return;
		for (Bundlable saved : bundle.getCollection( OTHERS )) {
			if (saved instanceof Hero) add( (Hero) saved );
		}
	}
}
