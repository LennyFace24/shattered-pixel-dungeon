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

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Test;

import java.io.DataOutputStream;
import java.io.IOException;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * These tests use real sockets on 127.0.0.1. The room (Net) is static per process, so the
 * two sides of a connection are tested separately: the host side against hand-written
 * clients, and the client side against a hand-written host.
 */
public class NetTest {

	private static final String LOOPBACK = "127.0.0.1";
	private static final int VERSION = 937;
	private static final long TIMEOUT = 5000;

	private final ExecutorService pool = Executors.newCachedThreadPool();

	@After
	public void tearDown() throws Exception {
		Net.leave();
		Net.setListener( null );
		Net.connectTimeout = 8000;
		Net.helloTimeout = 10000;
		pump( 200 );
		pool.shutdownNow();
	}

	// **********************
	// *** NetLink ***
	// **********************

	@Test
	public void messagesArriveIntactAndInOrder() throws Exception {
		try ( ServerSocket server = server( 0 ) ) {
			Collector hostSide = new Collector();
			Future<NetLink> accepted = pool.submit( () -> new NetLink( server.accept(), hostSide ) );

			Collector clientSide = new Collector();
			NetLink client = new NetLink( new Socket( LOOPBACK, server.getLocalPort() ), clientSide );
			NetLink host = accepted.get( TIMEOUT, TimeUnit.MILLISECONDS );

			StringBuilder big = new StringBuilder();
			for ( int i = 0; i < 100_000; i++ ) {
				big.append( "地牢a" );
			}

			List<JSONObject> sent = new ArrayList<>();
			sent.add( msg( "first" ) );
			sent.add( msg( "big" ).put( "text", big.toString() ) );
			sent.add( msg( "third" ) );
			sent.add( msg( "中文" ).put( "text", "你好，世界！🎉" ) );
			sent.add( msg( "last" ) );
			for ( JSONObject msg : sent ) {
				assertTrue( client.send( msg ) );
			}

			//one large frame and several small ones exercises both split and glued reads
			List<JSONObject> received = hostSide.awaitCount( sent.size() );
			assertNotNull( "only " + hostSide.received.size() + " of " + sent.size() + " messages arrived",
					received );
			for ( int i = 0; i < sent.size(); i++ ) {
				assertEquals( sent.get( i ).optString( "t" ), received.get( i ).optString( "t" ) );
				assertEquals( sent.get( i ).optString( "text" ), received.get( i ).optString( "text" ) );
			}

			client.closeAfterSending( "done" );
			//only the side that closes knows why, the other end just sees the connection drop
			assertNotNull( hostSide.awaitDisconnect() );
			assertEquals( "done", clientSide.awaitDisconnect() );
			assertTrue( client.isClosed() );
		}
	}

	@Test
	public void anOversizedFrameClosesTheConnection() throws Exception {
		try ( ServerSocket server = server( 0 ) ) {
			Collector hostSide = new Collector();
			Future<NetLink> accepted = pool.submit( () -> new NetLink( server.accept(), hostSide ) );

			//a raw socket pretending to announce a frame larger than the protocol allows
			Socket client = new Socket( LOOPBACK, server.getLocalPort() );
			DataOutputStream out = new DataOutputStream( client.getOutputStream() );
			out.writeInt( NetProtocol.MAX_FRAME + 1 );
			out.flush();

			accepted.get( TIMEOUT, TimeUnit.MILLISECONDS );
			String reason = hostSide.awaitDisconnect();
			assertNotNull( reason );
			assertTrue( reason, reason.startsWith( "invalid frame length" ) );
			client.close();
		}
	}

	// **********************
	// *** Hosting a room ***
	// **********************

