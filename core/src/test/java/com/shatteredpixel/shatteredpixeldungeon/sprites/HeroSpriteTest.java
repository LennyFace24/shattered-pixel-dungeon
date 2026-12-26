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

import com.shatteredpixel.shatteredpixeldungeon.actors.Actor;
import com.shatteredpixel.shatteredpixeldungeon.actors.hero.Hero;
import com.shatteredpixel.shatteredpixeldungeon.net.Net;
import org.junit.After;
import org.junit.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Which row of their sheet a hero is drawn from, which is all there is to try out of a sprite
 * without a game around it: the sheet itself is only read when one is drawn.
 */
public class HeroSpriteTest {

	private static final int VERSION = 937;

	@After
	public void leaveTheRoom() {
		Net.leave();
		Net.setListener( null );
		Actor.clear();
	}

	private static int freePort() throws IOException {
		try ( ServerSocket socket = new ServerSocket( 0, 8, InetAddress.getByName( "127.0.0.1" ) ) ) {
			return socket.getLocalPort();
		}
	}

	@Test
	public void aHeroIsDrawnAsTheirArmourHasThem() {
		//with nothing on, which is the very first row of the sheet
		assertEquals( 0, HeroSprite.lookOf( new Hero() ) );
	}

	@Test
	public void inARoomAHeroWearsTheOutfitOfTheirClass() throws IOException {
		assertTrue( Net.host( freePort(), "host", VERSION, "seed" ) );

		assertEquals( 6, HeroSprite.lookOf( new Hero() ) );
	}
}
