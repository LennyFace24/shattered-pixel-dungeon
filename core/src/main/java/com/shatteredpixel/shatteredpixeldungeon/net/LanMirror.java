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
import com.shatteredpixel.shatteredpixeldungeon.actors.Char;
import com.shatteredpixel.shatteredpixeldungeon.actors.blobs.Blob;
import com.shatteredpixel.shatteredpixeldungeon.actors.buffs.Light;
import com.shatteredpixel.shatteredpixeldungeon.actors.hero.Belongings;
import com.shatteredpixel.shatteredpixeldungeon.actors.hero.Hero;
import com.shatteredpixel.shatteredpixeldungeon.actors.hero.Party;
import com.shatteredpixel.shatteredpixeldungeon.actors.hero.Talent;
import com.shatteredpixel.shatteredpixeldungeon.actors.mobs.Mob;
import com.shatteredpixel.shatteredpixeldungeon.effects.FloatingText;
import com.shatteredpixel.shatteredpixeldungeon.items.Heap;
import com.shatteredpixel.shatteredpixeldungeon.items.Item;
import com.shatteredpixel.shatteredpixeldungeon.items.bags.Bag;
import com.shatteredpixel.shatteredpixeldungeon.journal.Notes;
import com.shatteredpixel.shatteredpixeldungeon.levels.Level;
import com.shatteredpixel.shatteredpixeldungeon.plants.Plant;
import com.shatteredpixel.shatteredpixeldungeon.levels.traps.Trap;
import com.shatteredpixel.shatteredpixeldungeon.messages.Messages;
import com.shatteredpixel.shatteredpixeldungeon.scenes.CellSelector;
import com.shatteredpixel.shatteredpixeldungeon.scenes.GameScene;
import com.shatteredpixel.shatteredpixeldungeon.scenes.InterlevelScene;
import com.shatteredpixel.shatteredpixeldungeon.scenes.TitleScene;
import com.shatteredpixel.shatteredpixeldungeon.sprites.CharSprite;
import com.shatteredpixel.shatteredpixeldungeon.ui.AttackIndicator;
import com.shatteredpixel.shatteredpixeldungeon.ui.BuffIndicator;
import com.shatteredpixel.shatteredpixeldungeon.ui.GameLog;
import com.shatteredpixel.shatteredpixeldungeon.ui.WndMirror;
import com.shatteredpixel.shatteredpixeldungeon.utils.GLog;
import com.shatteredpixel.shatteredpixeldungeon.windows.WndBag;
import com.shatteredpixel.shatteredpixeldungeon.windows.WndMessage;
import com.watabou.noosa.Game;
import com.watabou.utils.Bundle;
import com.watabou.utils.PathFinder;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;

/**
 * The other players' side of a run that is played by everyone in the room: a picture of the
 * game that the host runs, brought up to date from what the host sends.
 *
 * Nothing here plays the game. There is no world going on of its own at this machine, and
 * nothing is ever saved: a game that went on here would write over this player's own.
 *
 * Everything here runs on the render thread, except for what the inter-level scene's own
 * thread does while no game scene is around.
 */
public final class LanMirror {

	/** True while a run is going at the host that this machine is part of. */
	private static boolean active;

	/** The floor the host sent, waiting for the inter-level scene to read it. */
	private static JSONObject floor;

	/** True from when a floor is read back until its scene goes away. */
	private static volatile boolean loaded;
	/** True while the inter-level scene's thread is reading a floor back. */
	private static volatile boolean reading;

	/** What came in while a floor was being read back, to be brought in once it is. */
	private static final ArrayList<JSONObject> late = new ArrayList<>();

	/** The windows that stand in here for the host's, by their number at the host. */
	private static final HashMap<Integer, WndMirror> windows = new HashMap<>();

	private LanMirror() {}

	public static boolean active() {
		return active;
	}

