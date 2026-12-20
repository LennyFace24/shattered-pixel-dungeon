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

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * The LAN room. One player hosts and everyone else connects to them by IP, with the host
 * relaying messages so that clients never need to reach each other.
 *
 * Messages from the game itself are passed on unread, so that nothing in here needs to know
 * what a dungeon is.
 *
 * Network threads only move bytes and queue events. Everything that touches the room,
 * including every listener callback, happens on the render thread inside update().
 */
public class Net {

	public enum State { OFFLINE, CONNECTING, HOSTING, JOINED }

	public static class Player {
		public int id;
		public String name = "";
		/** The hero they want to play, as a class name, or "" while they haven't chosen one. */
		public String cls = "";

		public Player copy() {
			Player copy = new Player();
			copy.id = id;
			copy.name = name;
			copy.cls = cls;
			return copy;
		}
	}

	/** Room events, always delivered on the render thread. */
	public interface Listener {
		void onRoomJoined( boolean asHost, String seed );
		void onRoomRejected( String reason );
		void onPlayerJoin( Player player );
		/** A player chose, or chose again, the hero they want to play. */
		void onPlayerPick( int id, String cls );
		void onPlayerLeave( int id );
		/**
		 * A message from the game: on the host it comes from the player with that id, on a
		 * client from the host. They arrive in the order they were sent.
		 */
		void onGame( int from, JSONObject msg );
		void onChat( int id, String name, String text );
		/** An active room ended unexpectedly, such as losing the host. */
		void onRoomLost( String reason );
	}

	private enum EventType { CONNECTED, CONNECT_FAILED, MESSAGE, DISCONNECT }

	private static class Event {
		final EventType type;
		final NetLink link;
		final JSONObject msg;
		/** Why a connection attempt failed. */
		final String reason;

		Event( EventType type, NetLink link, JSONObject msg ) {
			this.type = type;
			this.link = link;
			this.msg = msg;
			this.reason = null;
		}

		Event( EventType type, String reason ) {
			this.type = type;
			this.link = null;
			this.msg = null;
			this.reason = reason;
		}
	}

	/** The host is always the first player in the room. */
	public static final int HOST_ID = 1;

	//how long to wait when connecting, and how long a peer has to complete the handshake.
	//not final so that tests can shorten them
	static long connectTimeout = 8000;
	static long helloTimeout = 10000;

	private static State state = State.OFFLINE;

	/** Receives room events, always on the render thread. */
	private static Listener listener;

	/** The game version that everyone in the room must be running. */
	private static int roomVersion;

	private static String roomSeed = "";
	private static int nextId = HOST_ID + 1;
	/** Set once the run has begun, from which point nobody else is let in. */
	private static boolean started;
	private static ArrayList<Player> players = new ArrayList<>();

	//hosting
	private static ServerSocket server;
	private static ArrayList<NetLink> links = new ArrayList<>();

	//joined
	private static NetLink host;
	private static long connectingSince;

	//filled in on network threads, drained on the render thread
	private static final ConcurrentLinkedQueue<Event> events = new ConcurrentLinkedQueue<>();

	private static final NetLink.Listener peerListener = new NetLink.Listener() {
		@Override
		public void onMessage( NetLink link, JSONObject msg ) {
			events.add( new Event( EventType.MESSAGE, link, msg ) );
		}

		@Override
		public void onDisconnect( NetLink link, String reason ) {
			events.add( new Event( EventType.DISCONNECT, link, null ) );
		}
	};

	// **********************
	// *** Queries ***
	// **********************

	public static synchronized State state() {
		return state;
	}

	/** True while in a room, whether hosting or joined. */
	public static synchronized boolean active() {
		return state == State.HOSTING || state == State.JOINED;
	}

	public static synchronized boolean isHost() {
		return state == State.HOSTING;
	}

	/** True once the run has begun and the room stopped letting players in. */
	public static synchronized boolean started() {
		return started;
	}

	public static synchronized String seed() {
		return roomSeed;
	}

	/** This player's id in the room, or -1 if there is no room yet. */
	public static synchronized int myId() {
		return state == State.HOSTING ? HOST_ID : host != null ? host.id : -1;
	}

