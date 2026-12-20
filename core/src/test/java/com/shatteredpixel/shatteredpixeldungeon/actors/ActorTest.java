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

package com.shatteredpixel.shatteredpixeldungeon.actors;

import com.shatteredpixel.shatteredpixeldungeon.actors.hero.Hero;
import com.shatteredpixel.shatteredpixeldungeon.actors.hero.HeroAction;
import com.shatteredpixel.shatteredpixeldungeon.actors.hero.HeroClass;
import com.shatteredpixel.shatteredpixeldungeon.actors.hero.Party;
import com.shatteredpixel.shatteredpixeldungeon.actors.hero.Talent;

import org.junit.After;
import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * How the world is woken up again, which is what lets a hero be ordered about from outside the
 * actor thread, by a tap as much as by a computer. The world stands on whoever acted last, so an
 * order has to get it off them, or the game looks stuck with its spinner going round.
 */
public class ActorTest {

	//stands in for anyone in a level who is no hero
	private final Actor rat = new Actor() {
		@Override
		protected boolean act() {
			return true;
		}
	};

	private final Hero hero = hero();
	private final Hero companion = hero();

	@After
	public void theWorldStandsOnNobody() {
		for (Actor actor : new Actor[]{ rat, hero, companion }) {
			actor.waiting = true;
			actor.claimTurn();
		}
		assertFalse( Actor.processing() );
		Party.reset( null );
		Actor.clear();
	}

	//a hero in the middle of a walk, as "new Hero()" and a bit of setting up give one
	private static Hero hero() {
		Hero hero = new Hero();
		hero.heroClass = HeroClass.WARRIOR;
		Talent.initClassTalents( hero );
		hero.ready = false;
		hero.curAction = new HeroAction.Move( hero.pos + 1 );
		return hero;
	}

	@Test
	public void askingForATurnGetsTheWorldOffWhoeverStoppedIt() {
		//a monster waiting for its attack to be animated
		rat.cancelNext();
		rat.waiting = true;

		hero.next();

		assertFalse( Actor.processing() );
	}

	@Test
	public void andOffAHeroWithNothingQueued() {
		//a companion who arrived next to the player's own hero
		companion.ready = true;
		companion.curAction = null;
		companion.cancelNext();

		hero.next();

		assertFalse( Actor.processing() );
	}

	@Test
	public void andOffTheAskingHeroThemselves() {
		hero.cancelNext();

		hero.next();

		assertFalse( Actor.processing() );
	}

	@Test
	public void butNotOffSomeoneStillGettingOnWithSomething() {
		//the world is in the middle of someone else's turn and needs no waking at all
		rat.cancelNext();

		hero.next();

		assertTrue( Actor.processing() );
	}

	@Test
	public void aHeroIsHeldUpWhileTheirTurnEndedOnSomethingThatHasntLetThemGoOn() {
		//walking: their turn comes round again by itself
		assertFalse( hero.isHeldUp() );

		//an attack whose animation hasn't played out yet
		((Actor) hero).waiting = true;
		assertTrue( hero.isHeldUp() );
		hero.curAction = null;
		assertTrue( hero.isHeldUp() );

		//standing around with nothing queued is what waiting looks like for a player
		hero.ready = true;
		assertFalse( hero.isHeldUp() );

		//and whoever is dead waits for nothing at all
		hero.ready = false;
		hero.HP = 0;
		assertFalse( hero.isHeldUp() );

		//whatever a monster waits on, an animation will see to it
		rat.waiting = true;
		assertFalse( rat.isHeldUp() );
	}

	@Test
	public void whoeverStoppedWithoutAskingIsLeftAloneUntilTheyDo() {
		rat.cancelNext();
		assertTrue( Actor.processing() );

		rat.next();

		assertFalse( rat.isWaiting() );
		assertFalse( Actor.processing() );
	}
}
