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
import com.shatteredpixel.shatteredpixeldungeon.actors.Char;
import com.shatteredpixel.shatteredpixeldungeon.actors.blobs.Blob;
import com.shatteredpixel.shatteredpixeldungeon.actors.buffs.Light;
import com.shatteredpixel.shatteredpixeldungeon.actors.hero.Hero;
import com.shatteredpixel.shatteredpixeldungeon.actors.hero.HeroClass;
import com.shatteredpixel.shatteredpixeldungeon.actors.hero.Party;
import com.shatteredpixel.shatteredpixeldungeon.actors.hero.Talent;
import com.shatteredpixel.shatteredpixeldungeon.items.Heap;
import com.shatteredpixel.shatteredpixeldungeon.items.Item;
import com.shatteredpixel.shatteredpixeldungeon.items.artifacts.AlchemistsToolkit;
import com.shatteredpixel.shatteredpixeldungeon.journal.Notes;
import com.shatteredpixel.shatteredpixeldungeon.levels.Level;
import com.shatteredpixel.shatteredpixeldungeon.levels.Terrain;
import com.shatteredpixel.shatteredpixeldungeon.plants.Plant;
import com.shatteredpixel.shatteredpixeldungeon.levels.traps.Trap;
import com.shatteredpixel.shatteredpixeldungeon.messages.Messages;
import com.shatteredpixel.shatteredpixeldungeon.scenes.CellSelector;
import com.shatteredpixel.shatteredpixeldungeon.scenes.GameScene;
import com.shatteredpixel.shatteredpixeldungeon.ui.LanWindows;
import com.shatteredpixel.shatteredpixeldungeon.ui.Window;
import com.shatteredpixel.shatteredpixeldungeon.utils.GLog;
import com.shatteredpixel.shatteredpixeldungeon.windows.WndBag;
import com.watabou.utils.Bundlable;
import com.watabou.utils.Bundle;
import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.function.ToIntFunction;

/**
 * The host's side of a run that is played by everyone in the room. The game runs here and
 * nowhere else: the other players only send orders, and what they see of the world is what
 * goes out from here, a few times a second, as whatever changed since the time before.
 *
 * Everything here runs on the render thread under the logic lock, as the game does, except
 * for what the game's own thread notes while a turn is being played out.
 */
public final class LanHost {

	/** Why a player who got no hero got none. */
	public static final String NO_HERO = "no_hero";
	/** Why what a player wanted of the alchemy pot didn't happen. */
	public static final String NO_POT = "no_pot";
	/** Why there is no run left to be shown to the other players. */
	public static final String OVER   = "over";

	//how often everyone else is told what the floor is like now
	private static final float FRAME_EVERY = 0.1f;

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
	/** True while a floor of the run is on screen. In between floors the game is busy elsewhere. */
	private static boolean showing;

	//what everyone was last told about the floor, so that only what changed goes out again
	private static final LanCodec.Sent chars = new LanCodec.Sent();
	private static final LanCodec.Sent heroes = new LanCodec.Sent();
	private static final LanCodec.Sent heaps = new LanCodec.Sent();
	private static final LanCodec.Sent plants = new LanCodec.Sent();
	private static final LanCodec.Sent traps = new LanCodec.Sent();
	/** Each player's own hero, by player id. */
	private static final LanCodec.Sent mine = new LanCodec.Sent();
	private static final HashMap<String, String> blobs = new HashMap<>();
	private static int[] mapSent;
	private static String visitedSent = "";
	private static String mappedSent = "";
	private static String notesSent = "";
	private static int goldSent = Integer.MIN_VALUE;
	private static int energySent = Integer.MIN_VALUE;
	private static boolean lockedKnown;
	private static boolean lockedSent;

	private static float untilFrame;

	//how long the changes to a floor wait, at most, for everyone to have read it back
	private static final float READ_BY = 20f;
	/** Whoever is still reading the floor back, and so can't be told yet what changes on it. */
	private static final HashSet<Integer> reading = new HashSet<>();
	private static float untilRead;
	private static boolean holding;

	//what was seen on the floor since the last frame: swings, and texts floating over characters
	private static final ArrayList<JSONObject> acts = new ArrayList<>();

	/** The number that each thing another player's hero carries is known by, see LanCodec.Refs. */
	private static final LanCodec.Refs<Item> items = new LanCodec.Refs<>();
	/** True while one player's own hero is written down to go to them, which is when their things get numbers. */
	private static volatile boolean tagging;