	/** A snapshot of everyone in the room, including this player. */
	public static synchronized List<Player> players() {
		ArrayList<Player> result = new ArrayList<>();
		for ( Player p : players ) {
			result.add( p.copy() );
		}
		return result;
	}

	public static synchronized Player player( int id ) {
		for ( Player p : players ) {
			if ( p.id == id ) return p;
		}
		return null;
	}

	// **********************
	// *** Starting a room ***
	// **********************

	/**
	 * Opens a room on the given port. Returns false if the port can't be used, in which case
	 * the room stays offline. Must be called on the render thread.
	 */
	public static synchronized boolean host( int port, String name, int versionCode, String seed ) {
		if ( state != State.OFFLINE ) leave();

		//a port only just let go of, as when a room is opened again right after one closed,
		//may still be settling: it gets a moment, but no longer than that
		ServerSocket socket = null;
		for ( int attempt = 0; attempt < 6 && socket == null; attempt++ ) {
			if ( attempt > 0 ) {
				try {
					Thread.sleep( 100 );
				} catch ( InterruptedException e ) {
					Thread.currentThread().interrupt();
					return false;
				}
			}
			try {
				socket = new ServerSocket();
				socket.setReuseAddress( true );
				socket.bind( new InetSocketAddress( port ) );
			} catch ( IOException e ) {
				socket = null;
			}
		}
		if ( socket == null ) return false;

		server = socket;
		roomVersion = versionCode;
		roomSeed = seed == null ? "" : seed;
		nextId = HOST_ID + 1;
		started = false;

		Player me = new Player();
		me.id = HOST_ID;
		me.name = NetProtocol.cleanText( name, NetProtocol.MAX_NAME );
		players.add( me );

		state = State.HOSTING;

		Thread accept = new Thread( "SHPD Net Host" ) {
			@Override
			public void run() {
				acceptLoop();
			}
		};
		accept.setDaemon( true );
		accept.start();

		if ( listener != null ) listener.onRoomJoined( true, roomSeed );
		return true;
	}

	/**
	 * Connects to a room at "address" or "address:port". Returns false if the address can't be
	 * read, otherwise the outcome arrives later as either onRoomJoined or onRoomRejected.
	 */
	public static synchronized boolean join( String address, String name, int versionCode ) {
		if ( state != State.OFFLINE ) leave();

		address = address == null ? "" : address.trim();
		String hostAddress = address;
		int port = NetProtocol.DEFAULT_PORT;

		if ( address.startsWith( "[" ) ) {
			//an IPv6 literal in brackets, with an optional port after it
			int end = address.indexOf( ']' );
			if ( end < 0 ) return false;
			hostAddress = address.substring( 1, end );
			if ( address.length() > end + 1 ) {
				if ( address.charAt( end + 1 ) != ':' ) return false;
				port = NetProtocol.parsePort( address.substring( end + 2 ) );
				if ( port < 0 ) return false;
			}
		} else {
			int colon = address.lastIndexOf( ':' );
			//with exactly one colon this is host:port, otherwise it's a bare address (IPv6 has several)
			if ( colon >= 0 && address.indexOf( ':' ) == colon ) {
				port = NetProtocol.parsePort( address.substring( colon + 1 ) );
				if ( port < 0 ) return false;
				hostAddress = address.substring( 0, colon );
			}
		}
		if ( hostAddress.isEmpty() ) return false;

		roomVersion = versionCode;
		connectingSince = System.currentTimeMillis();
		state = State.CONNECTING;

		final String target = hostAddress;
		final int targetPort = port;
		final String playerName = NetProtocol.cleanText( name, NetProtocol.MAX_NAME );
		final int version = versionCode;
		Thread connect = new Thread( "SHPD Net Connect" ) {
			@Override
			public void run() {
				//created inside the try, as a device can refuse the socket itself
				Socket socket = null;
				try {
					socket = new Socket();
					socket.connect( new InetSocketAddress( target, targetPort ), (int) connectTimeout );

					NetLink link = new NetLink( socket, peerListener );
					//queued before hello is sent, so it is always handled before the host's reply
					events.add( new Event( EventType.CONNECTED, link, null ) );

					JSONObject hello = NetProtocol.msg( NetProtocol.HELLO );
					hello.put( NetProtocol.PROTO, NetProtocol.VERSION );
					hello.put( NetProtocol.VER, version );
					hello.put( NetProtocol.NAME, playerName );
					link.send( hello );
				} catch ( IOException e ) {
					events.add( new Event( EventType.CONNECT_FAILED, NetProtocol.connectReason( e ) ) );
					closeQuietly( socket );
				}
			}
		};
		connect.setDaemon( true );
		connect.start();
		return true;
	}

