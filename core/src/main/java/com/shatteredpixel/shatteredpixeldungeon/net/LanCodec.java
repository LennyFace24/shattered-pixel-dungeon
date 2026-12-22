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

import com.watabou.utils.Bundlable;
import com.watabou.utils.Bundle;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * How game state travels between the players of a LAN room. The host is the only one running
 * the game, so what the others see is the host's state: a floor arrives whole when it is
 * entered, and after that only what changed.
 *
 * Bundles are the game's own save format. Nothing here needs a game to be running, which is
 * what lets it be tried out in tests.
 */
public final class LanCodec {

	private LanCodec() {}

	// **********************
	// *** Game messages ***
	// **********************

	/**
	 * The kinds of game messages. They travel inside the room's envelopes, which is all
	 * NetProtocol looks after, and each names its kind in the same "t" field.
	 */

	/** A whole floor with the run around it, sent by the host on entering it. Everyone else enters it too. */
	public static final String LEVEL = "level";
	/** Something the host's game wants only this player to know. */
	public static final String NOTE  = "note";

	public static final String DEPTH  = "depth";
	public static final String BRANCH = "branch";
	public static final String SEED   = "seed";
	/** The run as a whole, zipped: everyone's hero, with the reader's own in the lead. */
	public static final String GAME   = "game";
	/** The floor with everything on it, zipped. */
	public static final String FLOOR  = "floor";
	/** What a note is about. */
	public static final String REASON = "reason";

	/** What changed on the floor since the last one. Sent several times a second while hosting. */
	public static final String FRAME = "frame";
	/** Something a player wants their hero to do, which only the host's game can carry out. */
	public static final String ORDER = "order";
	/** A line for the game log that is one player's alone to read. */
	public static final String LOG   = "log";
	/** The host's game is waiting for the player to pick a cell for their hero, on their own screen. */
	public static final String TARGET = "target";
	/** The same for one of certain things their hero carries. */
	public static final String CHOOSE = "choose";
	/** Which time the game asked, so that an answer to an ask that is over is known to be late. */
	public static final String ASK    = "ask";

	public static final String NOW     = "now";
	public static final String MAP     = "map";
	public static final String VISITED = "visited";
	public static final String MAPPED  = "mapped";
	/** Whether the floor's way out is sealed. */
	public static final String LOCKED  = "locked";
	/** Everyone on the floor but the heroes, each as their id and their saved self. */
	public static final String CHARS   = "chars";
	/** Those of them that are no more, by id. */
	public static final String GONE    = "gone";
	/** Heaps, plants and traps by the cell they are on, as their saved selves. */
	public static final String HEAPS   = "heaps";
	public static final String PLANTS  = "plants";
	public static final String TRAPS   = "traps";
	/** The cells that heaps, plants or traps are gone from, under the same three names. */
	public static final String GONE_FROM = "goneFrom";
	public static final String BLOBS   = "blobs";
	public static final String GOLD    = "gold";
	public static final String ENERGY  = "energy";
	/** The landmarks and keys of the run. */
	public static final String NOTES   = "notes";
	/** Swings and floating texts seen since the last frame. */
	public static final String ACTS    = "acts";
	/** The player's own hero as the host's game has them, see SAVED and READY. */
	public static final String ME      = "me";
	public static final String SAVED   = "saved";
	/** Whether a hero stands waiting for their player's orders. */
	public static final String READY   = "ready";
	/** Everyone's hero but the player's own, each as their id and their saved self. */
	public static final String HEROES  = "heroes";