	//what the game is waiting for a player to pick on their own screen, by player id, and which time it was asked
	private static final HashMap<Integer, CellSelector.Listener> targets = new HashMap<>();
	private static final HashMap<Integer, WndBag.ItemSelector> picks = new HashMap<>();
	private static final HashMap<Integer, Integer> asks = new HashMap<>();
	private static int asked;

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
		showing = false;
		heroesGiven = false;
		holding = false;
		reading.clear();
		owners.clear();
		classes.clear();
		waiting.clear();
		items.clear();
		floorGone();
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

		//nothing of the floor before is known to have been sent
		floorGone();
		showing = true;

		if ( !heroesGiven ) {
			heroesGiven = true;
			giveHeroes();
		}
		sendLevel();
		//nothing more goes out until each of them has the floor on screen: whatever went before
		//they had it would be lost on them, and what changed would never be said again
		reading.clear();
		for ( Net.Player player : Net.players() ) {
			if ( player.id != Net.HOST_ID && heroOf( player.id ) != null ) reading.add( player.id );
		}
		untilRead = READ_BY;
		holding = !reading.isEmpty();
		untilFrame = 0;
	}

	/** The floor is going away, so nothing of it counts as having been sent, or as being shown. */
	public static void leftLevel() {
		showing = false;
		floorGone();
	}

	/** The floor is gone, and nothing of it is shown or waited for any more. */
	private static void floorGone() {
		forget();
		//whatever the game was waiting for a player to pick belonged to the floor before
		targets.clear();
		picks.clear();
		asks.clear();
		LanWindows.close();
		synchronized ( acts ) {
			acts.clear();
		}
	}

	/** Nothing of the floor counts as having been sent, so that the next frame tells all of it. */
	private static void forget() {
		chars.clear();
		heroes.clear();
		heaps.clear();
		plants.clear();
		traps.clear();
		mine.clear();
		blobs.clear();
		mapSent = null;
		visitedSent = "";
		mappedSent = "";
		notesSent = "";
		goldSent = Integer.MIN_VALUE;
		energySent = Integer.MIN_VALUE;
		lockedKnown = false;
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

	// **********************
	// *** What changed ***
	// **********************

	/** Called once a frame by the game, with the logic held. */
	public static void tick( float elapsed ) {
		//while another floor is being read back the game's own thread is busy with it, and must be left alone
		if ( !showing || !Net.isHost() ) return;

		//the windows kept for the other players go on as if they were shown
		LanWindows.update();
		LanWindows.sweep();

		//nothing of the floor goes out until everyone has read it back, or has had long enough to
		if ( holding ) {
			if ( !reading.isEmpty() && untilRead > 0 ) {
				untilRead -= elapsed;
				return;
			}
			holding = false;
			//so that the next frame tells all of it, whatever went on in the meantime
			forget();
			untilFrame = 0;
		}

		untilFrame -= elapsed;
		if ( untilFrame > 0 ) return;
		untilFrame = FRAME_EVERY;
		frame();
	}

	/** Tells everyone else what changed on the floor since they were last told. */
	public static void frame() {
		Level level = Dungeon.level;
		if ( holding || !showing || !Net.isHost() || level == null || Party.local() == null ) return;

		//the floor is explored through everyone's eyes, wherever they stand
		for ( Hero other : Party.others() ) {
			if ( other.isAlive() ) Dungeon.asHero( other, () -> Dungeon.observe() );
		}

		JSONObject frame = LanCodec.msg( LanCodec.FRAME )
				.put( LanCodec.NOW, Actor.now() )
				.put( LanCodec.GOLD, Dungeon.gold )
				.put( LanCodec.ENERGY, Dungeon.energy );

		//nothing of the map counts as sent until there was one, which is when all of it goes out
		if ( mapSent == null || mapSent.length != level.length() ) mapSent = new int[level.length()];
		JSONArray map = LanCodec.changes( level.map, mapSent );
		if ( map.length() > 0 ) frame.put( LanCodec.MAP, map );
		String visited = LanCodec.bits( level.visited );
		if ( !visited.equals( visitedSent ) ) frame.put( LanCodec.VISITED, visitedSent = visited );
		String mapped = LanCodec.bits( level.mapped );
		if ( !mapped.equals( mappedSent ) ) frame.put( LanCodec.MAPPED, mappedSent = mapped );
		if ( !lockedKnown || level.locked != lockedSent ) frame.put( LanCodec.LOCKED, lockedSent = level.locked );
		lockedKnown = true;

		//everyone on the floor but the heroes, each known by their id
		ArrayList<Object> changed = new ArrayList<>();
		ArrayList<Integer> gone = new ArrayList<>();
		HashSet<Integer> around = new HashSet<>();
		for ( Char ch : Actor.chars() ) {
			if ( ch instanceof Hero ) continue;
			around.add( ch.id() );
			remember( chars, ch.id(), ch, changed );
		}
		gone.addAll( chars.gone( around ) );

		//and the heroes, without what they carry: that goes to whoever plays them
		ArrayList<Object> heroesChanged = new ArrayList<>();
		HashSet<Integer> here = new HashSet<>();
		for ( Hero hero : Party.heroes() ) {
			here.add( hero.id() );
			JSONObject saved = LanCodec.saved( hero );
			LanCodec.stripBelongings( saved );
			String shown = saved.toString();
			if ( !heroes.differs( hero.id(), shown ) ) continue;
			heroes.sent( hero.id(), shown );
			heroesChanged.add( new JSONArray().put( hero.id() ).put( saved ) );
		}
		heroes.gone( here );

		if ( !changed.isEmpty() ) frame.put( LanCodec.CHARS, new JSONArray( changed ) );
		if ( !gone.isEmpty() ) frame.put( LanCodec.GONE, new JSONArray( gone ) );
		if ( !heroesChanged.isEmpty() ) frame.put( LanCodec.HEROES, new JSONArray( heroesChanged ) );

		JSONObject goneFrom = new JSONObject();
		JSONObject heapsChanged = changed( heaps, level.heaps.valueList(), heap -> heap.pos, goneFrom, LanCodec.HEAPS );
		if ( heapsChanged.length() > 0 ) frame.put( LanCodec.HEAPS, heapsChanged );
		JSONObject plantsChanged = changed( plants, level.plants.valueList(), plant -> plant.pos, goneFrom, LanCodec.PLANTS );
		if ( plantsChanged.length() > 0 ) frame.put( LanCodec.PLANTS, plantsChanged );
		JSONObject trapsChanged = changed( traps, level.traps.valueList(), trap -> trap.pos, goneFrom, LanCodec.TRAPS );
		if ( trapsChanged.length() > 0 ) frame.put( LanCodec.TRAPS, trapsChanged );
		if ( goneFrom.length() > 0 ) frame.put( LanCodec.GONE_FROM, goneFrom );

		JSONArray blobsChanged = new JSONArray();
		for ( Blob blob : level.blobs.values() ) {
			String name = blob.getClass().getName();
			JSONObject saved = LanCodec.saved( blob );
			String text = saved.toString();
			if ( text.equals( blobs.get( name ) ) ) continue;
			blobs.put( name, text );
			blobsChanged.put( saved );
		}
		if ( blobsChanged.length() > 0 ) frame.put( LanCodec.BLOBS, blobsChanged );

		Bundle notes = new Bundle();
		Notes.storeInBundle( notes );
		String notesText = notes.toString();
		if ( !notesText.equals( notesSent ) ) frame.put( LanCodec.NOTES, LanCodec.json( notes ) );
		notesSent = notesText;

		synchronized ( acts ) {
			if ( !acts.isEmpty() ) {
				frame.put( LanCodec.ACTS, new JSONArray( new ArrayList<>( acts ) ) );
				acts.clear();
			}
		}

		for ( Net.Player player : Net.players() ) {
			if ( player.id == Net.HOST_ID ) continue;

			Hero own = heroOf( player.id );
			if ( own == null ) continue;

			//everyone's hero but their own, which comes on its own, with what they carry
			JSONArray others = new JSONArray();
			for ( Object hero : heroesChanged ) {
				if ( ( (JSONArray) hero ).getInt( 0 ) != own.id() ) others.put( hero );
			}
			if ( others.length() > 0 ) frame.put( LanCodec.HEROES, others );
			else frame.remove( LanCodec.HEROES );

			//their things go with their numbers on them, so that the player can mean any one of them
			JSONObject saved = numbered( own );
			boolean ready = own.ready && own.curAction == null;
			//resting goes with it, as anything but a tap on the floor puts an end to that
			String text = ready + "/" + own.resting + saved.toString();
			if ( mine.differs( player.id, text ) ) {
				frame.put( LanCodec.ME, new JSONObject().put( LanCodec.SAVED, saved ).put( LanCodec.READY, ready )
						.put( LanCodec.RESTING, own.resting ) );
				mine.sent( player.id, text );
			} else {
				frame.remove( LanCodec.ME );
			}

			Net.sendGame( player.id, frame );
		}
	}

	/** Notes what was last said of something, and hands it on if that isn't what it is like now. */
	private static void remember( LanCodec.Sent sent, int id, Bundlable thing, ArrayList<Object> into ) {
		JSONObject saved = LanCodec.saved( thing );
		String text = saved.toString();
		if ( !sent.differs( id, text ) ) return;
		sent.sent( id, text );
		into.add( new JSONArray().put( id ).put( saved ) );
	}

	/**
	 * The heaps, plants or traps that aren't what they were last said to be, each under the
	 * cell it is on. The cells they are gone from go under their kind in goneFrom.
	 */
	private static <T extends Bundlable> JSONObject changed( LanCodec.Sent sent, List<T> around, ToIntFunction<T> cell, JSONObject goneFrom, String kind ) {
		JSONObject changed = new JSONObject();
		HashSet<Integer> cells = new HashSet<>();
		for ( T thing : around ) {
			int at = cell.applyAsInt( thing );
			cells.add( at );
			JSONObject saved = LanCodec.saved( thing );
			String text = saved.toString();
			if ( !sent.differs( at, text ) ) continue;
			sent.sent( at, text );
			changed.put( String.valueOf( at ), saved );
		}
		ArrayList<Integer> gone = sent.gone( cells );
		if ( !gone.isEmpty() ) goneFrom.put( kind, new JSONArray( gone ) );
		return changed;
	}

	/**
	 * Puts a number on a thing as it is written down to go to whoever plays its owner, so that
	 * they can say which one they mean. Called for everything the game ever writes down, and
	 * does nothing unless one player's own hero is being written just then.
	 */
	public static void tag( Item item, Bundle bundle ) {
		if ( !tagging ) return;
		bundle.put( LanCodec.REF, items.of( item ) );
	}

	/** The hero as the game saves them, with a number on everything they carry. */
	private static JSONObject numbered( Hero hero ) {
		tagging = true;
		try {
			return LanCodec.saved( hero );
		} finally {
			tagging = false;
		}
	}

	// **********************
	// *** What comes back ***
	// **********************

	/**
	 * What a player wants their hero to do, which only the host's game can carry out. Nothing
	 * is done that the game wouldn't let them do on their own screen, whatever is sent.
	 */
	public static void order( int from, JSONObject msg ) {
		//word that a player has the floor on screen, from when changes to it can go out to them
		if ( LanCodec.READ.equals( msg.optString( LanCodec.KIND, "" ) ) ) {
			reading.remove( Integer.valueOf( from ) );
			return;
		}

		Level level = Dungeon.level;
		Hero hero = heroOf( from );
		if ( !showing || !Net.isHost() || level == null || hero == null || !hero.isAlive() ) return;

		String kind = msg.optString( LanCodec.KIND, "" );
		if ( kind.isEmpty() ) {
			//to walk there, to hit what stands there, or to deal with it
			int cell = msg.optInt( LanCodec.CELL, -1 );
			//nothing is done from inside a pot, and nothing outside the floor
			if ( cell < 0 || cell >= level.length() || level.map[hero.pos] == Terrain.ALCHEMY ) return;
			//the pot is a scene of its own, which only someone at this machine can be in
			if ( level.map[cell] == Terrain.ALCHEMY ) {
				Net.sendGame( from, LanCodec.msg( LanCodec.NOTE ).put( LanCodec.REASON, NO_POT ) );
				return;
			}
			//the same way a tap reaches the player's own hero
			Dungeon.asHero( hero, () -> {
				if ( hero.handle( cell ) ) hero.next();
			} );
		} else if ( LanCodec.USE.equals( kind ) ) {
			Item item = items.get( msg.optInt( LanCodec.REF, 0 ) );
			String action = msg.optString( LanCodec.ACTION, "" );
			//nothing is used that isn't theirs, nor in a way it doesn't have
			if ( item == null || !hero.belongings.contains( item ) || !item.actions( hero ).contains( action ) ) return;
			//and nothing is brewed, as that takes the player into the pot
			if ( item instanceof AlchemistsToolkit && AlchemistsToolkit.AC_BREW.equals( action ) ) {
				Net.sendGame( from, LanCodec.msg( LanCodec.NOTE ).put( LanCodec.REASON, NO_POT ) );
				return;
			}
			Dungeon.asHero( hero, () -> hero.useItem( item, action ) );
		} else if ( LanCodec.TALENT.equals( kind ) ) {
			Talent talent = talent( msg.optString( NetProtocol.NAME, "" ) );
			if ( talent == null ) return;
			for ( int tier = 0; tier + 1 < Talent.tierLevelThresholds.length && tier < hero.talents.size(); tier++ ) {
				//a point of that tier is theirs to spend, on a talent of that tier
				if ( hero.talents.get( tier ).containsKey( talent ) && hero.talentPointsAvailable( tier + 1 ) > 0 ) {
					Dungeon.asHero( hero, () -> hero.upgradeTalent( talent ) );
					break;
				}
			}
		} else if ( LanCodec.REST.equals( kind ) ) {
			if ( standing( hero ) ) Dungeon.asHero( hero, () -> hero.rest( msg.optBoolean( LanCodec.FULL, false ) ) );
		} else if ( LanCodec.SEARCH.equals( kind ) ) {
			if ( standing( hero ) ) Dungeon.asHero( hero, () -> hero.search( true ) );
		} else if ( LanCodec.STOP.equals( kind ) ) {
			//the same way a tap or the back key stops the player's own hero, mid-stride or resting
			Dungeon.asHero( hero, () -> {
				hero.curAction = null;
				hero.resting = false;
			} );
		} else if ( LanCodec.TARGET.equals( kind ) ) {
			CellSelector.Listener listener = targets.remove( from );
			//an answer to an ask that is over, the game having asked again or moved on, is late
			if ( listener == null || !onTime( from, msg ) ) return;
			int cell = msg.optInt( LanCodec.CELL, -1 );
			Integer answer = cell >= 0 && cell < level.length() ? cell : null;
			//nothing picked is a step back, which the game is asked about with nothing
			Dungeon.asHero( hero, () -> listener.onSelect( answer ) );
		} else if ( LanCodec.CHOOSE.equals( kind ) ) {
			WndBag.ItemSelector selector = picks.remove( from );
			Item item = items.get( msg.optInt( LanCodec.REF, 0 ) );
			//only one of the player's own things is picked, if any at all
			if ( selector == null || !onTime( from, msg ) ) return;
			if ( item != null && !hero.belongings.contains( item ) ) return;
			Dungeon.asHero( hero, () -> selector.onSelect( item ) );
		} else if ( LanCodec.CLICK.equals( kind ) ) {
			Dungeon.asHero( hero, () -> LanWindows.click( from, hero, msg ) );
		} else {
			return;
		}
		frame();
	}

	/** Whether a hero stands waiting for orders, which is when they can be told to wait on or look around. */
	private static boolean standing( Hero hero ) {
		return hero.ready && hero.curAction == null;
	}

	/** The talent the game knows by that name, or null if it knows none. */
	private static Talent talent( String name ) {
		for ( Talent talent : Talent.values() ) {
			if ( talent.name().equals( name ) ) return talent;
		}
		return null;
	}

	/** Whether what a player sent back is the answer to what the game asked of them last. */
	private static boolean onTime( int player, JSONObject msg ) {
		Integer id = asks.remove( player );
		return id != null && id == msg.optInt( LanCodec.ASK, 0 );
	}

	// **********************
	// *** What the game waits for ***
	// **********************

	/**
	 * The game, busy with the hero that another player plays, wants a cell from them, as a
	 * target to throw at. They are asked on their own screen, where the pick is made as it
	 * always is, and it comes back as an order. Returns true if they were asked.
	 */
	public static boolean askCell( CellSelector.Listener listener ) {
		Integer player = player();
		if ( player == null ) return false;

		CellSelector.Listener waiting = targets.put( player, listener );
		if ( waiting != null ) waiting.onSelect( null );
		Net.sendGame( player, LanCodec.msg( LanCodec.TARGET ).put( LanCodec.ASK, ask( player ) )
				.put( NetProtocol.TEXT, listener.prompt() ) );
		return true;
	}

	/**
	 * The same for one of certain things their hero carries. Which ones there are to pick from
	 * is settled here, where the game knows, and sent along by number.
	 */
	public static boolean askItem( WndBag.ItemSelector selector ) {
		Integer player = player();
		if ( player == null ) return false;

		JSONArray refs = new JSONArray();
		for ( Item item : Dungeon.hero.belongings ) {
			if ( selector.itemSelectable( item ) ) refs.put( items.of( item ) );
		}
		WndBag.ItemSelector waiting = picks.put( player, selector );
		if ( waiting != null ) waiting.onSelect( null );

		Net.sendGame( player, LanCodec.msg( LanCodec.CHOOSE ).put( LanCodec.ASK, ask( player ) )
				.put( NetProtocol.TEXT, selector.textPrompt() ).put( LanCodec.REFS, refs ) );
		return true;
	}

	/** Notes that the game asks a player for something, and tells which time asking this is. */
	private static int ask( Integer player ) {
		int id = ++asked;
		asks.put( player, id );
		return id;
	}

	/** The player whose hero the game is busy with at this moment, if that is anyone's but the host's own. */
	private static Integer player() {
		if ( !showing || !Net.isHost() || Dungeon.hero == null ) return null;
		Integer player = owners.get( Dungeon.hero );
		if ( player == null ) return null;
		Hero hero = heroOf( player );
		return hero != null && hero.isAlive() ? player : null;
	}

	/**
	 * The run is over at the host's end, with the whole party fallen or the amulet taken:
	 * everyone else is told, and from here on there is no run of theirs to be shown.
	 */
	public static void over( boolean won ) {
		if ( !active ) return;
		Net.broadcastGame( LanCodec.msg( LanCodec.NOTE ).put( LanCodec.REASON, OVER ).put( LanCodec.WON, won ) );
		end();
		//and the room is somewhere to join again, for another run
		Net.reopen();
	}

	/**
	 * A player left the room in the middle of a run. Their hero waits where it stands, but
	 * nothing is waited for from them any more: not a cell, a thing, or what a window said.
	 */
	public static void gone( int player ) {
		if ( !active ) return;
		Integer id = player;
		CellSelector.Listener listener = targets.remove( id );
		WndBag.ItemSelector selector = picks.remove( id );
		asks.remove( id );
		reading.remove( Integer.valueOf( player ) );
		Hero hero = heroOf( player );
		if ( hero != null && hero.isAlive() ) {
			Dungeon.asHero( hero, () -> {
				if ( listener != null ) listener.onSelect( null );
				if ( selector != null ) selector.onSelect( null );
			} );
		}
		LanWindows.left( player, hero );
	}

	/** Whether another player is behind this hero, and plays it from their own machine. */
	public static boolean played( Hero hero ) {
		return hero != null && owners.containsKey( hero );
	}

	/**
	 * The game opened a window while busy with the hero that another player plays: it is kept
	 * for them to see on their own screen, and not shown here. Returns true if that's whose it was.
	 */
	public static boolean window( Window window ) {
		Integer player = player();
		if ( player == null || window == null ) return false;
		LanWindows.open( player, heroOf( player ), window );
		return true;
	}

	/** A character swung, zapped or worked at a cell: on everyone else's screens they are seen doing it too. */
	public static void saw( Char ch, String kind, int cell ) {
		if ( !active || ch == null ) return;
		synchronized ( acts ) {
			acts.add( new JSONObject().put( NetProtocol.ID, ch.id() ).put( LanCodec.KIND, kind ).put( LanCodec.CELL, cell ) );
		}
	}

	/** A text floated up over a character, a number of damage most likely. */
	public static void floated( Char ch, int color, String text, int icon ) {
		if ( !active || ch == null ) return;
		synchronized ( acts ) {
			acts.add( new JSONObject().put( NetProtocol.ID, ch.id() ).put( LanCodec.KIND, LanCodec.TEXT )
					.put( LanCodec.COLOR, color ).put( NetProtocol.TEXT, text ).put( LanCodec.ICON, icon ) );
		}
	}

	/**
	 * A line for the log came up while the game was busy with the hero that another player
	 * plays: it is theirs alone to read. Returns true if it was theirs.
	 */
	public static boolean logLine( String text ) {
		if ( !active || !Net.isHost() ) return false;
		Integer player = owners.get( Dungeon.hero );
		if ( player == null ) return false;
		Net.sendGame( player, LanCodec.msg( LanCodec.LOG ).put( NetProtocol.TEXT, text ) );
		return true;
	}
}
