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

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;

/**
 * Constants and helpers for the LAN wire protocol.
 *
 * Every message is a JSON object with a "t" field naming its type. Room messages only carry
 * integers and strings: the JSON implementation bundled with Android is a reduced one. The
 * game messages that ride inside them carry whole saved objects as well, see {@link LanCodec}.
 */
public final class NetProtocol {

	/** Bump whenever messages change in a way that older builds can't talk to. */
	public static final int VERSION = 2;

	public static final int DEFAULT_PORT = 22222;

	public static final int MAX_PLAYERS = 4;

	/** Any frame larger than this is treated as a broken connection. A whole floor fits in one. */
	public static final int MAX_FRAME = 8 << 20;

	public static final int MAX_NAME = 16;
	public static final int MAX_CHAT = 200;
	/** Longer names than any hero class has, so that junk can't be passed off as one. */
	public static final int MAX_CLASS = 16;

	/** How many of this device's addresses the host is shown to pass on. */
	public static final int MAX_ADDRESSES = 3;

	/** The field naming every message's type. */
	public static final String TYPE = "t";

	public static final String HELLO   = "hello";
	public static final String WELCOME = "welcome";
	public static final String REJECT  = "reject";
	public static final String JOIN    = "join";
	public static final String LEAVE   = "leave";
	/** Someone in the lobby chose their hero. */
	public static final String PICK    = "pick";
	/** A message from the game itself, passed on unread. */
	public static final String GAME    = "game";
	public static final String CHAT    = "chat";
	public static final String BYE     = "bye";

	public static final String ID      = "id";
	public static final String NAME    = "name";
	public static final String CLS     = "cls";
	public static final String PROTO   = "proto";
	public static final String VER     = "ver";
	public static final String SEED    = "seed";
	public static final String PLAYERS = "players";
	public static final String REASON  = "reason";
	public static final String TEXT    = "text";
	/** The game message inside a "game" message. */
	public static final String PAYLOAD = "g";

	//reasons a room can be refused or end, these are matched to text by the game
	public static final String R_VERSION    = "version";
	public static final String R_PROTOCOL   = "protocol";
	public static final String R_FULL       = "full";
	public static final String R_STARTED    = "started";
	public static final String R_CONNECT    = "connect";
	public static final String R_BIND       = "bind";
	public static final String R_TIMEOUT    = "timeout";
	public static final String R_DENIED     = "denied";
	public static final String R_HOST_CLOSE = "host_close";
	public static final String R_LOST       = "lost";

	private NetProtocol() {}

	public static JSONObject msg( String type ) {
		JSONObject msg = new JSONObject();
		msg.put( TYPE, type );
		return msg;
	}

	/** The room's envelope for a game message, which is carried just as it is. */
	public static JSONObject game( JSONObject message ) {
		return msg( GAME ).put( PAYLOAD, message );
	}

	/** The text of a hero class name as it travels, or "" if there isn't one. */
	public static String cleanClass( String cls ) {
		return cls == null ? "" : NetProtocol.cleanText( cls, MAX_CLASS );
	}

	public static void putPlayer( JSONObject msg, int id, String name, String cls ) {
		msg.put( ID, id );
		msg.put( NAME, name );
		msg.put( CLS, cls );
	}

	public static JSONArray players( Iterable<Net.Player> players ) {
		JSONArray array = new JSONArray();
		for ( Net.Player p : players ) {
			JSONObject entry = new JSONObject();
			putPlayer( entry, p.id, p.name, p.cls );
			array.put( entry );
		}
		return array;
	}

	/**
	 * Why a connection attempt failed, as one of the reasons above. The device itself keeping
	 * the app off the network, as Android does without its local network permission, gets a
	 * reason of its own, because no address or port will ever fix that.
	 */
	public static String connectReason( Exception error ) {
		if ( error instanceof SocketTimeoutException ) return R_TIMEOUT;
		if ( error instanceof SocketException && isRefusedBySystem( (SocketException) error ) ) return R_DENIED;
		return R_CONNECT;
	}

	private static boolean isRefusedBySystem( SocketException error ) {
		String message = String.valueOf( error.getMessage() );
		for ( String word : new String[]{ "EPERM", "EACCES", "denied", "not permitted" } ) {
			if ( message.contains( word ) ) return true;
		}
		return false;
	}

	/**
	 * This device's IPv4 addresses that other players can join on, as many as MAX_ADDRESSES.
	 * Addresses of ordinary home networks come first, the rest (virtual networks and the like) after.
	 */
	public static List<String> localAddresses( int port ) {
		List<String> home = new ArrayList<>();
		List<String> other = new ArrayList<>();
		try {
			Enumeration<NetworkInterface> cards = NetworkInterface.getNetworkInterfaces();
			if ( cards == null ) return new ArrayList<>();
			for ( NetworkInterface card : Collections.list( cards ) ) {
				if ( card.isLoopback() || !card.isUp() ) continue;
				for ( InetAddress address : Collections.list( card.getInetAddresses() ) ) {
					//an address that only means something on this one link is of no use to anyone else
					if ( !( address instanceof Inet4Address ) || address.isLinkLocalAddress() ) continue;
					( address.isSiteLocalAddress() ? home : other ).add( address.getHostAddress() + ":" + port );
				}
			}
		} catch ( SocketException e ) {
			//then the lists hold whatever addresses could be read before
		}
		Collections.sort( home );
		Collections.sort( other );
		home.addAll( other );
		return new ArrayList<>( home.subList( 0, Math.min( home.size(), MAX_ADDRESSES ) ) );
	}

	/** Reads a port number, or -1 if the text isn't one. */
	public static int parsePort( String text ) {
		try {
			int port = Integer.parseInt( text.trim() );
			return port > 0 && port <= 65535 ? port : -1;
		} catch ( NumberFormatException e ) {
			return -1;
		}
	}

	/**
	 * Trims user-entered text and flattens control characters (including line breaks), so that
	 * it can't break up the player list or the chat log.
	 */
	public static String cleanText( String text, int maxLength ) {
		if ( text == null ) return "";
		text = text.replaceAll( "\\p{Cntrl}", " " ).trim();
		if ( text.length() > maxLength ) text = text.substring( 0, maxLength );
		return text;
	}
}
