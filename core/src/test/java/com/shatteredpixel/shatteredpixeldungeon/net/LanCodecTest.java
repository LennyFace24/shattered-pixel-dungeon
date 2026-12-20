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
import org.json.JSONObject;
import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashSet;
import java.util.Random;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * How the host's game state is packed for the other players. The base64 is tried against what
 * Java itself writes, so that it isn't only agreeing with itself.
 */
public class LanCodecTest {

	@Test
	public void bytesComeBackExactlyAsTheyWent() {
		//every length up to two full groups, and on past the block size of a checksum
		Random random = new Random( 42 );
		for ( int length = 0; length < 300; length++ ) {
			byte[] bytes = new byte[length];
			random.nextBytes( bytes );
			String text = LanCodec.encode( bytes );
			assertEquals( "the same as Java writes it", Base64.getEncoder().encodeToString( bytes ), text );
			assertArrayEquals( bytes, LanCodec.decode( text ) );
			assertArrayEquals( "and Java's own text reads the same", bytes,
					LanCodec.decode( Base64.getEncoder().encodeToString( bytes ) ) );
		}
	}

	@Test
	public void theWellKnownSpellingsAreTheOnesUsed() {
		assertEquals( "", LanCodec.encode( new byte[0] ) );
		assertEquals( "Zg==", LanCodec.encode( "f".getBytes( StandardCharsets.US_ASCII ) ) );
		assertEquals( "Zm8=", LanCodec.encode( "fo".getBytes( StandardCharsets.US_ASCII ) ) );
		assertEquals( "Zm9v", LanCodec.encode( "foo".getBytes( StandardCharsets.US_ASCII ) ) );
		assertEquals( "+/8=", LanCodec.encode( new byte[]{ (byte) 0xfb, (byte) 0xff } ) );
	}

	@Test
	public void textThatIsntBase64IsRefused() {
		for ( String text : new String[]{ "Zm9v!", "Z=g=", " 你好", "Zm9v\n", "ÿ", "" } ) {
			if ( text.isEmpty() ) {
				//nothing at all is nothing, and not a mistake
				assertEquals( 0, LanCodec.decode( text ).length );
				continue;
			}
			try {
				LanCodec.decode( text );
				fail( "'" + text + "' was taken for base64" );
			} catch ( IllegalArgumentException e ) {
				//that is what was wanted
			}
		}
	}

	@Test
	public void everyCellKeepsItsOwnYesOrNo() {
		Random random = new Random( 7 );
		for ( int length : new int[]{ 0, 1, 7, 8, 9, 31, 32, 33, 1024, 4096 } ) {
			boolean[] cells = new boolean[length];
			for ( int i = 0; i < length; i++ ) cells[i] = random.nextBoolean();
			assertArrayEquals( cells, LanCodec.bits( LanCodec.bits( cells ), length ) );
		}
		//the first eight cells are one byte, the first cell in the lowest bit
		assertEquals( "AQ==", LanCodec.bits( new boolean[]{ true, false, false, false, false, false, false, false } ) );
		assertEquals( "gA==", LanCodec.bits( new boolean[]{ false, false, false, false, false, false, false, true } ) );
		//a longer map than the text was made for reads as no
		assertFalse( LanCodec.bits( "AQ==", 100 )[50] );
	}

	@Test
	public void onlyTheCellsThatDifferAreSent() {
		int[] now = { 1, 2, 3, 4, 5 };
		int[] sent = { 1, 9, 3, 9, 5 };
		JSONArray changes = LanCodec.changes( now, sent );
		assertEquals( 4, changes.length() );
		assertEquals( 1, changes.getInt( 0 ) );
		assertEquals( 2, changes.getInt( 1 ) );
		assertEquals( 3, changes.getInt( 2 ) );
		assertEquals( 4, changes.getInt( 3 ) );
		//and what went out counts as known from now on
		assertEquals( 0, LanCodec.changes( now, sent ).length() );

		int[] map = { 1, 9, 3, 9, 5 };
		ArrayList<Integer> redraw = LanCodec.apply( map, changes );
		assertArrayEquals( now, map );
		assertEquals( Arrays.asList( 1, 3 ), redraw );

		//cells outside the map are dropped, whatever a broken message says
		JSONArray junk = new JSONArray().put( -5 ).put( 1 ).put( 99 ).put( 2 ).put( 50 );
		assertTrue( LanCodec.apply( map, junk ).isEmpty() );
		assertArrayEquals( now, map );
	}

	@Test
	public void whatWasSentIsRememberedSoThatOnlyChangesGoOutAgain() {
		LanCodec.Sent sent = new LanCodec.Sent();
		assertTrue( "never sent before", sent.differs( 1, "a" ) );
		sent.sent( 1, "a" );
		assertFalse( sent.differs( 1, "a" ) );
		assertTrue( "changed since", sent.differs( 1, "b" ) );
		assertTrue( sent.differs( 2, "a" ) );

		//whoever isn't around any more is gone, and only gets said so once
		sent.sent( 2, "a" );
		sent.sent( 3, "c" );
		HashSet<Integer> around = new HashSet<>( Arrays.asList( 1, 2 ) );
		assertEquals( Arrays.asList( 3 ), sent.gone( around ) );
		assertTrue( sent.gone( around ).isEmpty() );
		assertTrue( "3 was forgotten along with the rest", sent.differs( 3, "c" ) );

		sent.clear();
		assertTrue( sent.differs( 1, "a" ) );
	}