	@Test
	public void aHostChecksVersionsAndRelaysBetweenClients() throws Exception {
		int port = freePort();
		Recording room = new Recording();
		Net.setListener( room );
		String seed = "ABC-DEF-GHI";

		assertTrue( Net.host( port, "host", VERSION, seed ) );
		assertEquals( Net.State.HOSTING, Net.state() );
		assertTrue( room.joinedAsHost );
		assertEquals( seed, room.joinedSeed );
		assertEquals( 1, Net.players().size() );
		assertEquals( "host", Net.players().get( 0 ).name );

		Collector alice = connectClient( port );
		alice.link.send( hello( "alice", VERSION, NetProtocol.VERSION ) );
		JSONObject welcome = alice.awaitMessage( NetProtocol.WELCOME );
		assertNotNull( welcome );
		assertEquals( 2, welcome.getInt( "id" ) );
		assertEquals( seed, welcome.getString( "seed" ) );
		assertEquals( 2, welcome.getJSONArray( "players" ).length() );
		assertEquals( "host", welcome.getJSONArray( "players" ).getJSONObject( 0 ).getString( "name" ) );

		assertEquals( 1, room.joined.size() );
		assertEquals( "alice", room.joined.get( 0 ).name );
		assertEquals( 2, room.joined.get( 0 ).id );

		//a different protocol version or game version is refused, and doesn't join the room
		Collector wrongProtocol = connectClient( port );
		wrongProtocol.link.send( hello( "wrong", VERSION, NetProtocol.VERSION + 1 ) );
		JSONObject reject = wrongProtocol.awaitMessage( NetProtocol.REJECT );
		assertNotNull( reject );
		assertEquals( NetProtocol.R_PROTOCOL, reject.getString( "reason" ) );

		Collector wrongVersion = connectClient( port );
		wrongVersion.link.send( hello( "wrong", VERSION - 1, NetProtocol.VERSION ) );
		reject = wrongVersion.awaitMessage( NetProtocol.REJECT );
		assertNotNull( reject );
		assertEquals( NetProtocol.R_VERSION, reject.getString( "reason" ) );

		Collector carol = connectClient( port );
		carol.link.send( hello( "carol", VERSION, NetProtocol.VERSION ) );
		assertEquals( 3, carol.awaitMessage( NetProtocol.WELCOME ).getInt( "id" ) );
		//carol is told about the host and alice, alice is told about carol
		assertEquals( 3, carol.recent( NetProtocol.WELCOME ).getJSONArray( "players" ).length() );
		JSONObject joined = alice.awaitMessage( NetProtocol.JOIN );
		assertNotNull( joined );
		assertEquals( "carol", joined.getString( "name" ) );
		assertEquals( 2, room.joined.size() );
		assertEquals( 3, Net.players().size() );

		//a hero picked in the lobby reaches everyone, tagged with the sender's id
		alice.link.send( NetProtocol.msg( NetProtocol.PICK ).put( NetProtocol.CLS, "MAGE" ) );
		assertEquals( "2|MAGE", await( () -> room.picks.isEmpty() ? null : room.picks.get( 0 ) ) );
		assertEquals( "MAGE", Net.player( 2 ).cls );
		JSONObject pick = carol.awaitMessage( NetProtocol.PICK );
		assertNotNull( pick );
		assertEquals( "the sender can't choose its own id", 2, pick.getInt( NetProtocol.ID ) );
		assertEquals( "MAGE", pick.getString( NetProtocol.CLS ) );
		//and comes back to them too, so that everyone agrees on the room
		pick = alice.awaitMessage( NetProtocol.PICK );
		assertNotNull( pick );
		assertEquals( "2|MAGE", pick.getInt( NetProtocol.ID ) + "|" + pick.getString( NetProtocol.CLS ) );
		//the name of a hero is tidied like any other text
		alice.link.send( NetProtocol.msg( NetProtocol.PICK ).put( NetProtocol.CLS, "  MA\nGICIAN  " ) );
		assertEquals( "2|MA GICIAN", await( () -> room.picks.size() < 2 ? null : room.picks.get( 1 ) ) );

		//the host's own pick reaches the clients as well
		Net.pick( "WARRIOR" );
		assertEquals( "1|WARRIOR", await( () -> room.picks.size() < 3 ? null : room.picks.get( 2 ) ) );
		assertEquals( "WARRIOR", Net.player( Net.HOST_ID ).cls );

		alice.link.send( NetProtocol.msg( NetProtocol.CHAT ).put( "text", "  大家好\n第二行  " ) );
		JSONObject chat = carol.awaitMessage( NetProtocol.CHAT );
		assertNotNull( chat );
		assertEquals( 2, chat.getInt( "id" ) );
		assertEquals( "alice", chat.getString( "name" ) );
		assertEquals( "control characters are flattened", "大家好 第二行", chat.getString( "text" ) );
		assertEquals( 1, room.chats.size() );

		//and the host's own messages reach the clients as well
		Net.sendChat( "yo" );
		chat = carol.awaitMessage( NetProtocol.CHAT );
		assertNotNull( chat );
		assertEquals( Net.HOST_ID, chat.getInt( "id" ) );
		assertEquals( "yo", chat.getString( "text" ) );
		assertEquals( 2, room.chats.size() );

		//game messages are handed on just as they were, and only reach who they are meant for
		JSONObject order = new JSONObject().put( "t", "order" ).put( "cell", 40 );
		alice.link.send( NetProtocol.game( order ) );
		assertEquals( "2|" + order.toString(), await( () -> room.game.isEmpty() ? null : room.game.get( 0 ) ) );

		assertTrue( Net.sendGame( 3, new JSONObject().put( "t", "frame" ).put( "time", 1.5 ) ) );
		assertEquals( "frame", carol.awaitMessage( NetProtocol.GAME )
				.getJSONObject( NetProtocol.PAYLOAD ).getString( "t" ) );
		assertNull( "nothing meant for carol reached alice", alice.recent( NetProtocol.GAME ) );
		assertFalse( "there is no player 99", Net.sendGame( 99, new JSONObject() ) );
		assertFalse( "the host doesn't send to themself", Net.sendGame( Net.HOST_ID, new JSONObject() ) );

		assertTrue( Net.broadcastGame( new JSONObject().put( "t", "frame" ) ).isEmpty() );
		assertEquals( "frame", alice.awaitMessage( NetProtocol.GAME )
				.getJSONObject( NetProtocol.PAYLOAD ).getString( "t" ) );
		assertEquals( "frame", carol.awaitMessage( NetProtocol.GAME )
				.getJSONObject( NetProtocol.PAYLOAD ).getString( "t" ) );

		//leaving cleanly tells everyone else
		alice.link.send( NetProtocol.msg( NetProtocol.BYE ) );
		assertEquals( 2, (int) await( () -> room.left.isEmpty() ? null : room.left.get( 0 ) ) );
		JSONObject left = carol.awaitMessage( NetProtocol.LEAVE );
		assertNotNull( left );
		assertEquals( 2, left.getInt( "id" ) );
		assertEquals( 2, Net.players().size() );
		//whatever a leaving player says after their goodbye isn't listened to
		alice.link.send( NetProtocol.game( new JSONObject().put( "t", "order" ) ) );
		pump( 200 );
		assertEquals( 1, room.game.size() );

		//a client that just vanishes is treated the same way
		carol.link.close( "vanished" );
		assertEquals( 3, (int) await( () -> room.left.size() < 2 ? null : room.left.get( 1 ) ) );
		assertEquals( 1, Net.players().size() );
	}