	//of an order, and of an act
	public static final String KIND   = "kind";
	public static final String CELL   = "cell";
	//of an act
	public static final String COLOR  = "color";
	public static final String ICON   = "icon";
	public static final String ATTACK  = "attack";
	public static final String ZAP     = "zap";
	public static final String OPERATE = "operate";
	public static final String TEXT    = "text";
	//of an order
	/** What else an order is about. A cell on its own is simply one to go to. */
	public static final String USE    = "use";
	public static final String TALENT = "talent";
	public static final String REST   = "rest";
	public static final String SEARCH = "search";
	/** To stop where the hero is, mid-stride or resting, as a tap or the back key does for the player's own hero. */
	public static final String STOP   = "stop";
	/** Word from a player that the floor is on their screen, from when changes to it can go out to them. */
	public static final String READ   = "read";
	/** What a thing is to be used as: the name of one of its actions. */
	public static final String ACTION = "action";
	/** Whether to go on resting until something comes up. */
	public static final String FULL   = "full";
	/** Whether a player's own hero is resting until something comes up. */
	public static final String RESTING = "resting";
	/** Whether a run that is over was won. */
	public static final String WON    = "won";
	/** The number the host knows a thing by that has none of its own, see Refs. */
	public static final String REF    = "ref";
	/** The numbers of the things there are to pick from. */

	public static final String REFS   = "refs";

	/** A window that the game opened while busy with the hero another player plays, sent as what it is made of. */
	public static final String WINDOW = "window";
	/** An order that says what a player did on such a window. */
	public static final String CLICK  = "click";

	//of a window, of what it is made of, and of what is done on it
	public static final String WIN       = "win";
	public static final String WIDTH     = "width";
	public static final String HEIGHT    = "height";
	public static final String CHROME    = "chrome";
	public static final String TREE      = "tree";
	public static final String X         = "x";
	public static final String Y         = "y";
	public static final String W         = "w";
	public static final String H         = "h";
	/** How a drawn piece is shaded and lit, the way the game draws: its eight numbers. */
	public static final String TINT      = "tint";
	public static final String SCALE     = "scale";
	public static final String FLIP      = "flip";
	public static final String KIDS      = "kids";
	public static final String CONTENT   = "content";
	public static final String SCROLL    = "scroll";
	public static final String SIZE      = "size";
	public static final String ALIGN     = "align";
	public static final String MULTILINE = "multiline";
	public static final String MAX_WIDTH = "maxWidth";
	public static final String TEXTURE   = "texture";
	public static final String MARGIN    = "margin";
	public static final String CLASS     = "class";

	//what a piece of a window is: the rest of what it is, is in what it holds
	public static final int GROUP     = 0;
	/** Something to press: a button, or a thing lying in a list to be picked. */
	public static final int BUTTON    = 1;
	/** A block of writing that breaks into lines. */
	public static final int WRITING   = 2;
	/** A line in the small pixel font, such as how many there are of a thing. */
	public static final int LETTERING = 3;
	/** A still picture out of a texture. */
	public static final int PICTURE   = 4;
	/** A frame that stretches, keeping the same corners however big it is. */
	public static final int PATCH     = 5;
	/** One colour all over, however big it is drawn. */
	public static final int BLOCK     = 6;
	/** Someone in the dungeon, drawn as they stand about on their own. */
	public static final int SPRITE    = 7;
	/** A part that scrolls over what it holds. */
	public static final int SCROLLER  = 8;

	/** The name a saved object carries of its class. */
	public static final String CLASS_NAME = "__className";
	/** The keys under which a saved hero holds what they carry but don't show. What they wear stays in. */
	private static final String[] BELONGINGS = { "artifact", "misc", "ring", "second_wep", "items" };

	/** A game message of the given kind. */
	public static JSONObject msg( String kind ) {
		return NetProtocol.msg( kind );
	}

	/** Something on the floor as it is saved, in the shape the save system reads back. */
	public static JSONObject saved( Bundlable thing ) {
		Bundle one = new Bundle();
		one.put( Bundle.DEFAULT_KEY, thing );
		return one.toJson().getJSONObject( Bundle.DEFAULT_KEY );
	}

	/** What saved made, read back into a new object. */
	public static Bundlable thing( JSONObject saved ) {
		return Bundle.wrap( new JSONObject().put( Bundle.DEFAULT_KEY, saved ) ).get( Bundle.DEFAULT_KEY );
	}

	/** Takes out of a saved hero what they carry, as that is nobody else's to be sent. */
	public static void stripBelongings( JSONObject saved ) {
		for ( String key : BELONGINGS ) saved.remove( key );
	}

	// **********************
	// *** Bundles ***
	// **********************

