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

package com.shatteredpixel.shatteredpixeldungeon.sprites;

import com.shatteredpixel.shatteredpixeldungeon.Dungeon;
import com.shatteredpixel.shatteredpixeldungeon.actors.hero.HeroClass;
import com.watabou.noosa.MovieClip.Animation;
import com.watabou.noosa.TextureFilm;
import com.watabou.noosa.tweeners.Tweener;

/**
 * How another player in a LAN game looks on this player's screen. It is only a picture: it
 * isn't tied to a character or an actor, so it never occupies a cell or takes a turn.
 */
public class RemoteHeroSprite extends MobSprite {

	private static final int FRAME_WIDTH  = 12;
	private static final int FRAME_HEIGHT = 15;
	private static final int RUN_FRAMERATE = 20;

	/** Armor tiers are rows of the sprite sheet, so this has to stay well within it. */
	private static final int MAX_TIER = 6;

	/** The cell this sprite is standing on, or walking to. */
	private int cell = -1;
	private String cls = "";
	private int tier = -1;

	public RemoteHeroSprite( String cls, int tier ) {
		super();
		look( cls, tier );
		idle();
	}

	/** Switches to the given hero class and armor tier, and does nothing if it already shows them. */
	public void look( String cls, int tier ) {
		if ( cls.equals( this.cls ) && tier == this.tier ) return;
		this.cls = cls;
		this.tier = tier;

		HeroClass heroClass = HeroClass.WARRIOR;
		try {
			heroClass = HeroClass.valueOf( cls );
		} catch ( IllegalArgumentException | NullPointerException e ) {
			//a class name this build doesn't know just gets the warrior's looks
		}
		texture( heroClass.spritesheet() );

		TextureFilm film = new TextureFilm( HeroSprite.tiers(),
				Math.max( 0, Math.min( tier, MAX_TIER ) ), FRAME_WIDTH, FRAME_HEIGHT );

		idle = new Animation( 1, true );
		idle.frames( film, 0, 0, 0, 1, 0, 0, 1, 1 );

		run = new Animation( RUN_FRAMERATE, true );
		run.frames( film, 2, 3, 4, 5, 6, 7 );

		die = new Animation( 20, false );
		die.frames( film, 0 );

		attack = new Animation( 15, false );
		attack.frames( film, 13, 14, 15, 0 );

		zap = attack.clone();

		operate = new Animation( 8, false );
		operate.frames( film, 16, 17, 16, 17 );

		idle();
	}

	@Override
	public void place( int cell ) {
		super.place( cell );
		this.cell = cell;
	}

	/** Walks one step, or jumps if the other player turned out to be somewhere else entirely. */
	public void moveTo( int to ) {
		if ( to == cell ) return;

		interruptMotion();
		if ( cell >= 0 && Dungeon.level != null && Dungeon.level.distance( cell, to ) == 1 ) {
			move( cell, to );
		} else {
			place( to );
		}
		cell = to;
	}

	//CharSprite's versions of these read the facing from the linked character, which this sprite doesn't have

	@Override
	public void attack( int cell ) {
		face( cell );
		play( attack );
	}

	@Override
	public void zap( int cell ) {
		face( cell );
		play( zap );
	}

	@Override
	public void operate( int cell ) {
		face( cell );
		play( operate );
	}

	private void face( int target ) {
		if ( cell >= 0 ) turnTo( cell, target );
	}

	@Override
	public synchronized void onComplete( Animation anim ) {
		//there is no character to hand control back to once an action animation finishes
		if ( anim == attack || anim == zap || anim == operate ) {
			idle();
		} else {
			super.onComplete( anim );
		}
	}

	@Override
	public void onComplete( Tweener tweener ) {
		boolean stepping = isMoving;
		super.onComplete( tweener );
		//a real character starts standing again when its turn ends, this one has no turn of its own
		if ( stepping && !isMoving ) idle();
	}

	@Override
	public void update() {
		super.update();
		//only in sight while this player can see it, just like any other character
		visible = cell >= 0 && Dungeon.level != null && cell < Dungeon.level.length()
				&& Dungeon.level.heroFOV[cell];
	}
}
