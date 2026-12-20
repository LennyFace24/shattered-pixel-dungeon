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

import com.shatteredpixel.shatteredpixeldungeon.actors.hero.HeroClass;

import org.junit.Test;

import java.util.Arrays;
import java.util.HashMap;

import static org.junit.Assert.assertEquals;

/**
 * How the heroes of a run in a LAN room are handed out, which is all that can be tried out
 * without a dungeon: who gets which hero doesn't depend on where they end up.
 */
public class LanHostTest {

	private static Net.Player player( int id, String cls ) {
		Net.Player player = new Net.Player();
		player.id = id;
		player.cls = cls;
		return player;
	}

	@Test
	public void whoeverChoseAHeroKeepsIt() {
		HashMap<Integer, HeroClass> into = new HashMap<>();
		LanHost.assign( Arrays.asList( player( 1, "MAGE" ), player( 2, "ROGUE" ), player( 3, "MAGE" ) ), into );

		assertEquals( HeroClass.MAGE, into.get( 1 ) );
		assertEquals( HeroClass.ROGUE, into.get( 2 ) );
		//two of the same hero is nothing to stand in the way of
		assertEquals( HeroClass.MAGE, into.get( 3 ) );
	}

	@Test
	public void everyoneElseGetsTheNextHeroNobodyHas() {
		HeroClass[] all = HeroClass.values();

		//going round from the very first, when the host has no hero of their own yet
		HashMap<Integer, HeroClass> into = new HashMap<>();
		LanHost.assign( Arrays.asList( player( 1, "" ), player( 2, "" ), player( 3, "" ) ), into );
		assertEquals( all[0], into.get( 1 ) );
		assertEquals( all[1], into.get( 2 ) );
		assertEquals( all[2], into.get( 3 ) );

		//and from just after the host's own when they do, skipping whatever is taken
		LanHost.assign( Arrays.asList( player( 1, "HUNTRESS" ), player( 2, "" ), player( 3, "MAGE" ), player( 4, "" ) ), into );
		assertEquals( HeroClass.HUNTRESS, into.get( 1 ) );
		assertEquals( all[( HeroClass.HUNTRESS.ordinal() + 1 ) % all.length], into.get( 2 ) );
		assertEquals( HeroClass.MAGE, into.get( 3 ) );
		assertEquals( all[( HeroClass.HUNTRESS.ordinal() + 2 ) % all.length], into.get( 4 ) );
	}

	@Test
	public void whatIsNoHeroCountsAsNotHavingChosen() {
		HeroClass[] all = HeroClass.values();
		HashMap<Integer, HeroClass> into = new HashMap<>();
		LanHost.assign( Arrays.asList( player( 1, "PALADIN" ), player( 2, "MAGE" ) ), into );

		assertEquals( all[0], into.get( 1 ) );
		assertEquals( HeroClass.MAGE, into.get( 2 ) );
	}
}