	@Test
	public void aRoomStopsLettingPlayersInOnceTheRunHasBegun() throws Exception {
		int port = freePort();
		Recording room = new Recording();
		Net.setListener( room );
		assertTrue( Net.host( port, "host", VERSION, "seed" ) );
		assertFalse( Net.started() );

		Collector alice = connectClient( port );
		alice.link.send( hello( "alice", VERSION, NetProtocol.VERSION ) );
		assertNotNull( alice.awaitMessage( NetProtocol.WELCOME ) );

		//until the run begins a hero can be picked, and picked again
		Net.pick( "WARRIOR" );
		Net.pick( "MAGE" );
		assertEquals( "WARRIOR", alice.awaitMessage( NetProtocol.PICK ).getString( NetProtocol.CLS ) );
		assertEquals( "MAGE", alice.awaitMessage( NetProtocol.PICK ).getString( NetProtocol.CLS ) );

		Net.start();
		assertTrue( Net.started() );

		Collector late = connectClient( port );
		late.link.send( hello( "late", VERSION, NetProtocol.VERSION ) );
		JSONObject reject = late.awaitMessage( NetProtocol.REJECT );
		assertNotNull( reject );
		assertEquals( NetProtocol.R_STARTED, reject.getString( "reason" ) );
		assertNotNull( late.awaitDisconnect() );
		assertEquals( 2, Net.players().size() );
		assertEquals( 1, room.joined.size() );

		//the heroes are settled now, so nobody's pick is passed on any more
		Net.pick( "ROGUE" );
		pump( 200 );
		assertEquals( "MAGE", Net.player( Net.HOST_ID ).cls );
		assertEquals( 2, alice.count( NetProtocol.PICK ) );
		assertEquals( 2, room.picks.size() );

		//once the run is over the same room lets players in again
		Net.reopen();
		assertFalse( Net.started() );
		Collector back = connectClient( port );
		back.link.send( hello( "back", VERSION, NetProtocol.VERSION ) );
		assertNotNull( back.awaitMessage( NetProtocol.WELCOME ) );

		//and when it is closed everyone is let out of it, before a fresh room takes its place
		Net.leave();
		assertNotNull( alice.awaitDisconnect() );
		assertNotNull( back.awaitDisconnect() );

		//a fresh room lets players in again
		Net.setListener( room );
		assertTrue( Net.host( port, "host", VERSION, "seed" ) );
		assertFalse( Net.started() );
	}