	/** A bundle as it goes inside a message, as plain JSON. */
	public static JSONObject json( Bundle bundle ) {
		return bundle.toJson();
	}

	/** The bundle in a message, or null if there is none there. */
	public static Bundle bundle( JSONObject msg, String key ) {
		Object data = msg.opt( key );
		if ( !( data instanceof JSONObject ) ) return null;
		return Bundle.wrap( data );
	}

	/** A bundle as small as it goes: zipped and written in plain text. For the rare big message. */
	public static String zip( Bundle bundle ) {
		String json = bundle.toJson().toString();
		ByteArrayOutputStream bytes = new ByteArrayOutputStream( json.length() / 2 );
		try ( GZIPOutputStream zip = new GZIPOutputStream( bytes );
		      Writer out = new OutputStreamWriter( zip, StandardCharsets.UTF_8 ) ) {
			out.write( json );
		} catch ( IOException e ) {
			//writing to memory can't fail
			throw new IllegalStateException( e );
		}
		return encode( bytes.toByteArray() );
	}

	/** What zip made. Throws an IOException if it isn't that. */
	public static Bundle unzip( String text ) throws IOException {
		try ( GZIPInputStream zip = new GZIPInputStream( new ByteArrayInputStream( decode( text ) ) );
		      BufferedReader in = new BufferedReader( new InputStreamReader( zip, StandardCharsets.UTF_8 ) ) ) {
			//line breaks only ever sit between tokens in JSON, so losing them loses nothing
			StringBuilder json = new StringBuilder();
			String line;
			while ( ( line = in.readLine() ) != null ) json.append( line );
			Object data;
			try {
				data = new JSONTokener( json.toString() ).nextValue();
			} catch ( JSONException e ) {
				throw new IOException( "not a bundle", e );
			}
			if ( !( data instanceof JSONObject ) ) throw new IOException( "not a bundle" );
			return Bundle.wrap( data );
		}
	}

	// **********************
	// *** Base64 ***
	// **********************

	private static final char[] DIGITS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".toCharArray();
	/** What each base64 character stands for, or -1. */
	private static final int[] VALUES = new int[128];
	static {
		for ( int i = 0; i < VALUES.length; i++ ) VALUES[i] = -1;
		for ( int i = 0; i < DIGITS.length; i++ ) VALUES[DIGITS[i]] = i;
	}

	/**
	 * Bytes as base64 with padding, exactly as java.util.Base64 writes them. That class only
	 * came to Android with API 26, and the game runs on 21.
	 */
	public static String encode( byte[] data ) {
		StringBuilder out = new StringBuilder( ( data.length + 2 ) / 3 * 4 );
		for ( int i = 0; i < data.length; i += 3 ) {
			int left = data.length - i;
			int first = data[i] & 0xff;
			int second = left > 1 ? data[i + 1] & 0xff : 0;
			int third = left > 2 ? data[i + 2] & 0xff : 0;
			out.append( DIGITS[first >>> 2] );
			out.append( DIGITS[( first & 3 ) << 4 | second >>> 4] );
			out.append( left > 1 ? DIGITS[( second & 15 ) << 2 | third >>> 6] : '=' );
			out.append( left > 2 ? DIGITS[third & 63] : '=' );
		}
		return out.toString();
	}

	/** The bytes behind such text. Throws IllegalArgumentException if it isn't base64. */
	public static byte[] decode( String text ) {
		//only the end can be padded
		int end = text.length();
		while ( end > 0 && text.charAt( end - 1 ) == '=' ) end--;

		ByteArrayOutputStream out = new ByteArrayOutputStream( Math.max( 0, ( end - 1 ) * 3 / 4 + 1 ) );
		int buffer = 0, bits = 0;
		for ( int i = 0; i < end; i++ ) {
			char c = text.charAt( i );
			int value = c < VALUES.length ? VALUES[c] : -1;
			if ( value < 0 ) throw new IllegalArgumentException( "not base64: '" + c + "'" );
			buffer = buffer << 6 | value;
			bits += 6;
			if ( bits >= 8 ) {
				bits -= 8;
				out.write( buffer >>> bits & 0xff );
			}
		}
		return out.toByteArray();
	}