	private static void closeQuietly( Socket socket ) {
		if ( socket == null ) return;
		try {
			socket.close();
		} catch ( IOException ignored ) {
			//nothing left to clean up
		}
	}

	/** Leaves the room. Other players are told before the connections are closed. */
	public static synchronized void leave() {
		if ( state == State.OFFLINE ) return;

		if ( state == State.JOINED && host != null && host.id >= 0 ) {
			host.send( NetProtocol.msg( NetProtocol.BYE ) );
			host.closeAfterSending( "left" );
		} else if ( state == State.HOSTING ) {
			broadcast( NetProtocol.msg( NetProtocol.BYE ), null );
			for ( NetLink link : links ) {
				link.closeAfterSending( "room closed" );
			}
		}
		cleanup();
	}

	/** Closes the room to newcomers, from when the run begins. */
	public static synchronized void start() {
		started = true;
	}

	/** Lets newcomers into the room again, as when the run that began in it is over. */
	public static synchronized void reopen() {
		started = false;
	}

	public static synchronized void setListener( Listener listener ) {
		Net.listener = listener;
	}

	private static void cleanup() {
		if ( server != null ) {
			try {
				server.close();
			} catch ( IOException ignored ) {
				//closing is what we wanted, whether or not it was still open
			}
		}
		server = null;

		if ( host != null ) {
			//a link that is closing after its last message closes itself once that is sent
			if ( !host.isClosing() ) host.close( "left" );
			host = null;
		}
		for ( NetLink link : links ) {
			if ( !link.isClosing() ) link.close( "room closed" );
		}
		links.clear();
		players.clear();

		roomSeed = "";
		nextId = HOST_ID + 1;
		started = false;
		state = State.OFFLINE;
	}

	private static void acceptLoop() {
		while ( true ) {
			Socket socket;
			try {
				socket = server.accept();
			} catch ( IOException e ) {
				//the server socket was closed, which means the room is over
				return;
			}
			//the newcomer isn't part of the room until it says hello
			NetLink link = new NetLink( socket, peerListener );
			events.add( new Event( EventType.CONNECTED, link, null ) );
		}
	}

	// **********************
	// *** Sending ***
	// **********************

	//these are safe to call from any thread, they only queue a message

	public static synchronized void sendChat( String text ) {
		text = NetProtocol.cleanText( text, NetProtocol.MAX_CHAT );
		if ( text.isEmpty() ) return;

		if ( state == State.HOSTING ) {
			Player me = player( HOST_ID );
			JSONObject chat = NetProtocol.msg( NetProtocol.CHAT );
			chat.put( NetProtocol.ID, HOST_ID );
			chat.put( NetProtocol.NAME, me != null ? me.name : "" );
			chat.put( NetProtocol.TEXT, text );
			broadcast( chat, null );
			//the host's own messages skip the network, but get displayed the same way
			if ( listener != null ) listener.onChat( HOST_ID, me != null ? me.name : "", text );
		} else if ( state == State.JOINED ) {
			JSONObject chat = NetProtocol.msg( NetProtocol.CHAT );
			chat.put( NetProtocol.TEXT, text );
			host.send( chat );
		}
	}

	/** Chooses the hero this player wants for the run. Does nothing once the run has begun. */
	public static synchronized void pick( String cls ) {
		if ( !active() || started ) return;
		cls = NetProtocol.cleanClass( cls );

		if ( state == State.JOINED ) {
			host.send( NetProtocol.msg( NetProtocol.PICK ).put( NetProtocol.CLS, cls ) );
			return;
		}

		Player me = player( HOST_ID );
		if ( me != null ) me.cls = cls;
		JSONObject pick = NetProtocol.msg( NetProtocol.PICK );
		pick.put( NetProtocol.ID, HOST_ID );
		pick.put( NetProtocol.CLS, cls );
		broadcast( pick, null );
		//the host's own pick skips the network, but reaches the game the same way
		if ( listener != null ) listener.onPlayerPick( HOST_ID, cls );
	}