	@Test
	public void aPeerThatNeverSaysHelloIsDropped() throws Exception {
		Net.helloTimeout = 300;
		int port = freePort();
		Recording room = new Recording();
		Net.setListener( room );
		assertTrue( Net.host( port, "host", VERSION, "seed" ) );

		Collector silent = connectClient( port );
		assertNotNull( "a silent peer is closed", silent.awaitDisconnect() );
		assertTrue( room.joined.isEmpty() );
		assertEquals( 1, Net.players().size() );
	}

	@Test
	public void theHostCantOpenAPortThatIsTaken() throws Exception {
		Net.setListener( new Recording() );
		try ( ServerSocket taken = server( 0 ) ) {
			assertFalse( Net.host( taken.getLocalPort(), "host", VERSION, "seed" ) );
			assertEquals( Net.State.OFFLINE, Net.state() );
		}
	}

	@Test
	public void leavingAClosedRoomTellsTheClients() throws Exception {
		int port = freePort();
		Recording room = new Recording();
		Net.setListener( room );
		assertTrue( Net.host( port, "host", VERSION, "seed" ) );

		Collector alice = connectClient( port );
		alice.link.send( hello( "alice", VERSION, NetProtocol.VERSION ) );
		assertNotNull( alice.awaitMessage( NetProtocol.WELCOME ) );

		Net.leave();
		assertEquals( Net.State.OFFLINE, Net.state() );
		assertEquals( 0, Net.players().size() );
		//the goodbye has to arrive before the connection is dropped
		assertEquals( NetProtocol.BYE, alice.awaitAny().getString( "t" ) );
		assertNotNull( alice.awaitDisconnect() );
	}

	// **********************
	// *** Joining a room ***
	// **********************

