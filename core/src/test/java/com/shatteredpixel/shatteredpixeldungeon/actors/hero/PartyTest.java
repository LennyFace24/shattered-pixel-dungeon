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

import com.shatteredpixel.shatteredpixeldungeon.actors.Actor;
import com.watabou.utils.Bundle;
import org.junit.After;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * The party is what a run saves of its heroes, so it has to work without a game around it.
 * These tests make do with bare heroes, as "new Hero()" gives them.
 */
public class PartyTest {

	@After
	public void forgetTheParty() {
		Party.reset( null );
		Actor.clear();
	}

	private static Hero hero( HeroClass cls, boolean bot ) {
		Hero hero = new Hero();
		hero.heroClass = cls;
		Talent.initClassTalents( hero );
		hero.bot = bot;
		hero.ready = true;
		return hero;
	}

	@Test
	public void aPartyStartsWithThePlayersOwnHero() {
		Hero local = hero( HeroClass.WARRIOR, false );
		Party.reset( local );

		assertSame( local, Party.local() );
		assertTrue( Party.others().isEmpty() );
		assertTrue( Party.anyAlive() );
		assertFalse( Party.isFull() );
	}

	@Test
	public void othersJoinThePartyInTheirOrderUpToItsSize() {
		Hero local = hero( HeroClass.WARRIOR, false );
		Party.reset( local );
		Hero first = hero( HeroClass.MAGE, true );
		Hero second = hero( HeroClass.ROGUE, true );
		Party.add( first );
		Party.add( second );
		//joining twice changes nothing
		Party.add( first );

		List<Hero> others = Party.others();
		assertEquals( 2, others.size() );
		assertSame( first, others.get( 0 ) );
		assertSame( second, others.get( 1 ) );

		Party.add( hero( HeroClass.HUNTRESS, true ) );
		assertTrue( Party.isFull() );
		assertEquals( 4, Party.heroes().size() );
	}

	@Test
	public void aHeroIsIdleWhileNothingIsQueuedForThem() {
		Hero local = hero( HeroClass.WARRIOR, false );
		Party.reset( local );

		assertTrue( Party.isIdle( local ) );
		local.ready = false;
		assertFalse( Party.isIdle( local ) );

		local.ready = true;
		local.curAction = new HeroAction.Move( local.pos + 1 );
		assertFalse( Party.isIdle( local ) );

		//a dead hero waits for nothing either
		local.curAction = null;
		local.ready = false;
		local.HP = 0;
		assertTrue( Party.isIdle( local ) );
		assertFalse( Party.anyAlive() );
	}

	@Test
	public void theWorldStandsStillOnlyWhenEveryoneDoes() {
		Hero local = hero( HeroClass.WARRIOR, false );
		Party.reset( local );
		Hero bot = hero( HeroClass.MAGE, true );
		Party.add( bot );

		assertTrue( Party.allIdle() );
		bot.ready = false;
		assertFalse( Party.allIdle() );
		bot.ready = true;
		assertTrue( Party.allIdle() );
	}

	@Test
	public void theWorldGoesOnOnlyForAHeroWithSomethingToDo() {
		Hero local = hero( HeroClass.WARRIOR, false );
		Party.reset( local );
		assertFalse( Party.anyBusy() );

		local.curAction = new HeroAction.Move( local.pos + 1 );
		assertTrue( Party.anyBusy() );

		//in the middle of a move, which hasn't asked for its next turn yet
		local.curAction = null;
		local.ready = false;
		assertTrue( Party.anyBusy() );

		local.ready = true;
		assertFalse( Party.anyBusy() );

		//a dead hero never keeps the world going
		local.HP = 0;
		local.ready = false;
		assertFalse( Party.anyBusy() );
	}

	@Test
	public void idleHeroesAreMovedOnToThePresent() {
		Hero local = hero( HeroClass.WARRIOR, false );
		Party.reset( local );
		Hero bot = hero( HeroClass.MAGE, true );
		Party.add( bot );

		//the player's hero is busy with something, the companion has nothing queued
		local.ready = false;
		local.catchUp( 5f );
		bot.catchUp( 5f );

		Party.catchUpIdle( 10f );

		assertEquals( 5f, local.cooldown() + Actor.now(), 0.001f );
		assertEquals( 10f, bot.cooldown() + Actor.now(), 0.001f );
	}

	@Test
	public void theWholePartyIsSavedAndLoaded() {
		Hero local = hero( HeroClass.WARRIOR, false );
		Party.reset( local );
		Party.add( hero( HeroClass.MAGE, true ) );
		Hero rogue = hero( HeroClass.ROGUE, true );
		rogue.HP = 7;
		Party.add( rogue );

		Bundle bundle = new Bundle();
		Party.storeInBundle( bundle );
		assertFalse( bundle.isNull() );

		Party.reset( local );
		assertTrue( Party.others().isEmpty() );

		Party.restoreFromBundle( bundle, local );

		assertSame( local, Party.local() );
		List<Hero> others = Party.others();
		assertEquals( 2, others.size() );
		assertEquals( HeroClass.MAGE, others.get( 0 ).heroClass );
		assertTrue( others.get( 0 ).bot );
		assertNotSame( rogue, others.get( 1 ) );
		assertEquals( HeroClass.ROGUE, others.get( 1 ).heroClass );
		assertEquals( 7, others.get( 1 ).HP );
	}

	@Test
	public void aSaveFromBeforeThereWasAPartyLoadsAlone() {
		Hero local = hero( HeroClass.WARRIOR, false );
		Party.reset( local );
		Party.add( hero( HeroClass.MAGE, true ) );

		Party.restoreFromBundle( new Bundle(), local );

		assertSame( local, Party.local() );
		assertTrue( Party.others().isEmpty() );
	}
}
