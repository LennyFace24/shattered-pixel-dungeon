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

import java.util.concurrent.locks.ReentrantLock;

/**
 * Keeps the game's logic to one thread of control. The render thread holds it while it runs a
 * frame's logic (input, the interface, animation callbacks), and the actor thread holds it while
 * it runs one actor's turn. Drawing is left out of it, so that still runs alongside the actors.
 *
 * With a single hero that was arranged by convention: nothing changed the game while the hero
 * stood idle, as the world stood idle with them. With several heroes one of them can be idle
 * while another acts, and their player can use an item in that time, so the lock takes the
 * convention's place.
 */
public final class LogicLock {

	private static final ReentrantLock lock = new ReentrantLock( true );

	private LogicLock() {}

	public static void hold() {
		lock.lock();
	}

	public static void release() {
		lock.unlock();
	}

	/** Runs the code with the lock held. */
	public static void with( Runnable code ) {
		hold();
		try {
			code.run();
		} finally {
			release();
		}
	}

	/**
	 * Runs the code with the lock let go of, for waiting on something the other thread has to do
	 * first. Takes it back afterwards, as many times as this thread held it before.
	 */
	public static void without( Runnable code ) {
		int held = lock.getHoldCount();
		for (int i = 0; i < held; i++) {
			lock.unlock();
		}
		try {
			code.run();
		} finally {
			for (int i = 0; i < held; i++) {
				lock.lock();
			}
		}
	}
}