	/** A message from the host's game. */
	public static void receive( JSONObject msg ) {
		String kind = msg.optString( NetProtocol.TYPE, "" );
		if ( LanCodec.LEVEL.equals( kind ) ) {
			enterLevel( msg );
		} else if ( LanCodec.FRAME.equals( kind ) ) {
			frame( msg );
		} else if ( LanCodec.LOG.equals( kind ) ) {
			//a line of the host's log that is about this player's hero, for them alone
			GLog.update.dispatch( msg.optString( NetProtocol.TEXT, "" ) );
		} else if ( LanCodec.TARGET.equals( kind ) ) {
			//the host's game wants this player to pick a cell for their hero
			askCell( msg );
		} else if ( LanCodec.CHOOSE.equals( kind ) ) {
			//or one of the things their hero carries
			askItem( msg );
		} else if ( LanCodec.WINDOW.equals( kind ) ) {
			//a window the host's game opened for this player's hero, or word that it is gone
			window( msg );
		} else if ( LanCodec.NOTE.equals( kind ) ) {
			String reason = msg.optString( LanCodec.REASON, "" );
			if ( LanHost.NO_HERO.equals( reason ) ) {
				noHero();
			} else if ( LanHost.NO_POT.equals( reason ) ) {
				Lan.showWindow( new WndMessage( Messages.get( LanMirror.class, "no_pot" ) ) );
			} else if ( LanHost.OVER.equals( reason ) ) {
				//the whole party fell, or the amulet was taken: there is no run left to be shown
				runOver( msg.optBoolean( LanCodec.WON, false ) );
			}
		}
	}

	/** The player sent their hero to a cell, to walk there, hit what stands there, or deal with it. */
	public static void orderCell( int cell ) {
		Net.sendGame( LanCodec.msg( LanCodec.ORDER ).put( LanCodec.CELL, cell ) );
	}

	/** The player wants their hero to use one of their things, which only the host's game can do. */
	public static void orderUse( Item item, String action ) {
		if ( action == null || item.lanRef == 0 ) return;
		Net.sendGame( LanCodec.msg( LanCodec.ORDER ).put( LanCodec.KIND, LanCodec.USE )
				.put( LanCodec.REF, item.lanRef ).put( LanCodec.ACTION, action ) );
	}

	/** The same to go on waiting where they stand, until something comes up, or they have rested long enough. */
	public static void orderRest( boolean fullRest ) {
		Net.sendGame( LanCodec.msg( LanCodec.ORDER ).put( LanCodec.KIND, LanCodec.REST ).put( LanCodec.FULL, fullRest ) );
	}

	/**
	 * Stops the player's own hero where the host's game has it, mid-stride or resting, the way
	 * a tap or the back key does it for the player's own hero. Whether there was something to stop.
	 */
	public static boolean interrupt() {
		//mid-stride shows as the hero not being ready to act, resting is told as it is
		if ( !active || Dungeon.hero == null || (Dungeon.hero.ready && !Dungeon.hero.resting) ) return false;
		order( LanCodec.STOP );
		return true;
	}

	/** The same for anything that needs nothing said but what it is, such as looking around. */
	public static void order( String kind ) {
		Net.sendGame( LanCodec.msg( LanCodec.ORDER ).put( LanCodec.KIND, kind ) );
	}

	/** The same to put a point into a talent. */
	public static void orderTalent( Talent talent ) {
		Net.sendGame( LanCodec.msg( LanCodec.ORDER ).put( LanCodec.KIND, LanCodec.TALENT )
				.put( NetProtocol.NAME, talent.name() ) );
	}

	/** Notes the number the host knows a thing by, as the thing was read back from there. */
	public static void remember( Item item, Bundle bundle ) {
		item.lanRef = active && bundle.contains( LanCodec.REF ) ? bundle.getInt( LanCodec.REF ) : 0;
	}

	// **********************
	// *** What the game waits for ***
	// **********************

	/** The host's game is waiting for this player to pick a cell for their hero, such as a target to throw at. */
	private static void askCell( JSONObject msg ) {
		Hero own = Dungeon.hero;
		if ( !loaded || own == null || !own.isAlive() ) return;

		String prompt = msg.optString( NetProtocol.TEXT, "" );
		int asked = msg.optInt( LanCodec.ASK, 0 );
		//picked the way it always is on this machine, and sent back as an order
		GameScene.selectCell( new CellSelector.Listener() {
			@Override
			public void onSelect( Integer cell ) {
				Net.sendGame( LanCodec.msg( LanCodec.ORDER ).put( LanCodec.KIND, LanCodec.TARGET )
						.put( LanCodec.ASK, asked ).put( LanCodec.CELL, cell == null ? -1 : cell ) );
			}

			@Override
			public String prompt() {
				return prompt;
			}
		} );
	}