	@Test
	public void aClientJoinsReceivesAndCanLeave() throws Exception {
		try ( ServerSocket server = server( 0 ) ) {
			Collector host = new Collector();
			Future<NetLink> accepted = pool.submit( () -> new NetLink( server.accept(), host ) );

			Recording me = new Recording();
			Net.setListener( me );
			assertTrue( Net.join( LOOPBACK + ":" + server.getLocalPort(), "bob", VERSION ) );
			assertEquals( Net.State.CONNECTING, Net.state() );

			//the client speaks first
			NetLink hostLink = accepted.get( TIMEOUT, TimeUnit.MILLISECONDS );
			JSONObject hello = host.awaitMessage( NetProtocol.HELLO );
			assertNotNull( hello );
			assertEquals( NetProtocol.VERSION, hello.getInt( "proto" ) );
			assertEquals( VERSION, hello.getInt( "ver" ) );
			assertEquals( "bob", hello.getString( "name" ) );
			//nothing has happened on the game side until the host answers
			assertFalse( me.joinedAsHost != null || me.joinedAsGuest );

			JSONArray everyone = new JSONArray()
					.put( new JSONObject().put( "id", 1 ).put( "name", "host" ).put( "cls", "MAGE" ) )
					.put( new JSONObject().put( "id", 2 ).put( "name", "bob" ).put( "cls", "" ) );
			hostLink.send( NetProtocol.msg( NetProtocol.WELCOME ).put( "id", 2 )
					.put( "seed", "XYZ-XYZ-XYZ" ).put( "players", everyone ) );

			assertTrue( await( () -> me.joinedAsGuest ? true : null ) );
			assertEquals( "XYZ-XYZ-XYZ", me.joinedSeed );
			assertEquals( Net.State.JOINED, Net.state() );
			assertEquals( 2, Net.myId() );
			assertEquals( 2, Net.players().size() );
			//the heroes already picked in the room come with it
			assertEquals( "MAGE", Net.player( 1 ).cls );
			assertEquals( "", Net.player( 2 ).cls );

			hostLink.send( NetProtocol.msg( NetProtocol.JOIN ).put( "id", 3 ).put( "name", "carol" ).put( "cls", "MAGE" ) );
			assertEquals( "carol", await( () -> me.joined.isEmpty() ? null : me.joined.get( 0 ).name ) );
			assertEquals( "MAGE", me.joined.get( 0 ).cls );
			assertEquals( 3, Net.players().size() );

			//a hero picked by anyone in the room is passed on
			hostLink.send( NetProtocol.msg( NetProtocol.PICK ).put( "id", 3 ).put( "cls", "  ROGUE " ) );
			assertEquals( "3|ROGUE", await( () -> me.picks.isEmpty() ? null : me.picks.get( 0 ) ) );
			assertEquals( "ROGUE", Net.player( 3 ).cls );

			hostLink.send( NetProtocol.msg( NetProtocol.CHAT ).put( "id", 3 ).put( "name", "carol" ).put( "text", "hi bob" ) );
			assertEquals( "3|carol|hi bob", await( () -> me.chats.isEmpty() ? null : me.chats.get( 0 ) ) );

			//messages from this player's game go to the host, and the host's come back the same way
			JSONObject order = new JSONObject().put( "t", "order" ).put( "cell", 15 )
					.put( "item", new JSONObject().put( "ref", 7 ) );
			assertTrue( Net.sendGame( order ) );
			assertEquals( order.toString(), host.awaitMessage( NetProtocol.GAME )
					.getJSONObject( NetProtocol.PAYLOAD ).toString() );

			//and so does their pick, which carries no id of its own
			Net.pick( "WARRIOR" );
			JSONObject picked = host.awaitMessage( NetProtocol.PICK );
			assertEquals( "WARRIOR", picked.getString( NetProtocol.CLS ) );
			assertFalse( picked.has( NetProtocol.ID ) );
			//the host names the players, so the pick only counts once it comes back
			assertEquals( "", Net.player( 2 ).cls );
			hostLink.send( NetProtocol.msg( NetProtocol.PICK ).put( "id", 2 ).put( "cls", "WARRIOR" ) );
			assertEquals( "2|WARRIOR", await( () -> me.picks.size() < 2 ? null : me.picks.get( 1 ) ) );
			assertEquals( "WARRIOR", Net.player( 2 ).cls );

			JSONObject frame = new JSONObject().put( "t", "frame" ).put( "time", 1.5 );
			hostLink.send( NetProtocol.game( frame ) );
			assertEquals( Net.HOST_ID + "|" + frame.toString(), await( () -> me.game.isEmpty() ? null : me.game.get( 0 ) ) );
			//an empty envelope holds nothing
			hostLink.send( NetProtocol.msg( NetProtocol.GAME ) );
			pump( 200 );
			assertEquals( 1, me.game.size() );

			hostLink.send( NetProtocol.msg( NetProtocol.LEAVE ).put( "id", 3 ) );
			assertEquals( 3, (int) await( () -> me.left.isEmpty() ? null : me.left.get( 0 ) ) );
			assertEquals( 2, Net.players().size() );

			//leaving sends a goodbye first
			Net.leave();
			assertEquals( Net.State.OFFLINE, Net.state() );
			assertEquals( NetProtocol.BYE, host.awaitAny().getString( "t" ) );
			assertNotNull( host.awaitDisconnect() );
		}
	}

