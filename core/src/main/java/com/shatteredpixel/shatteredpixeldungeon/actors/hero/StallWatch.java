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

/**
 * Notices when a hero has been left waiting on something that never comes back, such as an
 * animation that got lost, which would keep the world standing on them for good. The game
 * scene asks this every frame and, when it says so, simply asks for the hero's next turn.
 *
 * Anything a hero waits on legitimately, an animation, a missile in flight or the like, is
 * over in a second or two, so a few seconds of patience tell the two apart.
 */
public final class StallWatch {

	//after this many seconds held up, a hero is set going again
	private static final float PATIENCE = 5f;

	private float heldUp;

	public StallWatch() {}

	/**
	 * To be called every frame, with the time passed and whether a hero is held up just now. Time
	 * during which nobody is doesn't count. True when a held up hero should be set going again.
	 */
	public boolean update( float elapsed, boolean someoneHeldUp ) {
		if (!someoneHeldUp) {
			heldUp = 0;
			return false;
		}
		heldUp += elapsed;
		if (heldUp < PATIENCE) return false;
		heldUp = 0;
		return true;
	}
}
