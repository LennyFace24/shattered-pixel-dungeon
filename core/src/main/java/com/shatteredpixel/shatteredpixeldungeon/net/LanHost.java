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

package com.shatteredpixel.shatteredpixeldungeon.net;

import com.shatteredpixel.shatteredpixeldungeon.Dungeon;
import com.shatteredpixel.shatteredpixeldungeon.actors.Actor;
import com.shatteredpixel.shatteredpixeldungeon.actors.buffs.Light;
import com.shatteredpixel.shatteredpixeldungeon.actors.hero.Hero;
import com.shatteredpixel.shatteredpixeldungeon.actors.hero.HeroClass;
import com.shatteredpixel.shatteredpixeldungeon.actors.hero.Party;
import com.shatteredpixel.shatteredpixeldungeon.levels.Level;
import com.shatteredpixel.shatteredpixeldungeon.messages.Messages;
import com.shatteredpixel.shatteredpixeldungeon.scenes.GameScene;
import com.shatteredpixel.shatteredpixeldungeon.utils.GLog;
import com.watabou.utils.Bundle;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;

/**
 * The host's side of a run that is played by everyone in the room. The game runs here and
 * nowhere else: the other players only send orders, and what they see of the world is what
 * goes out from here.
 *
 * Everything here runs on the render thread under the logic lock, as the game does.
 */
public final class LanHost {

	/** Why a player who got no hero got none. */
	public static final String NO_HERO = "no_hero";

	/** The player behind each hero, with the host's own hero and computer teammates left out. */
	private static final IdentityHashMap<Hero, Integer> owners = new IdentityHashMap<>();

	/** The hero classes of the run, by player id. */
	private static final HashMap<Integer, HeroClass> classes = new HashMap<>();

	/** Whoever was in the room when the run began, and so gets a hero on its first floor. */
	private static final ArrayList<Integer> waiting = new ArrayList<>();

	/** True from when the host begins the run until they leave it. */
	private static boolean active;
	/** Whether the first floor has been reached, which is where everyone gets their hero. */
	private static boolean heroesGiven;

	private LanHost() {}

	public static boolean active() {
		return active;
	}

	// **********************
	// *** Beginning ***
	// **********************

	/**
	 * The host is beginning the run. Everyone's hero is settled now, and the room is closed
	 * to anyone else. Returns the class the host's own hero plays.
	 */
	public static HeroClass begin() {
		owners.clear();
		classes.clear();
		waiting.clear();
		heroesGiven = false;
		active = true;
		//from here on nobody else is let in, so that the heroes can be handed out
		Net.start();

		ArrayList<Net.Player> players = new ArrayList<>( Net.players() );
		assign( players, classes );
		for ( Net.Player player : players ) {
			waiting.add( player.id );
		}

		HeroClass own = classes.get( Net.HOST_ID );
		return own != null ? own : HeroClass.WARRIOR;
	}

	/**
	 * Gives everyone in the room a hero. Whoever picked one in the lobby keeps theirs, and the
	 * rest get the next class that nobody else has, going round from just after the host's own.
	 */
	public static void assign( List<Net.Player> players, HashMap<Integer, HeroClass> into ) {
		HeroClass[] all = HeroClass.values();
		boolean[] taken = new boolean[all.length];

		into.clear();
		for ( Net.Player player : players ) {
			HeroClass cls = picked( player.cls );
			if ( cls != null ) {
				into.put( player.id, cls );
				taken[cls.ordinal()] = true;
			}
		}

		int free = all.length;
		for ( boolean t : taken ) {
			if ( t ) free--;
		}

		int next = into.containsKey( Net.HOST_ID ) ? ( into.get( Net.HOST_ID ).ordinal() + 1 ) % all.length : 0;
		for ( Net.Player player : players ) {
			if ( into.containsKey( player.id ) ) continue;
			if ( free == 0 ) break;
			while ( taken[next] ) next = ( next + 1 ) % all.length;
			taken[next] = true;
			free--;
			into.put( player.id, all[next] );
			next = ( next + 1 ) % all.length;
		}
	}

	/** The class a player picked in the lobby, by its name, or null if it isn't one. */
	private static HeroClass picked( String name ) {
		for ( HeroClass cls : HeroClass.values() ) {
			if ( cls.name().equals( name ) ) return cls;
		}
		return null;
	}

	/** The run is over for the host, or the room is gone. */
	public static void end() {
		active = false;
		heroesGiven = false;
		owners.clear();
		classes.clear();
		waiting.clear();
	}

	// **********************
	// *** Floors ***
	// **********************

	/**
	 * A floor is on screen at the host: on the first one everyone is given their hero, and
	 * then everyone else is told what the floor is like.
	 */
	public static void enteredLevel() {
		if ( !active || !Net.isHost() || Dungeon.level == null || Party.local() == null ) return;

		if ( !heroesGiven ) {
			heroesGiven = true;
			giveHeroes();
		}
		sendLevel();
	}

	private static void giveHeroes() {
		Hero local = Party.local();
		Level level = Dungeon.level;

		for ( int id : waiting ) {
			if ( id == Net.HOST_ID ) continue;

			HeroClass cls = classes.get( id );
			int cell = Party.isFull() ? -1 : Dungeon.freeCellBeside( level, local.pos );
			//with no room next to the player's own hero, anywhere will do
			if ( cell == local.pos ) cell = level.randomRespawnCell( null );
			if ( cls == null || cell < 0 ) {
				Net.sendGame( id, LanCodec.msg( LanCodec.NOTE ).put( LanCodec.REASON, NO_HERO ) );
				continue;
			}

			Hero hero = new Hero();
			hero.live();
			hero.pos = cell;
			//the starting gear mustn't push the player's own things out of the quickslots
			Dungeon.asHero( hero, () -> Dungeon.keepQuickslots( () -> cls.initHero( hero ) ) );

			Light light = hero.buff( Light.class );
			hero.viewDistance = light == null ? level.viewDistance : Math.max( Light.DISTANCE, level.viewDistance );
			hero.fieldOfView = new boolean[level.length()];
			level.updateFieldOfView( hero, hero.fieldOfView );
			hero.ready = true;

			Party.add( hero );
			Actor.add( hero );
			GameScene.addPartySprite( hero );
			owners.put( hero, id );

			GLog.i( Messages.get( LanHost.class, "joined", Lan.playerName( id ), cls.title() ) );
		}
	}

	/** Tells everyone else what the floor is like, with the run around it and their own hero in the lead. */
	private static void sendLevel() {
		String floor = LanCodec.zip( Dungeon.levelBundle() );

		for ( Net.Player player : Net.players() ) {
			if ( player.id == Net.HOST_ID ) continue;

			Hero own = heroOf( player.id );
			if ( own == null ) continue;

			Bundle game = Dungeon.gameBundle();
			Party.storeInBundle( game, own );

			JSONObject msg = LanCodec.msg( LanCodec.LEVEL )
					.put( LanCodec.DEPTH, Dungeon.depth )
					.put( LanCodec.BRANCH, Dungeon.branch )
					.put( LanCodec.SEED, Dungeon.seed )
					.put( LanCodec.GAME, LanCodec.zip( game ) )
					.put( LanCodec.FLOOR, floor );
			Net.sendGame( player.id, msg );
		}
	}

	/** The hero a player plays, if they were given one. */
	private static Hero heroOf( int id ) {
		for ( HashMap.Entry<Hero, Integer> owner : owners.entrySet() ) {
			if ( owner.getValue() == id ) return owner.getKey();
		}
		return null;
	}
}