	/**
	 * Sends a game message to the host. Returns false if they can't take it, which means the
	 * room is gone or the host is too far behind. Only a client can.
	 */
	public static synchronized boolean sendGame( JSONObject msg ) {
		return state == State.JOINED && host != null && host.send( NetProtocol.game( msg ) );
	}

	/**
	 * Sends a game message to one other player. Returns false if they aren't in the room, or
	 * are too far behind to take it. Only the host can.
	 */
	public static synchronized boolean sendGame( int playerId, JSONObject msg ) {
		if ( state != State.HOSTING || playerId == HOST_ID ) return false;
		for ( NetLink link : links ) {
			if ( link.id == playerId ) return link.send( NetProtocol.game( msg ) );
		}
		return false;
	}

	/**
	 * Sends a game message to every other player. Returns those who didn't take it, so that
	 * they can be brought up to date some other way. Only the host can.
	 */
	public static synchronized ArrayList<Integer> broadcastGame( JSONObject msg ) {
		ArrayList<Integer> missed = new ArrayList<>();
		if ( state != State.HOSTING ) return missed;
		for ( NetLink link : links ) {
			if ( link.id >= 0 && !link.send( NetProtocol.game( msg ) ) ) missed.add( link.id );
		}
		return missed;
	}

	private static void broadcast( JSONObject msg, NetLink except ) {
		for ( NetLink link : links ) {
			//links without an id haven't finished their handshake and don't know the room yet
			if ( link != except && link.id >= 0 ) link.send( msg );
		}
	}

	// **********************
	// *** Receiving ***
	// **********************

	/** Delivers pending network events. Call once per frame on the render thread. */
	public static synchronized void update() {
		Event event;
		while ( ( event = events.poll() ) != null ) {
			try {
				handle( event );
			} catch ( Exception e ) {
				//a malformed message must never take down the render thread
				System.err.println( "SHPD-Net: dropped a message, " + e );
				e.printStackTrace();
			}
		}

		long time = System.currentTimeMillis();
		if ( state == State.CONNECTING && time - connectingSince > connectTimeout + helloTimeout ) {
			//connected to something that never answered the handshake
			cleanup();
			if ( listener != null ) listener.onRoomRejected( NetProtocol.R_TIMEOUT );
		} else if ( state == State.HOSTING ) {
			for ( NetLink link : new ArrayList<>( links ) ) {
				if ( link.id < 0 && time - link.createdAt > helloTimeout ) {
					closeLink( link, "no hello" );
				}
			}
		}
	}

	private static void handle( Event event ) {
		if ( state == State.HOSTING ) {
			handleHost( event );
		} else if ( state == State.CONNECTING || state == State.JOINED ) {
			handleClient( event );
		}
		//events left over from a room that already ended are simply dropped
	}

	private static void handleHost( Event event ) {
		NetLink link = event.link;
		if ( link != null && !links.contains( link ) ) {
			//a connection that is already gone before we saw it doesn't need tracking
			if ( event.type != EventType.CONNECTED && event.type != EventType.MESSAGE ) return;
			links.add( link );
		}

		switch ( event.type ) {
			case CONNECTED:
				//waiting for the newcomer's hello, update() drops peers that never send one
				break;
			case CONNECT_FAILED:
				break;
			case DISCONNECT: {
				int id = link.id;
				links.remove( link );
				if ( removePlayer( id ) ) {
					JSONObject leave = NetProtocol.msg( NetProtocol.LEAVE );
					leave.put( NetProtocol.ID, id );
					broadcast( leave, link );
					if ( listener != null ) listener.onPlayerLeave( id );
				}
				break;
			}
			case MESSAGE:
				String type = event.msg.optString( NetProtocol.TYPE, "" );
				if ( link.id < 0 ) {
					if ( NetProtocol.HELLO.equals( type ) ) onHello( link, event.msg );
					else closeLink( link, "no hello" );
				} else if ( NetProtocol.BYE.equals( type ) ) {
					closeLink( link, "left" );
				} else if ( link.isClosing() ) {
					//a leaving player's goodbye was their last word
				} else if ( NetProtocol.CHAT.equals( type ) ) {
					onClientChat( link, event.msg );
				} else if ( NetProtocol.PICK.equals( type ) ) {
					onClientPick( link, event.msg );
				} else if ( NetProtocol.GAME.equals( type ) ) {
					JSONObject game = event.msg.optJSONObject( NetProtocol.PAYLOAD );
					if ( game != null && listener != null ) listener.onGame( link.id, game );
				}
				break;
		}
	}