	/** The same for one of the things their hero carries: only the ones the host offered are any good. */
	private static void askItem( JSONObject msg ) {
		Hero own = Dungeon.hero;
		if ( !loaded || own == null || !own.isAlive() ) return;

		String prompt = msg.optString( NetProtocol.TEXT, "" );
		int asked = msg.optInt( LanCodec.ASK, 0 );
		HashSet<Integer> offered = new HashSet<>();
		JSONArray refs = msg.optJSONArray( LanCodec.REFS );
		for ( int i = 0; refs != null && i < refs.length(); i++ ) offered.add( refs.getInt( i ) );

		GameScene.selectItem( new WndBag.ItemSelector() {
			@Override
			public String textPrompt() {
				return prompt;
			}

			@Override
			public boolean itemSelectable( Item item ) {
				return offered.contains( item.lanRef );
			}

			@Override
			public void onSelect( Item item ) {
				//nothing picked goes back as nothing, as does anything that wasn't offered
				boolean good = item != null && offered.contains( item.lanRef );
				Net.sendGame( LanCodec.msg( LanCodec.ORDER ).put( LanCodec.KIND, LanCodec.CHOOSE )
						.put( LanCodec.ASK, asked ).put( LanCodec.REF, good ? item.lanRef : -1 ) );
			}
		} );
	}

	/**
	 * A window that the host's game opened for this player's hero is put together here, or put
	 * together again as it is now, or put away.
	 */
	private static void window( JSONObject msg ) {
		int id = msg.optInt( LanCodec.WIN, 0 );
		WndMirror mirror = windows.get( id );

		if ( msg.optBoolean( LanCodec.GONE, false ) ) {
			windows.remove( id );
			if ( mirror != null ) mirror.closed();
			return;
		}
		//with no floor of the host's game on screen, there is nobody to show it to
		if ( !active || !loaded ) {
			Net.sendGame( LanCodec.msg( LanCodec.ORDER ).put( LanCodec.KIND, LanCodec.CLICK )
					.put( LanCodec.WIN, id ).put( LanCodec.GONE, true ) );
			return;
		}
		if ( mirror == null || mirror.parent == null ) {
			mirror = new WndMirror( msg );
			windows.put( id, mirror );
			Lan.showWindow( mirror );
		} else {
			mirror.read( msg );
		}
	}

	// **********************
	// *** Floors ***
	// **********************

	/** The host entered a floor, and so does this machine. */
	private static void enterLevel( JSONObject msg ) {
		if ( !msg.has( LanCodec.GAME ) || !msg.has( LanCodec.FLOOR ) ) return;

		//whatever was on its way belonged to the floor before
		loaded = false;
		reading = true;
		synchronized ( late ) {
			late.clear();
		}

		floor = msg;
		active = true;
		//what the scene in between shows while the floor is being read
		Dungeon.depth = msg.optInt( LanCodec.DEPTH, Dungeon.depth );
		Dungeon.branch = msg.optInt( LanCodec.BRANCH, Dungeon.branch );
		Dungeon.seed = msg.optLong( LanCodec.SEED, Dungeon.seed );

		InterlevelScene.mode = InterlevelScene.Mode.MIRROR;
		Game.switchScene( InterlevelScene.class );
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
		Dungeon.observeShown();

		defaultQuickslots();

		//whatever came in meanwhile is let go of: the host holds back its changes until the floor is on screen
		synchronized ( late ) {
			late.clear();
			reading = false;
		}
	}

	/** The host's floor is on this screen from now on, and the host is told, so that it can be kept up to date. */
	public static void enteredLevel() {
		if ( !active ) return;
		loaded = true;
		Net.sendGame( LanCodec.msg( LanCodec.ORDER ).put( LanCodec.KIND, LanCodec.READ ) );
	}