	// **********************
	// *** One yes or no per cell ***
	// **********************

	/** Eight cells to a byte, the first cell in the lowest bit of the first byte. */
	public static String bits( boolean[] cells ) {
		byte[] bytes = new byte[( cells.length + 7 ) / 8];
		for ( int cell = 0; cell < cells.length; cell++ ) {
			if ( cells[cell] ) bytes[cell >>> 3] |= (byte) ( 1 << ( cell & 7 ) );
		}
		return encode( bytes );
	}

	/** What bits made, for a map of the given length. Cells past the text are no. */
	public static boolean[] bits( String text, int length ) {
		byte[] bytes = decode( text );
		boolean[] cells = new boolean[length];
		for ( int cell = 0; cell < length && cell >>> 3 < bytes.length; cell++ ) {
			cells[cell] = ( bytes[cell >>> 3] & 1 << ( cell & 7 ) ) != 0;
		}
		return cells;
	}

	// **********************
	// *** What changed ***
	// **********************

	/**
	 * The cells of the map whose value isn't what was last sent, as cell and value one after
	 * the other. The last sent map is brought up to date along the way.
	 */
	public static JSONArray changes( int[] now, int[] sent ) {
		JSONArray changes = new JSONArray();
		for ( int cell = 0; cell < now.length; cell++ ) {
			if ( now[cell] == sent[cell] ) continue;
			changes.put( cell ).put( now[cell] );
			sent[cell] = now[cell];
		}
		return changes;
	}

	/** Puts such changes into a map, and tells which cells they were, so that just those get redrawn. */
	public static ArrayList<Integer> apply( int[] map, JSONArray changes ) {
		ArrayList<Integer> cells = new ArrayList<>();
		for ( int i = 0; i + 1 < changes.length(); i += 2 ) {
			int cell = changes.optInt( i, -1 );
			if ( cell < 0 || cell >= map.length ) continue;
			map[cell] = changes.optInt( i + 1, map[cell] );
			cells.add( cell );
		}
		return cells;
	}

	/**
	 * What was last sent of a set of things that each have an id and a text that changes
	 * whenever they do, so that the next time round only what is new or different gets sent.
	 */
	public static final class Sent {

		private final HashMap<Integer, String> last = new HashMap<>();

		/** True if this isn't what was last sent for that id, including if nothing ever was. */
		public boolean differs( int id, String text ) {
			String was = last.get( id );
			return was == null || !was.equals( text );
		}

		/** Takes note of what went out for that id. */
		public void sent( int id, String text ) {
			last.put( id, text );
		}

		/** The ids that went out before but aren't around any more, and shouldn't be shown either. */
		public ArrayList<Integer> gone( Collection<Integer> around ) {
			ArrayList<Integer> gone = new ArrayList<>();
			for ( int id : last.keySet() ) {
				if ( !around.contains( id ) ) gone.add( id );
			}
			last.keySet().removeAll( gone );
			return gone;
		}

		/** Forgets everything, as when a new floor makes all of it out of date. */
		public void clear() {
			last.clear();
		}
	}

	// **********************
	// *** Numbers ***
	// **********************

	/**
	 * Numbers for things that have no id of their own to go by, such as what a hero carries,
	 * so that whoever plays the hero can say which one they mean and the host knows. A thing
	 * keeps its number for as long as the run lasts, and no number is ever anything else's.
	 */
	public static final class Refs<T> {

		private final IdentityHashMap<T, Integer> numbers = new IdentityHashMap<T, Integer>();
		private final HashMap<Integer, T> things = new HashMap<Integer, T>();
		private int next = 1;

		/** The thing's number, which it gets first if it has none. */
		public int of( T thing ) {
			Integer number = numbers.get( thing );
			if ( number == null ) {
				number = next++;
				numbers.put( thing, number );
				things.put( number, thing );
			}
			return number;
		}

		/** The thing that has a number, or null if nothing here does. */
		public T get( int number ) {
			return things.get( number );
		}

		/** Forgets everything, and starts the numbers over. */
		public void clear() {
			numbers.clear();
			things.clear();
			next = 1;
		}
	}
}