	private static void onHello( NetLink link, JSONObject msg ) {
		String reason = null;
		if ( msg.optInt( NetProtocol.PROTO, -1 ) != NetProtocol.VERSION ) {
			reason = NetProtocol.R_PROTOCOL;
		} else if ( msg.optInt( NetProtocol.VER, -1 ) != roomVersion ) {
			reason = NetProtocol.R_VERSION;
		} else if ( players.size() >= NetProtocol.MAX_PLAYERS ) {
			reason = NetProtocol.R_FULL;
		} else if ( started ) {
			reason = NetProtocol.R_STARTED;
		}
		if ( reason != null ) {
			JSONObject reject = NetProtocol.msg( NetProtocol.REJECT );
			reject.put( NetProtocol.REASON, reason );
			link.send( reject );
			closeLink( link, reason );
			return;
		}

		Player player = new Player();
		player.id = link.id = nextId++;
		player.name = NetProtocol.cleanText( msg.optString( NetProtocol.NAME, "" ), NetProtocol.MAX_NAME );
		players.add( player );

		JSONObject welcome = NetProtocol.msg( NetProtocol.WELCOME );
		welcome.put( NetProtocol.ID, player.id );
		welcome.put( NetProtocol.SEED, roomSeed );
		welcome.put( NetProtocol.PLAYERS, NetProtocol.players( players ) );
		link.send( welcome );

		JSONObject join = NetProtocol.msg( NetProtocol.JOIN );
		NetProtocol.putPlayer( join, player.id, player.name, player.cls );
		broadcast( join, link );

		if ( listener != null ) listener.onPlayerJoin( player.copy() );
	}

	private static void onClientChat( NetLink link, JSONObject msg ) {
		String text = NetProtocol.cleanText( msg.optString( NetProtocol.TEXT, "" ), NetProtocol.MAX_CHAT );
		if ( text.isEmpty() ) return;

		Player player = player( link.id );
		JSONObject chat = NetProtocol.msg( NetProtocol.CHAT );
		chat.put( NetProtocol.ID, link.id );
		chat.put( NetProtocol.NAME, player != null ? player.name : "" );
		chat.put( NetProtocol.TEXT, text );
		broadcast( chat, link );
		if ( listener != null ) listener.onChat( link.id, chat.optString( NetProtocol.NAME, "" ), text );
	}

	private static void onClientPick( NetLink link, JSONObject msg ) {
		String cls = NetProtocol.cleanClass( msg.optString( NetProtocol.CLS, "" ) );

		Player player = player( link.id );
		if ( player == null ) return;
		player.cls = cls;

		//the sender's own id is never trusted, every relayed message carries the id of its link,
		//and the sender gets it back as well, so that everyone agrees on the room
		JSONObject relay = NetProtocol.msg( NetProtocol.PICK );
		relay.put( NetProtocol.ID, link.id );
		relay.put( NetProtocol.CLS, cls );
		broadcast( relay, null );

		if ( listener != null ) listener.onPlayerPick( link.id, cls );
	}

	private static boolean removePlayer( int id ) {
		if ( id < 0 ) return false;
		for ( Player p : players ) {
			if ( p.id == id ) {
				players.remove( p );
				return true;
			}
		}
		return false;
	}

	private static void closeLink( NetLink link, String reason ) {
		//a rejection has to arrive before the connection closes, so let the queue drain first
		link.closeAfterSending( reason );
	}

