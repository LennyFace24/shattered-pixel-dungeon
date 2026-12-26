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
import com.shatteredpixel.shatteredpixeldungeon.actors.LogicLock;
import com.shatteredpixel.shatteredpixeldungeon.actors.hero.HeroClass;
import com.shatteredpixel.shatteredpixeldungeon.messages.Messages;
import com.shatteredpixel.shatteredpixeldungeon.scenes.GameScene;
import com.shatteredpixel.shatteredpixeldungeon.scenes.InterlevelScene;
import com.shatteredpixel.shatteredpixeldungeon.scenes.TitleScene;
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

import org.json.JSONObject;

import java.util.ArrayList;

/**
 * Connects the LAN room to the game: the room's shared seed, the chat log, and the run that
 * is played in it, by the host for everyone (see LanHost) or as the host's picture of it (see
 * LanMirror). Everything here runs on the render thread, except for the methods that say
 * otherwise.
 */
public class Lan implements Net.Listener {

	private static final Lan INSTANCE = new Lan();

	private static final int MAX_CHAT_LINES = 50;

	private static final ArrayList<String> chat = new ArrayList<>();

	/** The player's own seed setting, put back when the room ends. */
	private static String ownSeed;

	/** The last address that was joined, offered again the next time. */
	private static String lastAddress = "";

	/** The port this player is hosting on, or 0 if they aren't. */
	private static int hostPort;

	/** A hero class to start a run with as soon as the room is entered, see launchFromCommandLine. */
	private static String autoStart;
	/** Seconds left until a run asked for from the command line begins, so that the others can join first. */
	private static float startingIn;

	/** Why the last attempt to enter a room failed, and why the last room ended. */
	private static String lastReject;
	private static String lastLost;

	private Lan() {}

	/** Starts delivering room events to the game. Call once at startup, on the render thread. */
	public static void init() {
		Net.setListener( INSTANCE );
		//what the game hands over to the render thread to do later is done as whoever handed it in,
		//and with the logic held, as it runs between the frames, where nothing else holds it
		Game.taskWrapper = task -> () -> LogicLock.with( () -> Dungeon.asHeroLater( task ).call() );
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

	/** True while this machine runs the game for everyone else in the room. */
	public static boolean hosting() {
		return LanHost.active();
	}

	/** True while this machine only shows the game that the host runs. */
	public static boolean mirroring() {
		return LanMirror.active();
	}

	/** Called once a dungeon is on screen, such as after arriving on a new floor. */
	public static void enteredLevel() {
		LanHost.enteredLevel();
		LanMirror.enteredLevel();
	}

	/** Called just before the dungeon scene goes away. */
	public static void leftLevel() {
		LanHost.leftLevel();
		LanMirror.leftLevel();
	}

	/** Called once a frame by the game, with the logic held. */
	public static void update() {
		if ( !Net.isHost() ) return;

		//a run asked for from the command line begins once the others had time to join
		if ( startingIn > 0 ) {
			startingIn -= Game.elapsed;
			if ( startingIn <= 0 ) startGame();
		}

		//and the host's game tells the others what its floor is like
		LanHost.tick( Game.elapsed );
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

	/** Leaves the run along with the room: a run in a room is never carried on alone. */
	public static void leavingRun() {
		leave();
	}

	/** Starts a run in the room's dungeon for everyone in it, with the heroes picked in the lobby. */
	public static void startGame() {
		if ( !Net.isHost() ) return;

		//a new run needs a free save slot, it must not write over a single player game
		int slot = GamesInProgress.firstEmpty();
		if ( slot == -1 ) {
			showWindow( new WndMessage( Messages.get( WndLan.class, "no_slots" ) ) );
			return;
		}

		startGameWith( LanHost.begin() );
	}

	/**
	 * Enters a room straight from the command line, so that copies of the game can be launched
	 * for testing without clicking through the menus. Returns true if this was asked for.
	 * <ul>
	 * <li>-Dshpd.lan.host=22222 opens a room</li>
	 * <li>-Dshpd.lan.join=127.0.0.1:22222 joins one</li>
	 * <li>-Dshpd.lan.hero=WARRIOR then picks that hero, and starts the run for a host</li>
	 * <li>-Dshpd.lan.wait=10 gives such a host that many seconds for the others to join first, 5 if left out</li>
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

	/** How long the others get to join before a run asked for from the command line begins. */
	private static float waitForOthers() {
		try {
			return Math.max( 0f, Float.parseFloat( System.getProperty( "shpd.lan.wait", "5" ) ) );
		} catch ( NumberFormatException e ) {
			return 5f;
		}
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

	// **********************
	// *** Room events ***
	// **********************

	@Override
	public void onRoomJoined( boolean asHost, String seed ) {
		//the room's dungeon seed is everyone's, and goes back to this player's own when the room ends
		if ( ownSeed == null ) ownSeed = SPDSettings.customSeed();
		SPDSettings.customSeed( seed );
		lastReject = null;
		lastLost = null;

		if ( autoStart != null ) {
			String heroClass = autoStart;
			autoStart = null;
			Net.pick( heroClass );
			//the host decides when a run begins, so anyone else can only have picked their hero
			if ( Net.isHost() ) startingIn = waitForOthers();
		}
	}

	@Override
	public void onRoomRejected( String reason ) {
		lastReject = reason;
	}

	@Override
	public void onPlayerJoin( Net.Player player ) {
		logLine( Messages.get( Lan.class, "player_joined", playerName( player.id ) ) );
	}

	@Override
	public void onPlayerPick( int id, String cls ) {

	}

	@Override
	public void onPlayerLeave( int id ) {
		logLine( Messages.get( Lan.class, "player_left", playerName( id ) ) );
		//in the middle of a run their hero waits where it stands, and nothing is waited for from them
		LanHost.gone( id );
	}

	@Override
	public void onGame( int from, JSONObject msg ) {
		//orders come in on the host's side, and everything else goes out from there
		if ( Net.isHost() ) {
			LanHost.order( from, msg );
		} else {
			LanMirror.receive( msg );
		}
	}

	@Override
	public void onChat( int id, String name, String text ) {
		logLine( playerName( id ) + ": " + text );
	}

	@Override
	public void onRoomLost( String reason ) {
		lastLost = reason;
		boolean inRun = LanHost.active() || LanMirror.active();
		roomEnded();

		if ( inRun ) {
			//a run in a room is over along with the room
			Game.switchScene( TitleScene.class );
			return;
		}

		String key = NetProtocol.R_HOST_CLOSE.equals( reason ) ? "host_close" : "lost";
		showWindow( new WndMessage( Messages.get( WndLan.class, key ) ) );
	}

	private static void roomEnded() {
		LanHost.end();
		LanMirror.end();
		if ( ownSeed != null ) {
			SPDSettings.customSeed( ownSeed );
			ownSeed = null;
		}
		hostPort = 0;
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