	/** Anything on the floor with a state a save can tell apart. */
	public static class Thing implements Bundlable {
		public int count;

		@Override
		public void storeInBundle( Bundle bundle ) {
			bundle.put( "count", count );
		}

		@Override
		public void restoreFromBundle( Bundle bundle ) {
			count = bundle.getInt( "count" );
		}
	}

	@Test
	public void somethingOnTheFloorTravelsTheWayTheSaveSystemKeepsIt() {
		Thing thing = new Thing();
		thing.count = 7;

		JSONObject saved = LanCodec.saved( thing );
		assertEquals( "it says what it is", Thing.class.getName(), saved.getString( LanCodec.CLASS_NAME ) );

		Thing back = (Thing) LanCodec.thing( saved );
		assertEquals( 7, back.count );
		assertNotSame( "and comes back as another object of the same kind", thing, back );
	}

	@Test
	public void thingsThatHaveNoIdGetNumbersThatStayTheirs() {
		LanCodec.Refs<String> refs = new LanCodec.Refs<>();
		String sword = "sword";
		String potion = "potion";

		assertEquals( 1, refs.of( sword ) );
		assertEquals( "a thing keeps its number", 1, refs.of( sword ) );
		assertEquals( 2, refs.of( potion ) );
		assertEquals( sword, refs.get( 1 ) );
		assertEquals( potion, refs.get( 2 ) );
		assertNull( "nothing was ever given that number", refs.get( 3 ) );
		assertNull( refs.get( 0 ) );

		//two of a kind in a pack are two things all the same: a number is each one's own
		assertEquals( 3, refs.of( new String( "sword" ) ) );
		assertEquals( 4, refs.of( new String( "potion" ) ) );
		assertNotSame( refs.get( 1 ), refs.get( 3 ) );
		assertEquals( "and the first ones keep theirs", sword, refs.get( 1 ) );
		assertNull( "and no number is ever anything else's", refs.get( 5 ) );

		//with a new run everyone starts over
		refs.clear();
		assertEquals( 1, refs.of( potion ) );
		assertNull( refs.get( 2 ) );
	}

	@Test
	public void whatAHeroCarriesIsntSentToTheOthers() {
		JSONObject saved = new JSONObject().put( "HP", 20 ).put( "weapon", "sword" ).put( "armor", "leather" )
				.put( "artifact", "cloak" ).put( "ring", "ring" ).put( "misc", "dart" ).put( "second_wep", "dagger" )
				.put( "items", new JSONArray().put( "potion" ) );

		LanCodec.stripBelongings( saved );

		//what they wear is there for everyone to see anyway
		assertTrue( saved.has( "HP" ) );
		assertTrue( saved.has( "weapon" ) );
		assertTrue( saved.has( "armor" ) );
		assertFalse( saved.has( "artifact" ) );
		assertFalse( saved.has( "ring" ) );
		assertFalse( saved.has( "misc" ) );
		assertFalse( saved.has( "second_wep" ) );
		assertFalse( saved.has( "items" ) );
	}

	@Test
	public void aBundleTravelsZippedAndComesBackTheSame() throws IOException {
		Bundle bundle = new Bundle();
		bundle.put( "pos", 42 );
		bundle.put( "time", 1.25f );
		bundle.put( "name", "地牢 Dungeon 🎉" );
		bundle.put( "cells", new int[]{ 1, 2, 3 } );
		Bundle hero = new Bundle();
		hero.put( "HP", 20 );
		bundle.put( "hero", hero );

		String zipped = LanCodec.zip( bundle );
		//it really is zipped, and doesn't depend on the machine's own way with text
		byte[] raw = LanCodec.decode( zipped );
		assertEquals( 0x1f, raw[0] );
		assertEquals( (byte) 0x8b, raw[1] );

		Bundle back = LanCodec.unzip( zipped );
		assertEquals( 42, back.getInt( "pos" ) );
		assertEquals( 1.25f, back.getFloat( "time" ), 0f );
		assertEquals( "地牢 Dungeon 🎉", back.getString( "name" ) );
		assertArrayEquals( new int[]{ 1, 2, 3 }, back.getIntArray( "cells" ) );
		assertEquals( 20, back.getBundle( "hero" ).getInt( "HP" ) );

		//what isn't a zipped bundle isn't taken for one
		try {
			LanCodec.unzip( LanCodec.encode( "{}".getBytes( StandardCharsets.US_ASCII ) ) );
			fail( "plain text was taken for zipped" );
		} catch ( IOException e ) {
			//that is what was wanted
		}
	}

	@Test
	public void aBundleRidesInsideAMessageAsPlainJson() throws IOException {
		Bundle mob = new Bundle();
		mob.put( "pos", 7 );
		JSONObject msg = NetProtocol.msg( "frame" ).put( "time", 1.5f ).put( "mob", LanCodec.json( mob ) );

		//as the wire would have it
		JSONObject read = new JSONObject( msg.toString() );
		assertEquals( 1.5, read.getDouble( "time" ), 0.0001 );
		assertEquals( 7, LanCodec.bundle( read, "mob" ).getInt( "pos" ) );
		assertNull( LanCodec.bundle( read, "none" ) );

		//a field that is no bundle isn't taken for one
		read.put( "text", "pos" );
		assertNull( LanCodec.bundle( read, "text" ) );
		try {
			Bundle.wrap( "pos" );
			fail( "a string was wrapped up as a bundle" );
		} catch ( IllegalArgumentException e ) {
			//that is what was wanted
		}
	}
}