	@Test
	public void aClientLearnsWhenTheHostIsGone() throws Exception {
		for ( boolean politely : new boolean[]{ true, false } ) {
			try ( ServerSocket server = server( 0 ) ) {
				Collector host = new Collector();
				Future<NetLink> accepted = pool.submit( () -> new NetLink( server.accept(), host ) );

				Recording me = new Recording();
				Net.setListener( me );
				assertTrue( Net.join( LOOPBACK + ":" + server.getLocalPort(), "bob", VERSION ) );

				NetLink hostLink = accepted.get( TIMEOUT, TimeUnit.MILLISECONDS );
				host.awaitMessage( NetProtocol.HELLO );
				JSONArray everyone = new JSONArray().put( new JSONObject().put( "id", 1 ).put( "name", "host" ) );
				hostLink.send( NetProtocol.msg( NetProtocol.WELCOME ).put( "id", 2 ).put( "seed", "s" ).put( "players", everyone ) );
				assertTrue( await( () -> me.joinedAsGuest ? true : null ) );

				String reason;
				if ( politely ) {
					hostLink.send( NetProtocol.msg( NetProtocol.BYE ) );
					hostLink.closeAfterSending( "room closed" );
					reason = NetProtocol.R_HOST_CLOSE;
				} else {
					hostLink.close( "crashed" );
					reason = NetProtocol.R_LOST;
				}
				assertEquals( reason, await( () -> me.lost ) );
				assertEquals( Net.State.OFFLINE, Net.state() );
				assertEquals( 0, Net.players().size() );
			}
		}
	}

	@Test
	public void aClientIsToldWhenAStartedRoomWontHaveThem() throws Exception {
		try ( ServerSocket server = server( 0 ) ) {
			Collector host = new Collector();
			Future<NetLink> accepted = pool.submit( () -> new NetLink( server.accept(), host ) );

			Recording me = new Recording();
			Net.setListener( me );
			assertTrue( Net.join( LOOPBACK + ":" + server.getLocalPort(), "bob", VERSION ) );

			NetLink hostLink = accepted.get( TIMEOUT, TimeUnit.MILLISECONDS );
			host.awaitMessage( NetProtocol.HELLO );
			hostLink.send( NetProtocol.msg( NetProtocol.REJECT ).put( "reason", NetProtocol.R_STARTED ) );
			hostLink.closeAfterSending( "started" );

			assertEquals( NetProtocol.R_STARTED, await( () -> me.rejected ) );
			assertEquals( Net.State.OFFLINE, Net.state() );
		}
	}

	@Test
	public void aHostThatNeverAnswersIsRejected() throws Exception {
		Net.connectTimeout = 300;
		Net.helloTimeout = 300;
		try ( ServerSocket server = server( 0 ) ) {
			Collector host = new Collector();
			Future<NetLink> accepted = pool.submit( () -> new NetLink( server.accept(), host ) );

			Recording me = new Recording();
			Net.setListener( me );
			assertTrue( Net.join( LOOPBACK + ":" + server.getLocalPort(), "bob", VERSION ) );

			//the host accepts and then stays silent
			accepted.get( TIMEOUT, TimeUnit.MILLISECONDS );
			assertNotNull( host.awaitMessage( NetProtocol.HELLO ) );
			assertNull( me.rejected );
			assertEquals( Net.State.CONNECTING, Net.state() );

			assertEquals( NetProtocol.R_TIMEOUT, await( () -> me.rejected ) );
			assertEquals( Net.State.OFFLINE, Net.state() );
		}
	}

	@Test
	public void aClientIsToldWhenItIsRefused() throws Exception {
		try ( ServerSocket server = server( 0 ) ) {
			Collector host = new Collector();
			Future<NetLink> accepted = pool.submit( () -> new NetLink( server.accept(), host ) );

			Recording me = new Recording();
			Net.setListener( me );
			assertTrue( Net.join( LOOPBACK + ":" + server.getLocalPort(), "bob", VERSION ) );

			NetLink hostLink = accepted.get( TIMEOUT, TimeUnit.MILLISECONDS );
			host.awaitMessage( NetProtocol.HELLO );
			hostLink.send( NetProtocol.msg( NetProtocol.REJECT ).put( "reason", NetProtocol.R_FULL ) );
			hostLink.closeAfterSending( "full" );

			assertEquals( NetProtocol.R_FULL, await( () -> me.rejected ) );
			assertEquals( Net.State.OFFLINE, Net.state() );
			assertNull( me.lost );
		}
	}

