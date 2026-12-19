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
import com.shatteredpixel.shatteredpixeldungeon.GamesInProgress;
import com.shatteredpixel.shatteredpixeldungeon.SPDSettings;
import com.shatteredpixel.shatteredpixeldungeon.ShatteredPixelDungeon;
import com.shatteredpixel.shatteredpixeldungeon.actors.hero.HeroClass;
import com.shatteredpixel.shatteredpixeldungeon.messages.Messages;
import com.shatteredpixel.shatteredpixeldungeon.scenes.GameScene;
import com.shatteredpixel.shatteredpixeldungeon.scenes.HeroSelectScene;
import com.shatteredpixel.shatteredpixeldungeon.scenes.InterlevelScene;
import com.shatteredpixel.shatteredpixeldungeon.scenes.TitleScene;
import com.shatteredpixel.shatteredpixeldungeon.sprites.RemoteHeroSprite;
import com.shatteredpixel.shatteredpixeldungeon.ui.ActionIndicator;
import com.shatteredpixel.shatteredpixeldungeon.ui.Window;
import com.shatteredpixel.shatteredpixeldungeon.utils.DungeonSeed;
import com.shatteredpixel.shatteredpixeldungeon.utils.GLog;
import com.shatteredpixel.shatteredpixeldungeon.windows.WndLan;
import com.shatteredpixel.shatteredpixeldungeon.windows.WndMessage;
import com.watabou.noosa.Game;
import com.watabou.noosa.Scene;
import com.watabou.utils.Callback;
import com.watabou.utils.PlatformSupport;

import java.util.ArrayList;
import java.util.HashMap;

/**
 * Connects the LAN room to the game: the room's shared seed, the chat log, and where the
 * other players appear on the map. Everything here runs on the render thread, except for
 * the methods that say otherwise.
 */
public class Lan implements Net.Listener {

	private static final Lan INSTANCE = new Lan();

	private static final int MAX_CHAT_LINES = 50;

	/** The other players in the room, by id. */
	private static final HashMap<Integer, Net.Player> remotes = new HashMap<>();
	/** Sprites for the players who are on this floor, by id. */
	private static final HashMap<Integer, RemoteHeroSprite> sprites = new HashMap<>();

	private static final ArrayList<String> chat = new ArrayList<>();

	/** The player's own seed setting, put back when the room ends. */
	private static String ownSeed;

	/** The last address that was joined, offered again the next time. */
	private static String lastAddress = "";

	/** The port this player is hosting on, or 0 if they aren't. */
	private static int hostPort;

	/** A hero class to start a run with as soon as the room is entered, see launchFromCommandLine. */
	private static String autoStart;

	/** Why the last attempt to enter a room failed, and why the last room ended. */
	private static String lastReject;
	private static String lastLost;

	private Lan() {}

	/** Starts delivering room events to the game. Call once at startup, on the render thread. */
	public static void init() {
		Net.setListener( INSTANCE );
	}

	// **********************
	// *** Queries ***
	// **********************

	public static boolean active() {
		return Net.active();
	}

	public static int hostPort() {
		return hostPort;
	}

	public static String lastAddress() {
		return lastAddress;
	}

	public static String lastReject() {
		return lastReject;
	}

	public static String lastLost() {
		return lastLost;
	}

	/** A copy of the chat log, oldest first. */
	public static ArrayList<String> chat() {
		return new ArrayList<>( chat );
	}

	public static String playerName( int id ) {
		return Messages.get( Lan.class, "player", id );
	}

	// **********************
	// *** Actions ***
	// **********************

	/** Opens a room on the given port, with a fresh dungeon seed for everyone in it. */
	public static boolean host( int port ) {
		if ( !Net.host( port, "", Game.versionCode,
				DungeonSeed.convertToCode( DungeonSeed.randomSeed() ) ) ) return false;
		hostPort = port;
		return true;
	}

	public static boolean join( String address ) {
		if ( !Net.join( address, "", Game.versionCode ) ) return false;
		lastAddress = address;
		return true;
	}

	public static void leave() {
		Net.leave();
		roomEnded();
	}

