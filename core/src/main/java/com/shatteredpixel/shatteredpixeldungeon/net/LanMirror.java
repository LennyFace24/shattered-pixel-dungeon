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
import com.shatteredpixel.shatteredpixeldungeon.QuickSlot;
import com.shatteredpixel.shatteredpixeldungeon.actors.Actor;
import com.shatteredpixel.shatteredpixeldungeon.actors.buffs.Light;
import com.shatteredpixel.shatteredpixeldungeon.actors.hero.Hero;
import com.shatteredpixel.shatteredpixeldungeon.actors.hero.Party;
import com.shatteredpixel.shatteredpixeldungeon.items.Item;
import com.shatteredpixel.shatteredpixeldungeon.levels.Level;
import com.shatteredpixel.shatteredpixeldungeon.messages.Messages;
import com.shatteredpixel.shatteredpixeldungeon.scenes.InterlevelScene;
import com.shatteredpixel.shatteredpixeldungeon.ui.GameLog;
import com.shatteredpixel.shatteredpixeldungeon.windows.WndMessage;
import com.watabou.noosa.Game;
import com.watabou.utils.Bundle;
import com.watabou.utils.PathFinder;
import org.json.JSONObject;

import java.io.IOException;
import java.util.List;

/**
 * The other players' side of a run that is played by everyone in the room: a picture of the
 * game that the host runs, brought up to date from what the host sends.
 *
 * Nothing here plays the game. There is no world going on of its own at this machine, and
 * nothing is ever saved: the game that goes on here would write over this player's own.
 *
 * Everything here runs on the render thread, except for what the inter-level scene's own
 * thread does while no game scene is around.
 */
public final class LanMirror {

	/** True while a run is going at the host that this machine is part of. */
	private static boolean active;

	/** The floor the host sent, waiting for the inter-level scene to read it. */
	private static JSONObject floor;

	private LanMirror() {}

	public static boolean active() {
		return active;
	}

	/** A message from the host's game. */
	public static void receive( JSONObject msg ) {
		String kind = msg.optString( NetProtocol.TYPE, "" );
		if ( LanCodec.LEVEL.equals( kind ) ) {
			enterLevel( msg );
		} else if ( LanCodec.NOTE.equals( kind ) && LanHost.NO_HERO.equals( msg.optString( LanCodec.REASON ) ) ) {
			noHero();
		}
	}

	/** The host entered a floor, and so does this machine. */
	private static void enterLevel( JSONObject msg ) {
		if ( !msg.has( LanCodec.GAME ) || !msg.has( LanCodec.FLOOR ) ) return;

		floor = msg;
		active = true;
		//what the scene in between shows while the floor is being read
		Dungeon.depth = msg.optInt( LanCodec.DEPTH, Dungeon.depth );
		Dungeon.branch = msg.optInt( LanCodec.BRANCH, Dungeon.branch );
		Dungeon.seed = msg.optLong( LanCodec.SEED, Dungeon.seed );

		InterlevelScene.mode = InterlevelScene.Mode.MIRROR;
		Game.switchScene( InterlevelScene.class );
	}

	/** Nobody in the host's game is this player, so there is nothing for them to see here. */
	private static void noHero() {
		active = false;
		floor = null;
		Lan.leave();
		Lan.showWindow( new WndMessage( Messages.get( LanMirror.class, "no_hero" ) ) );
	}

	/**
	 * Reads the floor and the run around it back from what the host sent. Runs on the
	 * inter-level scene's own thread, while no game scene is around.
	 */
	public static void load() throws IOException {
		JSONObject msg = floor;
		floor = null;
		if ( msg == null ) return;

		//the log is the host's to write, and starts over with the floor as it does for them
		GameLog.wipe();

		Bundle game = LanCodec.unzip( msg.getString( LanCodec.GAME ) );
		//the badges of a run are the host's to earn, not this machine's
		game.remove( "badges" );
		Dungeon.restoreGame( game, true );

		Level level = Dungeon.restoreLevel( LanCodec.unzip( msg.getString( LanCodec.FLOOR ) ) );
		PathFinder.setMapSize( level.width(), level.height() );
		Dungeon.level = level;
		Actor.init();

		//everyone looks around from where the host has them standing
		for ( Hero hero : Party.heroes() ) {
			Light light = hero.buff( Light.class );
			hero.viewDistance = light == null ? level.viewDistance : Math.max( Light.DISTANCE, level.viewDistance );
		}
		Dungeon.observe();

		defaultQuickslots();
	}

	/**
	 * Puts the player's own hero's gear in the quickslots the way a run of their class starts
	 * out. The quickslots are each player's own, so they aren't anybody's to send along.
	 */
	private static void defaultQuickslots() {
		Hero own = Dungeon.hero;
		//a throwaway hero of the same class shows which of their things go where
		Hero spare = new Hero();
		spare.live();
		Dungeon.asHero( spare, () -> own.heroClass.initHero( spare ) );

		Item[] slots = new Item[QuickSlot.SIZE];
		for ( int i = 0; i < slots.length; i++ ) slots[i] = Dungeon.quickslot.getItem( i );

		Dungeon.quickslot.reset();
		for ( int i = 0; i < slots.length; i++ ) {
			if ( slots[i] == null ) continue;
			//the hero's own one of that kind, wherever the host's game has put it by now
			List<? extends Item> mine = own.belongings.getAllItems( slots[i].getClass() );
			if ( !mine.isEmpty() ) Dungeon.quickslot.setSlot( i, mine.get( 0 ) );
		}
	}

	/** The run is over, or the room is gone. */
	public static void end() {
		active = false;
		floor = null;
	}
}