	@Test
	public void aClientThatCantConnectIsRejected() throws Exception {
		Recording me = new Recording();
		Net.setListener( me );

		//a port that was just released, so nothing is listening on it
		assertTrue( Net.join( LOOPBACK + ":" + freePort(), "bob", VERSION ) );
		assertEquals( NetProtocol.R_CONNECT, await( () -> me.rejected ) );
		assertEquals( Net.State.OFFLINE, Net.state() );

		//addresses that can't be read are refused on the spot
		me.rejected = null;
		assertFalse( Net.join( "1.2.3.4:notaport", "bob", VERSION ) );
		assertFalse( Net.join( "1.2.3.4:0", "bob", VERSION ) );
		assertFalse( Net.join( "  ", "bob", VERSION ) );
		assertFalse( Net.join( "[::1:7000", "bob", VERSION ) );
		assertEquals( Net.State.OFFLINE, Net.state() );
	}

	// **********************
	// *** NetProtocol ***
	// **********************

	@Test
	public void aConnectionFailureSaysWhatSortItWas() throws Exception {
		assertEquals( NetProtocol.R_TIMEOUT, NetProtocol.connectReason( new SocketTimeoutException( "timed out" ) ) );
		//what a phone without its local network permission reports
		assertEquals( NetProtocol.R_DENIED, NetProtocol.connectReason(
				new SocketException( "socket failed: EPERM (Operation not permitted)" ) ) );
		assertEquals( NetProtocol.R_DENIED, NetProtocol.connectReason(
				new ConnectException( "isConnected failed: EACCES (Permission denied)" ) ) );
		//nothing listening, or no such host
		assertEquals( NetProtocol.R_CONNECT, NetProtocol.connectReason( new ConnectException( "Connection refused" ) ) );
		assertEquals( NetProtocol.R_CONNECT, NetProtocol.connectReason( new UnknownHostException( "no such host" ) ) );
	}

	@Test
	public void theOwnAddressesAreOnesOthersCouldJoin() throws Exception {
		List<String> addresses = NetProtocol.localAddresses( 22222 );
		assertFalse( addresses.isEmpty() );
		assertTrue( addresses.size() <= NetProtocol.MAX_ADDRESSES );
		for ( String address : addresses ) {
			assertTrue( address, address.endsWith( ":22222" ) );
			assertFalse( address, address.startsWith( "127." ) );
			assertFalse( address, address.startsWith( "169.254." ) );
		}
	}

	// **********************
	// *** Helpers ***
	// **********************

	private static ServerSocket server( int port ) throws IOException {
		return new ServerSocket( port, 8, InetAddress.getByName( LOOPBACK ) );
	}

	private static int freePort() throws IOException {
		try ( ServerSocket socket = server( 0 ) ) {
			return socket.getLocalPort();
		}
	}

	/** Opens a raw connection to the room and gives it a moment to be noticed. */
	private Collector connectClient( int port ) throws Exception {
		Collector collector = new Collector();
		collector.link = new NetLink( new Socket( LOOPBACK, port ), collector );
		pump( 100 );
		return collector;
	}

	private static JSONObject hello( String name, int version, int protocol ) {
		return NetProtocol.msg( NetProtocol.HELLO ).put( "name", name ).put( "ver", version ).put( "proto", protocol );
	}

	private static JSONObject msg( String type ) {
		return NetProtocol.msg( type );
	}

	private static void pump( long ms ) throws InterruptedException {
		long deadline = System.currentTimeMillis() + ms;
		while ( System.currentTimeMillis() < deadline ) {
			Net.update();
			Thread.sleep( 5 );
		}
	}

	/** Runs the room until the probe returns something, or gives up after a few seconds. */
	private static <T> T await( java.util.function.Supplier<T> probe ) throws InterruptedException {
		long deadline = System.currentTimeMillis() + TIMEOUT;
		while ( System.currentTimeMillis() < deadline ) {
			Net.update();
			T value = probe.get();
			if ( value != null ) return value;
			Thread.sleep( 5 );
		}
		return null;
	}