	/** Starts a new run in the room's dungeon, after letting this player pick a hero. */
	public static void startGame() {
		if ( !Net.active() ) return;

		//a new run needs a free save slot, it must not write over a single player game
		int slot = GamesInProgress.firstEmpty();
		if ( slot == -1 ) {
			showWindow( new WndMessage( Messages.get( WndLan.class, "no_slots" ) ) );
			return;
		}

		SPDSettings.customSeed( Net.seed() );
		GamesInProgress.selectedClass = null;
		GamesInProgress.curSlot = slot;
		ShatteredPixelDungeon.switchScene( HeroSelectScene.class );
	}

	/**
	 * Enters a room straight from the command line, so that copies of the game can be launched
	 * for testing without clicking through the menus. Returns true if this was asked for.
	 * <ul>
	 * <li>-Dshpd.lan.host=22222 opens a room</li>
	 * <li>-Dshpd.lan.join=127.0.0.1:22222 joins one</li>
	 * <li>-Dshpd.lan.hero=WARRIOR then starts a run with that hero right away</li>
	 * </ul>
	 */
	public static boolean launchFromCommandLine() {
		final String host = System.getProperty( "shpd.lan.host" );
		final String join = System.getProperty( "shpd.lan.join" );
		if ( host == null && join == null ) return false;

		autoStart = System.getProperty( "shpd.lan.hero" );
		ShatteredPixelDungeon.switchScene( TitleScene.class, new Game.SceneChangeCallback() {
			@Override
			public void beforeCreate() {
			}

			@Override
			public void afterCreate() {
				if ( host != null ) {
					int port = NetProtocol.parsePort( host );
					Lan.host( port > 0 ? port : NetProtocol.DEFAULT_PORT );
				} else {
					Lan.join( join );
				}
			}
		} );
		return true;
	}

	/** The same steps as pressing start on the hero select screen, with the hero already picked. */
	private static void startGameWith( HeroClass heroClass ) {
		int slot = GamesInProgress.firstEmpty();
		if ( slot == -1 ) return;

		SPDSettings.customSeed( Net.seed() );
		GamesInProgress.selectedClass = heroClass;
		GamesInProgress.curSlot = slot;

		Dungeon.hero = null;
		Dungeon.daily = Dungeon.dailyReplay = false;
		Dungeon.initSeed();
		ActionIndicator.clearAction();
		InterlevelScene.mode = InterlevelScene.Mode.DESCEND;
		Game.switchScene( InterlevelScene.class );
	}

	/**
	 * Runs the action once this player is allowed on the local network, which on Android 17+
	 * means asking them first. The action also runs if they refuse, as connecting might work anyway.
	 */
	public static void withLanPermission( final Callback action ) {
		Game.platform.requestLanPermission( new PlatformSupport.LanPermissionCallback() {
			@Override
			public void call( boolean granted ) {
				if ( !granted ) {
					showWindow( new WndMessage( Messages.get( WndLan.class, "perm_denied" ) ) );
				}
				action.call();
			}
		} );
	}

	/** Opens a window on whatever scene is showing. */
	public static void showWindow( Window window ) {
		if ( Game.scene() instanceof GameScene ) {
			GameScene.show( window );
		} else if ( Game.scene() != null ) {
			Game.scene().addToFront( window );
		}
	}

	/**
	 * Tells the room where this player is and what they look like. Does nothing unless a
	 * dungeon is on screen. Safe to call from any thread.
	 */
	public static void announce() {
		if ( !Net.active() || !( Game.scene() instanceof GameScene ) ) return;
		if ( Dungeon.hero == null || Dungeon.level == null ) return;

		Net.sendPos( Dungeon.depth, Dungeon.branch, Dungeon.hero.pos,
				Dungeon.hero.heroClass.name(), Dungeon.hero.tier() );
	}

	/** Called when a dungeon is on screen, such as after arriving on a new floor. */
	public static void enteredLevel() {
		//the old sprites belonged to the previous scene
		sprites.clear();
		for ( Net.Player player : remotes.values() ) {
			INSTANCE.place( player );
		}
		announce();
	}

	/** Called just before the dungeon scene goes away. */
	public static void leftLevel() {
		sprites.clear();
	}

