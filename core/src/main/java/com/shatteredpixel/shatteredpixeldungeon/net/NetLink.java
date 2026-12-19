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

import org.json.JSONException;
import org.json.JSONObject;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Socket;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * A single TCP connection to another player. Each message is a JSON object encoded as UTF-8
 * and prefixed with its length as a 4-byte big-endian integer, so the bytes on the wire are
 * the same on every platform.
 *
 * Reading and writing each get their own thread, so neither the network nor a stalled peer
 * can hold up the game. Methods that queue messages are safe to call from any thread.
 */
public class NetLink {

	public interface Listener {
		//these are always called on network threads, never on the render thread
		void onMessage( NetLink link, JSONObject msg );
		void onDisconnect( NetLink link, String reason );
	}

	//a peer that falls this far behind isn't keeping up, so drop it rather than grow without bound
	private static final int MAX_OUTBOX = 1024;

	private final Socket socket;
	private final Listener listener;
	private final LinkedBlockingQueue<byte[]> outbox = new LinkedBlockingQueue<>();
	private final AtomicBoolean closed = new AtomicBoolean( false );

	/** When the connection was created, used to time out peers that never say hello. */
	public final long createdAt = System.currentTimeMillis();

	/** The player id the host assigned to the far end, or -1 before the handshake. */
	public volatile int id = -1;

	private volatile String closeReason = "closed";
	private volatile boolean closing = false;

	public NetLink( Socket socket, Listener listener ) {
		this.socket = socket;
		this.listener = listener;

		try {
			socket.setTcpNoDelay( true );
		} catch ( SocketException e ) {
			//not supported on this platform, messages will just be a little slower
		}

		Thread reader = new Thread( "SHPD Net Reader" ) {
			@Override
			public void run() {
				readLoop();
			}
		};
		Thread writer = new Thread( "SHPD Net Writer" ) {
			@Override
			public void run() {
				writeLoop();
			}
		};
		reader.setDaemon( true );
		writer.setDaemon( true );
		reader.start();
		writer.start();
	}

	public boolean isClosed() {
		return closed.get();
	}

	/**
	 * Queues a message to be sent. Returns false if the connection is already closed or the
	 * peer is too far behind to keep up.
	 */
	public boolean send( JSONObject msg ) {
		if ( closed.get() || outbox.size() >= MAX_OUTBOX ) return false;

		byte[] body = msg.toString().getBytes( StandardCharsets.UTF_8 );
		byte[] frame = new byte[4 + body.length];
		frame[0] = (byte) (body.length >>> 24);
		frame[1] = (byte) (body.length >>> 16);
		frame[2] = (byte) (body.length >>> 8);
		frame[3] = (byte) body.length;
		System.arraycopy( body, 0, frame, 4, body.length );

		outbox.add( frame );
		return true;
	}

	/** Closes the connection. The listener is told the reason exactly once, no matter who closes it. */
	public void close( String reason ) {
		if ( !closed.compareAndSet( false, true ) ) return;

		try {
			socket.close();
		} catch ( IOException e ) {
			//the socket was already gone, which is the outcome we wanted anyway
		}
		listener.onDisconnect( this, reason );
	}

	/**
	 * Sends everything that is queued (and anything queued after this call), then closes the
	 * connection. Used when the last message matters, such as a rejection or a goodbye.
	 */
	public void closeAfterSending( String reason ) {
		if ( closed.get() ) return;
		closeReason = reason;
		closing = true;
		outbox.add( new byte[0] );
	}

	/** True if this link is waiting to finish sending before it closes itself. */
	public boolean isClosing() {
		return closing;
	}

	private void readLoop() {
		String reason = null;
		try {
			InputStream in = socket.getInputStream();
			DataInputStream data = new DataInputStream( in );
			while ( !closed.get() ) {
				int length = data.readInt();
				if ( length <= 0 || length > NetProtocol.MAX_FRAME ) {
					reason = "invalid frame length " + length;
					break;
				}
				byte[] body = new byte[length];
				data.readFully( body );
				JSONObject msg;
				try {
					msg = new JSONObject( new String( body, StandardCharsets.UTF_8 ) );
				} catch ( JSONException e ) {
					//whatever is on the other end isn't speaking our protocol
					reason = "unreadable message";
					break;
				}
				listener.onMessage( this, msg );
			}
		} catch ( IOException e ) {
			reason = closed.get() ? "closed" : "connection lost";
		}
		close( reason );
	}

	private void writeLoop() {
		try {
			DataOutputStream out = new DataOutputStream( socket.getOutputStream() );
			while ( !closed.get() ) {
				byte[] frame = outbox.poll( 200, TimeUnit.MILLISECONDS );
				if ( frame == null ) continue;
				//an empty frame is the signal to close once everything before it has been sent
				if ( frame.length == 0 ) {
					out.flush();
					close( closeReason );
					return;
				}
				out.write( frame );
				out.flush();
			}
		} catch ( IOException | InterruptedException e ) {
			//a failed write closes the socket, and the reader thread handles the cleanup
			close( "connection lost" );
		}
	}
}
