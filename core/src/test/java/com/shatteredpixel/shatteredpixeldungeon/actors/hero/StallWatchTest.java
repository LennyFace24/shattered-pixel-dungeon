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

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class StallWatchTest {

	//a quarter of a second a frame, which adds up exactly
	private static final float FRAME = 0.25f;

	@Test
	public void nobodyHeldUpIsNeverAReasonToAct() {
		StallWatch watch = new StallWatch();
		for (int i = 0; i < 1000; i++) {
			assertFalse( watch.update( FRAME, false ) );
		}
	}

	@Test
	public void fiveSecondsHeldUpAndAHeroIsSetGoingAgain() {
		StallWatch watch = new StallWatch();
		for (int i = 0; i < 19; i++) {
			assertFalse( watch.update( FRAME, true ) );
		}
		assertTrue( watch.update( FRAME, true ) );
	}

	@Test
	public void andOnlyTheOnceInARow() {
		StallWatch watch = new StallWatch();
		//the last of these is the one that fires
		for (int i = 0; i < 20; i++) {
			watch.update( FRAME, true );
		}
		//right after, the patience starts over
		for (int i = 0; i < 19; i++) {
			assertFalse( watch.update( FRAME, true ) );
		}
		assertTrue( watch.update( FRAME, true ) );
	}

	@Test
	public void timeInWhichNobodyIsHeldUpDoesntCount() {
		StallWatch watch = new StallWatch();
		for (int i = 0; i < 16; i++) {
			assertFalse( watch.update( FRAME, true ) );
		}
		assertFalse( watch.update( FRAME, false ) );
		for (int i = 0; i < 19; i++) {
			assertFalse( watch.update( FRAME, true ) );
		}
		assertTrue( watch.update( FRAME, true ) );
	}
}
