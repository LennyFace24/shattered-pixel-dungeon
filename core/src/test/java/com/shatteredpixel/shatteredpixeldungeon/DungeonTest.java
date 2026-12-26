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

package com.shatteredpixel.shatteredpixeldungeon;

import com.shatteredpixel.shatteredpixeldungeon.actors.LogicLock;
import com.shatteredpixel.shatteredpixeldungeon.actors.hero.Hero;
import com.shatteredpixel.shatteredpixeldungeon.actors.hero.Party;

import com.watabou.utils.Callback;

import org.junit.After;
import org.junit.Test;

import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;

/**
 * What lets several heroes share the code written for one: whoever's code runs is "the hero"
 * for its duration, and the one before is again afterwards. That has to hold for what a turn
 * leaves for the render thread to finish, and for a turn that waits on the render thread with
 * the logic lock let go, when the render thread's frames are the player's own.
 */
public class DungeonTest {

	private final Hero local = new Hero();
	private final Hero companion = new Hero();

	@After
	public void thePlayersOwnHeroIsTheHeroAgain() {
		Party.reset( null );
		Dungeon.hero = null;
	}

	@Test
	public void whatATurnLeavesForLaterRunsAsTheTurnsHero() {
		Party.reset( local );
		Dungeon.hero = local;

		Callback[] left = new Callback[1];
		Hero[] asWhom = new Hero[1];
		Dungeon.asHero( companion, () -> left[0] = Dungeon.laterAs( Dungeon.hero, () -> asWhom[0] = Dungeon.hero ) );
		assertSame( local, Dungeon.hero );

		left[0].call();

		assertSame( companion, asWhom[0] );
		assertSame( local, Dungeon.hero );
	}

	@Test
	public void aTurnWaitingOnTheRenderThreadLetsItsFramesRunAsThePlayersOwnHero() {
		Party.reset( local );
		Dungeon.hero = local;

		Hero[] heroOfTheFrame = new Hero[1];
		Thread frame = new Thread( () -> {
			LogicLock.with( () -> heroOfTheFrame[0] = Dungeon.hero );
		} );
		frame.setDaemon( true );

		Hero[] whileWaiting = new Hero[1];
		Hero[] afterWaiting = new Hero[1];
		LogicLock.with( () -> Dungeon.asHero( companion, () -> {
			Dungeon.unlocked( () -> {
				whileWaiting[0] = Dungeon.hero;
				//a frame of the render thread gets the lock while the turn waits
				frame.start();
				try {
					frame.join( TimeUnit.SECONDS.toMillis( 10 ) );
				} catch (InterruptedException e) {
					throw new AssertionError( e );
				}
			} );
			afterWaiting[0] = Dungeon.hero;
		} ) );

		assertSame( local, whileWaiting[0] );
		assertFalse( frame.isAlive() );
		assertSame( local, heroOfTheFrame[0] );
		assertSame( companion, afterWaiting[0] );
		assertSame( local, Dungeon.hero );
	}
}
