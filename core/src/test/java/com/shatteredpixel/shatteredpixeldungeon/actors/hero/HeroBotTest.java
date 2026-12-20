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

/**
 * How a computer played companion keeps track of what they are after, which is all that can be
 * tried without a level: where they go about it is a matter of the level.
 */
public class HeroBotTest {

	@Test
	public void aTargetOnlyGotThemNowhereWhileTheyStillStandWhereTheyAsked() {
		HeroBot.Plan plan = new HeroBot.Plan();
		assertFalse( plan.gotNowhere( 10, 1 ) );

		plan.take( "cell 40", 10, 1 );
		assertTrue( plan.gotNowhere( 10, 1 ) );
		assertFalse( plan.gotNowhere( 11, 1 ) );
		//whatever they asked for on the floor above says nothing about this one
		assertFalse( plan.gotNowhere( 10, 2 ) );
	}

	@Test
	public void aTargetThatGotThemNowhereIsLeftAloneForAWhile() {
		HeroBot.Plan plan = new HeroBot.Plan();
		plan.take( "cell 40", 10, 1 );

		plan.giveUp();

		assertTrue( plan.isLeftAlone( "cell 40" ) );
		assertTrue( plan.isLeftAlone( "cell ", 40 ) );
		assertFalse( plan.isLeftAlone( "cell 41" ) );
		//and is no longer what they are after
		assertFalse( plan.gotNowhere( 10, 1 ) );

		plan.pass( 4.9f );
		assertTrue( plan.isLeftAlone( "cell 40" ) );
		plan.pass( 0.2f );
		assertFalse( plan.isLeftAlone( "cell 40" ) );
	}

	@Test
	public void givingUpOnOneTargetLeavesTheOthersAlone() {
		HeroBot.Plan plan = new HeroBot.Plan();
		plan.take( "enemy 7", 10, 1 );
		plan.giveUp();
		plan.take( "heap 25", 10, 1 );
		plan.giveUp();

		assertFalse( plan.isLeftAlone( "enemy ", 7 ) );
		assertTrue( plan.isLeftAlone( "heap ", 25 ) );
	}

	@Test
	public void gettingBusyWithSomethingThatIsNoOrderForgetsTheTarget() {
		HeroBot.Plan plan = new HeroBot.Plan();
		plan.take( "cell 40", 10, 1 );

		plan.askNothing();

		assertFalse( plan.gotNowhere( 10, 1 ) );
	}
}