	/** Nobody in the host's game is this player, so there is nothing for them to see here. */
	private static void noHero() {
		active = false;
		floor = null;
		Lan.leave();
		Lan.showWindow( new WndMessage( Messages.get( LanMirror.class, "no_hero" ) ) );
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

	/** The dungeon scene is going away, so there is nothing on screen to bring up to date. */
	public static void leftLevel() {
		loaded = false;
		windows.clear();
	}

	/** The run is over, or the room is gone. */
	public static void end() {
		active = false;
		floor = null;
		loaded = false;
		reading = false;
		windows.clear();
		synchronized ( late ) {
			late.clear();
		}
	}

	/**
	 * The run is over for everyone, and with it being part of the room. What is on screen stays
	 * until the word of it is put away, and then it is back to the title.
	 */
	private static void runOver( boolean won ) {
		Lan.leave();
		Lan.showWindow( new WndMessage( Messages.get( LanMirror.class, won ? "run_won" : "run_lost" ) ) {
			@Override
			public void hide() {
				super.hide();
				Game.switchScene( TitleScene.class );
			}
		} );
	}

	// **********************
	// *** Frames ***
	// **********************

	private static void frame( JSONObject msg ) {
		if ( reading ) {
			//there is nothing to bring up to date until the floor is read back
			synchronized ( late ) {
				if ( reading ) {
					late.add( msg );
					return;
				}
			}
		}
		if ( loaded ) applyFrame( msg );
	}

	/** Brings the floor up to date with what changed at the host's end. */
	private static void applyFrame( JSONObject frame ) {
		Level level = Dungeon.level;
		if ( level == null || !loaded ) return;

		Actor.setTime( (float) frame.optDouble( LanCodec.NOW, Actor.now() ) );
		Dungeon.gold = frame.optInt( LanCodec.GOLD, Dungeon.gold );
		Dungeon.energy = frame.optInt( LanCodec.ENERGY, Dungeon.energy );

		boolean changed = false;

		JSONArray map = frame.optJSONArray( LanCodec.MAP );
		if ( map != null ) {
			for ( int cell : LanCodec.apply( level.map, map ) ) {
				Level.set( cell, level.map[cell] );
				GameScene.updateMap( cell );
			}
			changed = true;
		}

		//the explored floor is everyone's together
		String visited = frame.optString( LanCodec.VISITED, "" );
		if ( !visited.isEmpty() ) {
			level.visited = LanCodec.bits( visited, level.length() );
			changed = true;
		}
		String mapped = frame.optString( LanCodec.MAPPED, "" );
		if ( !mapped.isEmpty() ) {
			level.mapped = LanCodec.bits( mapped, level.length() );
			changed = true;
		}
		if ( changed ) GameScene.updateMap();
		if ( frame.has( LanCodec.LOCKED ) ) level.locked = frame.optBoolean( LanCodec.LOCKED, level.locked );

		JSONArray chars = frame.optJSONArray( LanCodec.CHARS );
		JSONArray heroes = frame.optJSONArray( LanCodec.HEROES );
		if ( chars != null || heroes != null ) {
			//those that are no more make room for what comes
			JSONArray gone = frame.optJSONArray( LanCodec.GONE );
			if ( gone != null ) {
				for ( int i = 0; i < gone.length(); i++ ) {
					Char was = (Char) Actor.findById( gone.getInt( i ) );
					if ( was != null && !( was instanceof Hero ) ) GameScene.charLeaving( was, true );
				}
			}
			if ( chars != null ) {
				for ( int i = 0; i < chars.length(); i++ ) swap( chars.getJSONArray( i ) );
			}
			if ( heroes != null ) {
				for ( int i = 0; i < heroes.length(); i++ ) swap( heroes.getJSONArray( i ) );
			}
			//whoever is after whom is known again by id
			for ( Mob mob : level.mobs ) mob.restoreEnemy();
			changed = true;
		}

		JSONObject heaps = frame.optJSONObject( LanCodec.HEAPS );
		if ( heaps != null ) {
			for ( String cell : keys( heaps ) ) {
				int pos = Integer.parseInt( cell );
				Heap now = (Heap) LanCodec.thing( heaps.getJSONObject( cell ) );
				Heap was = level.heaps.get( pos );
				if ( was == null || was.getClass() != now.getClass() ) {
					if ( was != null ) GameScene.heapGone( pos );
					GameScene.heapArrived( now );
				} else {
					GameScene.heapReplaced( was, now );
				}
			}
			changed = true;
		}

		JSONObject plants = frame.optJSONObject( LanCodec.PLANTS );
		if ( plants != null ) {
			for ( String cell : keys( plants ) ) {
				int pos = Integer.parseInt( cell );
				level.plants.put( pos, (Plant) LanCodec.thing( plants.getJSONObject( cell ) ) );
			}
			changed = true;
		}

		JSONObject traps = frame.optJSONObject( LanCodec.TRAPS );
		if ( traps != null ) {
			for ( String cell : keys( traps ) ) {
				int pos = Integer.parseInt( cell );
				level.traps.put( pos, (Trap) LanCodec.thing( traps.getJSONObject( cell ) ) );
			}
			changed = true;
		}

		JSONObject goneFrom = frame.optJSONObject( LanCodec.GONE_FROM );
		if ( goneFrom != null ) {
			for ( int pos : cells( goneFrom, LanCodec.HEAPS ) ) GameScene.heapGone( pos );
			for ( int pos : cells( goneFrom, LanCodec.PLANTS ) ) level.plants.remove( pos );
			for ( int pos : cells( goneFrom, LanCodec.TRAPS ) ) level.traps.remove( pos );
			changed = true;
		}

		JSONArray blobs = frame.optJSONArray( LanCodec.BLOBS );
		if ( blobs != null ) {
			for ( int i = 0; i < blobs.length(); i++ ) {
				GameScene.blobChanged( (Blob) LanCodec.thing( blobs.getJSONObject( i ) ) );
			}
		}

		Bundle notes = LanCodec.bundle( frame, LanCodec.NOTES );
		if ( notes != null ) Notes.restoreFromBundle( notes );

		JSONObject me = frame.optJSONObject( LanCodec.ME );
		if ( me != null ) {
			refreshHero( me );
			changed = true;
		}

		JSONArray acts = frame.optJSONArray( LanCodec.ACTS );
		if ( acts != null ) {
			for ( int i = 0; i < acts.length(); i++ ) play( acts.getJSONObject( i ) );
		}

		//whoever moved may see the floor differently now, through whoever's eyes it is shown
		if ( changed ) Dungeon.observeShown();
		GameScene.afterObserve();
	}

	/** Puts a character on the floor as the host's game has them now, in the place of who they were. */
	private static void swap( JSONArray entry ) {
		int id = entry.getInt( 0 );
		JSONObject saved = entry.getJSONObject( 1 );
		Char was = (Char) Actor.findById( id );

		//a hero who died in the meantime is seen to the end, and their body takes no one's place
		boolean died = was instanceof Hero && was.isAlive() && saved.optInt( "HP", 1 ) <= 0;
		CharSprite sprite = was == null ? null : GameScene.charLeaving( was, died );
		int from = was == null || died ? -1 : was.pos;

		Char now = (Char) LanCodec.thing( saved );
		if ( was != null && sprite != null && was.getClass() != now.getClass() ) {
			//hardly the same one any more, such as a mimic that has shown itself
			sprite.kill();
			sprite = null;
		}
		if ( was instanceof Hero && now instanceof Hero ) Party.replace( (Hero) was, (Hero) now );
		GameScene.charEntering( now, sprite, from );
	}

	/** Reads the player's own hero back as the host's game has them now. The hero stays the same object. */
	private static void refreshHero( JSONObject me ) {
		Hero own = Dungeon.hero;
		int from = own.pos;
		boolean living = own.isAlive();

		//the quickslots point at the hero's things, of which those that change come back as other objects
		Item[] slots = new Item[QuickSlot.SIZE];
		int[] numbers = new int[QuickSlot.SIZE];
		for ( int i = 0; i < slots.length; i++ ) {
			Item item = Dungeon.quickslot.getItem( i );
			if ( item == null ) continue;
			slots[i] = item;
			numbers[i] = item.lanRef;
		}

		//what the hero had, each by the number the host knows it by, and as it was then
		HashMap<Integer, Before> had = new HashMap<>();
		for ( Item item : everything( own.belongings ) ) {
			if ( item.lanRef > 0 ) had.put( item.lanRef, Before.was( item ) );
		}

		own.refreshFromBundle( LanCodec.bundle( me, LanCodec.SAVED ) );
		keep( own.belongings, had );

		//a turn of the hero's has just ended, which is when the game hands the floor back to taps
		boolean turnEnded = me.optBoolean( LanCodec.READY, true ) && !own.ready;
		own.ready = me.optBoolean( LanCodec.READY, true );
		own.resting = me.optBoolean( LanCodec.RESTING, false );
		Light light = own.buff( Light.class );
		own.viewDistance = light == null ? Dungeon.level.viewDistance : Math.max( Light.DISTANCE, Dungeon.level.viewDistance );

		rebindQuickslots( slots, numbers );
		GameScene.updateItemDisplays = true;
		GameScene.updateAvatar();
		//what the end of the player's own hero's turn does where the game goes on, and so the
		//floor takes taps again from the very first turn, as nothing here runs turns of its own
		if ( turnEnded ) {
			GameScene.ready();
			AttackIndicator.updateState();
		}
		BuffIndicator.refreshHero();

		if ( living && !own.isAlive() ) {
			if ( own.sprite != null ) own.sprite.kill();
			//the floor is shown through the eyes of whoever is left standing
			Hero viewer = Party.viewer();
			if ( viewer != null && viewer.sprite != null ) viewer.sprite.place( viewer.pos );
		} else {
			walk( own.sprite, from, own.pos );
		}
	}

	/** Everything a hero carries: what they have on, and all that is in their bags, the bags included. */
	private static ArrayList<Item> everything( Belongings belongings ) {
		ArrayList<Item> items = new ArrayList<>();
		for ( Item item : belongings ) {
			if ( item != null ) items.add( item );
		}
		return items;
	}

	/** What a thing was, as the host last had it, just before it was read back as another object. */
	private static final class Before {
		Item thing;
		String alike;

		static Before was( Item item ) {
			Before before = new Before();
			before.thing = item;
			before.alike = LanMirror.alike( item );
			return before;
		}
	}

	/** What a thing is like as far as a save can tell, without what a bag holds or where a thing sits in the quickslots. */
	private static String alike( Item item ) {
		Bundle bundle = new Bundle();
		item.storeInBundle( bundle );
		bundle.remove( "inventory" );
		bundle.remove( "quickslotpos" );
		return bundle.toString();
	}

	/**
	 * Puts back each thing of the hero's that is still just what it was, in the place of the
	 * copy that was just read back. Whatever is open on it, or has it in a quickslot, goes on
	 * working, as nothing is swapped out that didn't change.
	 */
	private static void keep( Belongings belongings, HashMap<Integer, Before> had ) {
		belongings.weapon = kept( belongings.weapon, had );
		belongings.armor = kept( belongings.armor, had );
		belongings.artifact = kept( belongings.artifact, had );
		belongings.misc = kept( belongings.misc, had );
		belongings.ring = kept( belongings.ring, had );
		belongings.secondWep = kept( belongings.secondWep, had );
		belongings.backpack = keptBag( belongings.backpack, had );
	}

	/** The thing as it was before, if its copy is just the same, and otherwise the copy. */
	@SuppressWarnings("unchecked")
	private static <T extends Item> T kept( T copy, HashMap<Integer, Before> had ) {
		if ( copy == null || copy.lanRef == 0 ) return copy;
		Before was = had.get( copy.lanRef );
		if ( was == null || was.thing.getClass() != copy.getClass() || !was.alike.equals( alike( copy ) ) ) return copy;
		return (T) was.thing;
	}

	/**
	 * Goes through a bag and puts back what stayed the same inside it, the bags inside it
	 * first. Returns the bag to have where this one is: the one from before, if only what it
	 * holds changed, and otherwise this one.
	 */
	@SuppressWarnings("unchecked")
	private static <T extends Bag> T keptBag( T copy, HashMap<Integer, Before> had ) {
		ArrayList<Item> inside = new ArrayList<>();
		for ( Item item : copy.items ) {
			if ( item instanceof Bag ) inside.add( keptBag( (Bag) item, had ) );
			else inside.add( kept( item, had ) );
		}
		copy.items = inside;

		Before was = copy.lanRef == 0 ? null : had.get( copy.lanRef );
		if ( was == null || was.thing.getClass() != copy.getClass() || !was.alike.equals( alike( copy ) ) ) return copy;
		Bag before = (Bag) was.thing;
		before.items = inside;
		return (T) before;
	}

	/**
	 * Points the quickslots at the hero's things again. Whatever is still the same object is
	 * left alone; anything else is found again by its number, or by what it is like when the
	 * host never gave it one. What is gone leaves a stand-in that waits for more of its kind.
	 */
	private static void rebindQuickslots( Item[] slots, int[] numbers ) {
		ArrayList<Item> items = everything( Dungeon.hero.belongings );
		HashMap<Integer, Item> byNumber = new HashMap<>();
		for ( Item item : items ) {
			if ( item.lanRef > 0 ) byNumber.put( item.lanRef, item );
		}

		for ( int i = 0; i < slots.length; i++ ) {
			Item was = slots[i];
			if ( was == null || items.contains( was ) ) continue;
			Dungeon.quickslot.clearSlot( i );

			Item now = byNumber.get( numbers[i] );
			if ( now == null && numbers[i] == 0 ) {
				//as after coming to a floor, where nothing had a number yet
				for ( Item item : items ) {
					if ( alike( item ).equals( alike( was ) ) ) {
						now = item;
						break;
					}
				}
			}
			if ( now != null ) {
				Dungeon.quickslot.setSlot( i, now );
			} else if ( was.stackable ) {
				//ran out: what stands in its place waits for more of its kind
				Dungeon.quickslot.setSlot( i, was.quantity() > 0 ? was.virtual() : was );
			}
		}

		//and a stand-in is filled by the first of its kind that is back
		for ( int i = 0; i < slots.length; i++ ) {
			Item standIn = Dungeon.quickslot.getItem( i );
			if ( standIn == null || standIn.quantity() > 0 ) continue;
			for ( Item item : items ) {
				if ( item.isSimilar( standIn ) ) {
					Dungeon.quickslot.setSlot( i, item );
					break;
				}
			}
		}
	}

	/** A sprite walks over to where its character got to, if that is a step. Otherwise it is simply there. */
	private static void walk( CharSprite sprite, int from, int to ) {
		if ( sprite == null || sprite.parent == null || from == to ) return;
		sprite.interruptMotion();
		int width = Dungeon.level.width();
		if ( from >= 0 && Math.abs( from % width - to % width ) <= 1 && Math.abs( from / width - to / width ) <= 1 ) {
			sprite.place( from );
			sprite.move( from, to );
		} else {
			sprite.place( to );
		}
	}

	/** Shows what the host's game saw: a swing, or a text floating up over someone. */
	private static void play( JSONObject act ) {
		Actor actor = Actor.findById( act.optInt( NetProtocol.ID, -1 ) );
		if ( !( actor instanceof Char ) ) return;
		CharSprite sprite = ( (Char) actor ).sprite;
		if ( sprite == null ) return;

		String kind = act.optString( LanCodec.KIND, "" );
		int cell = act.optInt( LanCodec.CELL, -1 );
		if ( LanCodec.TEXT.equals( kind ) ) {
			sprite.showStatusWithIcon( act.optInt( LanCodec.COLOR, CharSprite.DEFAULT ),
					act.optString( NetProtocol.TEXT, "" ), act.optInt( LanCodec.ICON, FloatingText.NO_ICON ) );
		} else if ( LanCodec.ATTACK.equals( kind ) ) {
			sprite.attack( cell );
		} else if ( LanCodec.ZAP.equals( kind ) ) {
			sprite.zap( cell );
		} else if ( LanCodec.OPERATE.equals( kind ) ) {
			sprite.operate( cell );
		}
	}

	/** The names of a JSON object's fields. */
	private static ArrayList<String> keys( JSONObject object ) {
		ArrayList<String> keys = new ArrayList<>();
		Iterator<String> names = object.keys();
		while ( names.hasNext() ) {
			keys.add( names.next() );
		}
		return keys;
	}

	/** The cells listed under a kind of thing that is gone. */
	private static int[] cells( JSONObject goneFrom, String kind ) {
		JSONArray list = goneFrom.optJSONArray( kind );
		if ( list == null ) return new int[0];
		int[] cells = new int[list.length()];
		for ( int i = 0; i < cells.length; i++ ) {
			cells[i] = list.getInt( i );
		}
		return cells;
	}
}