	private static void handleClient( Event event ) {
		switch ( event.type ) {
			case CONNECT_FAILED:
				if ( state != State.CONNECTING ) return;
				cleanup();
				if ( listener != null ) listener.onRoomRejected( event.reason );
				return;
			case CONNECTED:
				if ( state != State.CONNECTING || host != null ) {
					event.link.close( "unexpected connection" );
					return;
				}
				host = event.link;
				return;
			case DISCONNECT:
				if ( event.link != host ) return;
				boolean wasInRoom = state == State.JOINED;
				cleanup();
				if ( listener != null ) {
					if ( wasInRoom ) listener.onRoomLost( NetProtocol.R_LOST );
					else listener.onRoomRejected( NetProtocol.R_LOST );
				}
				return;
			case MESSAGE:
				if ( event.link != host ) return;
				onHostMessage( event.msg );
				return;
		}
	}

	private static Player readPlayer( JSONObject entry ) {
		int id = entry.optInt( NetProtocol.ID, -1 );
		if ( id < 0 ) return null;
		Player player = new Player();
		player.id = id;
		player.name = NetProtocol.cleanText( entry.optString( NetProtocol.NAME, "" ), NetProtocol.MAX_NAME );
		player.cls = NetProtocol.cleanClass( entry.optString( NetProtocol.CLS, "" ) );
		return player;
	}

	private static void onHostMessage( JSONObject msg ) {
		String type = msg.optString( NetProtocol.TYPE, "" );

		if ( NetProtocol.WELCOME.equals( type ) ) {
			if ( state != State.CONNECTING || host.id >= 0 ) return;
			host.id = msg.optInt( NetProtocol.ID, -1 );
			if ( host.id < 0 ) return;

			roomSeed = msg.optString( NetProtocol.SEED, "" );
			players.clear();
			JSONArray list = msg.optJSONArray( NetProtocol.PLAYERS );
			if ( list != null ) {
				for ( int i = 0; i < list.length(); i++ ) {
					JSONObject entry = list.optJSONObject( i );
					if ( entry != null ) {
						Player player = readPlayer( entry );
						if ( player != null ) players.add( player );
					}
				}
			}
			if ( player( host.id ) == null ) {
				Player me = new Player();
				me.id = host.id;
				players.add( me );
			}

			state = State.JOINED;
			if ( listener != null ) listener.onRoomJoined( false, roomSeed );

		} else if ( NetProtocol.REJECT.equals( type ) ) {
			if ( state != State.CONNECTING ) return;
			String reason = msg.optString( NetProtocol.REASON, NetProtocol.R_LOST );
			cleanup();
			if ( listener != null ) listener.onRoomRejected( reason );

		} else if ( state != State.JOINED ) {
			return;

		} else if ( NetProtocol.JOIN.equals( type ) ) {
			Player player = readPlayer( msg );
			if ( player != null && player( player.id ) == null ) {
				players.add( player );
				if ( listener != null ) listener.onPlayerJoin( player.copy() );
			}

		} else if ( NetProtocol.LEAVE.equals( type ) ) {
			int id = msg.optInt( NetProtocol.ID, -1 );
			if ( removePlayer( id ) && listener != null ) listener.onPlayerLeave( id );

		} else if ( NetProtocol.PICK.equals( type ) ) {
			int id = msg.optInt( NetProtocol.ID, -1 );
			String cls = NetProtocol.cleanClass( msg.optString( NetProtocol.CLS, "" ) );
			Player player = player( id );
			if ( player != null ) {
				player.cls = cls;
				if ( listener != null ) listener.onPlayerPick( id, cls );
			}

		} else if ( NetProtocol.GAME.equals( type ) ) {
			JSONObject game = msg.optJSONObject( NetProtocol.PAYLOAD );
			if ( game != null && listener != null ) listener.onGame( HOST_ID, game );

		} else if ( NetProtocol.CHAT.equals( type ) ) {
			int id = msg.optInt( NetProtocol.ID, -1 );
			String text = NetProtocol.cleanText( msg.optString( NetProtocol.TEXT, "" ), NetProtocol.MAX_CHAT );
			if ( !text.isEmpty() && listener != null ) {
				listener.onChat( id, NetProtocol.cleanText( msg.optString( NetProtocol.NAME, "" ),
						NetProtocol.MAX_NAME ), text );
			}

		} else if ( NetProtocol.BYE.equals( type ) ) {
			cleanup();
			if ( listener != null ) listener.onRoomLost( NetProtocol.R_HOST_CLOSE );
		}
	}
}