	// **********************
	// *** Room events ***
	// **********************

	@Override
	public void onRoomJoined( boolean asHost, String seed ) {
		//everyone plays their own copy of the same dungeon
		if ( ownSeed == null ) ownSeed = SPDSettings.customSeed();
		SPDSettings.customSeed( seed );
		lastReject = null;
		lastLost = null;

		remotes.clear();
		int me = Net.myId();
		for ( Net.Player player : Net.players() ) {
			if ( player.id != me ) remotes.put( player.id, player );
		}
		for ( Net.Player player : remotes.values() ) {
			place( player );
		}
		announce();

		if ( autoStart != null ) {
			String heroClass = autoStart;
			autoStart = null;
			try {
				startGameWith( HeroClass.valueOf( heroClass ) );
			} catch ( IllegalArgumentException e ) {
				//not a class name, so just stay in the room
			}
		}
	}

	@Override
	public void onRoomRejected( String reason ) {
		lastReject = reason;
	}

	@Override
	public void onPlayerJoin( Net.Player player ) {
		remotes.put( player.id, player );
		place( player );
		logLine( Messages.get( Lan.class, "player_joined", playerName( player.id ) ) );
	}

	@Override
	public void onPlayerLeave( int id ) {
		remotes.remove( id );
		removeSprite( id );
		logLine( Messages.get( Lan.class, "player_left", playerName( id ) ) );
	}

	@Override
	public void onPlayerPos( Net.Player player ) {
		remotes.put( player.id, player );
		place( player );
	}

	@Override
	public void onPlayerAnim( int id, String kind, int cell ) {
		RemoteHeroSprite sprite = sprites.get( id );
		if ( sprite == null || !sprite.visible ) return;

		switch ( kind ) {
			case NetProtocol.ATTACK:
				sprite.attack( cell );
				break;
			case NetProtocol.ZAP:
				sprite.zap( cell );
				break;
			case NetProtocol.OPERATE:
				sprite.operate( cell );
				break;
		}
	}

	@Override
	public void onChat( int id, String name, String text ) {
		logLine( playerName( id ) + ": " + text );
	}

	@Override
	public void onRoomLost( String reason ) {
		lastLost = reason;
		roomEnded();

		String key = NetProtocol.R_HOST_CLOSE.equals( reason ) ? "host_close" : "lost";
		showWindow( new WndMessage( Messages.get( WndLan.class, key ) ) );
	}

	private static void roomEnded() {
		if ( ownSeed != null ) {
			SPDSettings.customSeed( ownSeed );
			ownSeed = null;
		}
		hostPort = 0;
		remotes.clear();
		for ( Integer id : new ArrayList<>( sprites.keySet() ) ) {
			removeSprite( id );
		}
	}

	// **********************
	// *** Showing the others ***
	// **********************

	/** Puts a player's sprite on the map if they are on this floor, or takes it away if not. */
	private void place( Net.Player player ) {
		boolean here = Game.scene() instanceof GameScene && Dungeon.level != null
				&& player.pos >= 0 && player.pos < Dungeon.level.length()
				&& player.depth == Dungeon.depth && player.branch == Dungeon.branch;

		RemoteHeroSprite sprite = sprites.get( player.id );
		if ( !here ) {
			if ( sprite != null ) removeSprite( player.id );
			return;
		}

		if ( sprite == null ) {
			sprite = new RemoteHeroSprite( player.cls, player.tier );
			sprite.place( player.pos );
			GameScene.addLanSprite( sprite );
			sprites.put( player.id, sprite );
		} else {
			sprite.look( player.cls, player.tier );
			sprite.moveTo( player.pos );
		}
	}

	private static void removeSprite( int id ) {
		RemoteHeroSprite sprite = sprites.remove( id );
		if ( sprite != null ) sprite.killAndErase();
	}

	// **********************
	// *** Chat ***
	// **********************

	private static void logLine( String line ) {
		if ( chat.size() >= MAX_CHAT_LINES ) chat.remove( 0 );
		chat.add( line );
		//so that messages are noticed without having to keep the chat window open
		GLog.h( line );
	}
}