	private static class Collector implements NetLink.Listener {
		final List<JSONObject> received = Collections.synchronizedList( new ArrayList<>() );
		final List<String> disconnects = Collections.synchronizedList( new ArrayList<>() );
		/** Messages before this index have already been handed out by awaitMessage and awaitAny. */
		private int read;
		NetLink link;

		@Override
		public void onMessage( NetLink link, JSONObject msg ) {
			received.add( msg );
		}

		@Override
		public void onDisconnect( NetLink link, String reason ) {
			disconnects.add( reason );
		}

		//the waits below keep running the room, as the game's render thread would

		/** Waits for the next unread message of the given type. */
		JSONObject awaitMessage( String type ) throws InterruptedException {
			long deadline = System.currentTimeMillis() + TIMEOUT;
			while ( System.currentTimeMillis() < deadline ) {
				Net.update();
				synchronized ( received ) {
					for ( int i = read; i < received.size(); i++ ) {
						if ( type.equals( received.get( i ).optString( "t" ) ) ) {
							read = i + 1;
							return received.get( i );
						}
					}
				}
				Thread.sleep( 5 );
			}
			return null;
		}

		/** The most recent message of the given type, read or not. */
		JSONObject recent( String type ) {
			synchronized ( received ) {
				for ( int i = received.size() - 1; i >= 0; i-- ) {
					if ( type.equals( received.get( i ).optString( "t" ) ) ) return received.get( i );
				}
			}
			return null;
		}

		/** How many messages of the given type have arrived so far, read or not. */
		int count( String type ) {
			synchronized ( received ) {
				int count = 0;
				for ( JSONObject msg : received ) {
					if ( type.equals( msg.optString( "t" ) ) ) count++;
				}
				return count;
			}
		}

		JSONObject awaitAny() throws InterruptedException {
			long deadline = System.currentTimeMillis() + TIMEOUT;
			while ( System.currentTimeMillis() < deadline ) {
				Net.update();
				synchronized ( received ) {
					if ( read < received.size() ) return received.get( read++ );
				}
				Thread.sleep( 5 );
			}
			return null;
		}

		List<JSONObject> awaitCount( int count ) throws InterruptedException {
			long deadline = System.currentTimeMillis() + TIMEOUT;
			while ( System.currentTimeMillis() < deadline ) {
				Net.update();
				synchronized ( received ) {
					if ( received.size() >= count ) return new ArrayList<>( received );
				}
				Thread.sleep( 5 );
			}
			return null;
		}

		String awaitDisconnect() throws InterruptedException {
			long deadline = System.currentTimeMillis() + TIMEOUT;
			while ( System.currentTimeMillis() < deadline ) {
				Net.update();
				synchronized ( disconnects ) {
					if ( !disconnects.isEmpty() ) return disconnects.get( 0 );
				}
				Thread.sleep( 5 );
			}
			return null;
		}
	}

	private static class Recording implements Net.Listener {
		Boolean joinedAsHost;
		boolean joinedAsGuest;
		String joinedSeed;
		String rejected;
		String lost;
		final List<Net.Player> joined = Collections.synchronizedList( new ArrayList<>() );
		final List<Integer> left = Collections.synchronizedList( new ArrayList<>() );
		final List<String> picks = Collections.synchronizedList( new ArrayList<>() );
		final List<String> game = Collections.synchronizedList( new ArrayList<>() );
		final List<String> chats = Collections.synchronizedList( new ArrayList<>() );

		@Override
		public void onRoomJoined( boolean asHost, String seed ) {
			if ( asHost ) joinedAsHost = true;
			else joinedAsGuest = true;
			joinedSeed = seed;
		}

		@Override
		public void onRoomRejected( String reason ) {
			rejected = reason;
		}

		@Override
		public void onPlayerJoin( Net.Player player ) {
			joined.add( player );
		}

		@Override
		public void onPlayerPick( int id, String cls ) {
			picks.add( id + "|" + cls );
		}

		@Override
		public void onPlayerLeave( int id ) {
			left.add( id );
		}

		@Override
		public void onGame( int from, JSONObject msg ) {
			game.add( from + "|" + msg.toString() );
		}

		@Override
		public void onChat( int id, String name, String text ) {
			chats.add( id + "|" + name + "|" + text );
		}

		@Override
		public void onRoomLost( String reason ) {
			lost = reason;
		}
	}
}
