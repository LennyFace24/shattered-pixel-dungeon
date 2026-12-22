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

package com.shatteredpixel.shatteredpixeldungeon.windows;

import com.shatteredpixel.shatteredpixeldungeon.actors.hero.HeroClass;
import com.shatteredpixel.shatteredpixeldungeon.messages.Messages;
import com.shatteredpixel.shatteredpixeldungeon.net.Lan;
import com.shatteredpixel.shatteredpixeldungeon.net.Net;
import com.shatteredpixel.shatteredpixeldungeon.net.NetProtocol;
import com.shatteredpixel.shatteredpixeldungeon.scenes.PixelScene;
import com.shatteredpixel.shatteredpixeldungeon.sprites.CharSprite;
import com.shatteredpixel.shatteredpixeldungeon.ui.Icons;
import com.shatteredpixel.shatteredpixeldungeon.ui.RedButton;
import com.shatteredpixel.shatteredpixeldungeon.ui.RenderedTextBlock;
import com.shatteredpixel.shatteredpixeldungeon.ui.Window;
import com.watabou.utils.Callback;
import com.watabou.utils.DeviceCompat;

import java.util.List;

/**
 * The LAN room. It follows the room's state: creating or joining a room, then the list of
 * players and their heroes once one has been entered.
 */
public class WndLan extends Window {

	private static final int WIDTH		= 132;
	private static final int BTN_HEIGHT	= 16;
	private static final int MARGIN		= 2;

	private final RenderedTextBlock status;
	private final RenderedTextBlock players;
	private final RenderedTextBlock address;
	private final RenderedTextBlock title;

	private final RedButton btnHost;
	private final RedButton btnJoin;
	private final RedButton btnPick;
	private final RedButton btnStart;
	private final RedButton btnChat;
	private final RedButton btnLeave;

	/** The room's state, its players and their heroes the window was last laid out for. */
	private String shownRoom = "";

	public WndLan() {
		super();

		title = PixelScene.renderTextBlock( Messages.get( this, "title" ), 9 );
		title.hardlight( TITLE_COLOR );
		title.setPos( (WIDTH - title.width()) / 2, 0 );
		add( title );

		status = PixelScene.renderTextBlock( "", 6 );
		status.maxWidth( WIDTH - MARGIN * 2 );
		add( status );

		players = PixelScene.renderTextBlock( "", 6 );
		players.maxWidth( WIDTH - MARGIN * 2 );
		add( players );

		address = PixelScene.renderTextBlock( "", 6 );
		address.maxWidth( WIDTH - MARGIN * 2 );
		add( address );

		btnHost = new RedButton( Messages.get( this, "create" ), 7 ) {
			@Override
			protected void onClick() {
				promptForPort();
			}
		};
		add( btnHost );

		btnJoin = new RedButton( Messages.get( this, "join" ), 7 ) {
			@Override
			protected void onClick() {
				promptForAddress();
			}
		};
		add( btnJoin );

		btnPick = new RedButton( Messages.get( this, "pick" ) ) {
			@Override
			protected void onClick() {
				pickHero();
			}
		};
		btnPick.icon( Icons.get( HeroClass.WARRIOR ) );
		add( btnPick );

		//only the host's, as it begins the run for everyone in the room
		btnStart = new RedButton( Messages.get( this, "start" ) ) {
			@Override
			protected void onClick() {
				Lan.startGame();
			}
		};
		btnStart.icon( Icons.get( Icons.ENTER ) );
		btnStart.textColor( TITLE_COLOR );
		add( btnStart );

		btnChat = new RedButton( Messages.get( this, "chat" ) ) {
			@Override
			protected void onClick() {
				hide();
				Lan.showWindow( new WndChat() );
			}
		};
		btnChat.icon( Icons.get( Icons.INFO ) );
		add( btnChat );

		btnLeave = new RedButton( Messages.get( this, "leave" ) ) {
			@Override
			protected void onClick() {
				hide();
				Lan.leave();
			}
		};
		btnLeave.icon( Icons.get( Icons.EXIT ) );
		add( btnLeave );

		layout();
	}

	@Override
	public void update() {
		super.update();

		//heroes get picked while the window is open, and the host's own may be picked for them
		if ( !room().equals( shownRoom ) ) layout();
	}

	/** Rebuilds the window for the room's current state. */
	private void layout() {
		Net.State state = Net.state();
		shownRoom = room();

		boolean failed = state == Net.State.OFFLINE
				&& ( Lan.lastReject() != null || Lan.lastLost() != null );
		status.text( statusText( state ) );
		status.setPos( MARGIN, title.bottom() + MARGIN );
		if ( failed ) {
			status.hardlight( CharSprite.NEGATIVE );
		} else {
			status.resetColor();
		}

		float y = status.bottom() + MARGIN;

		boolean inRoom = state == Net.State.HOSTING || state == Net.State.JOINED;
		//the host is the only one whose address anyone needs
		boolean hosting = state == Net.State.HOSTING;
		//once the run is on there is nothing left to pick or to begin
		boolean running = Lan.hosting() || Lan.mirroring();

		//only the buttons with anything to do are shown
		for ( RedButton button : new RedButton[]{ btnHost, btnJoin, btnPick, btnStart, btnChat, btnLeave } ) {
			button.visible = button.active = false;
		}

		players.visible = players.active = inRoom;
		if ( inRoom ) {
			players.text( playerList() );
			players.setPos( MARGIN, y );
			y = players.bottom() + MARGIN;
		}

		if ( state == Net.State.OFFLINE ) {
			placeRow( btnHost, btnJoin, y );
		} else if ( inRoom ) {
			if ( running ) {
				//only the room is left to talk in or to leave
				placeRow( btnChat, btnLeave, y );
			} else {
				//a hero is picked here, and the run is begun by the host
				btnPick.icon( Icons.get( picked() ) );
				placeRow( btnPick, hosting ? btnStart : null, y );
				y += BTN_HEIGHT + MARGIN;
				placeRow( btnChat, btnLeave, y );
			}
		} else {
			//still connecting, so all there is to do is give up
			placeRow( btnLeave, null, y );
		}
		y += BTN_HEIGHT;

		//under everything there is to press, so that it is reached even where the window doesn't fit
		address.visible = address.active = hosting;
		if ( hosting ) {
			address.text( Messages.get( this, "address" ) + "\n" + hostAddresses() );
			address.setPos( MARGIN, y + MARGIN );
			y = address.bottom();
		}

		resize( WIDTH, (int) (y + MARGIN) );
	}

	/** Lays out up to two buttons on one row, and shows them. Whatever else the window shows stays as it is. */
	private void placeRow( RedButton left, RedButton right, float y ) {
		left.visible = left.active = true;
		if ( right == null ) {
			left.setRect( 0, y, WIDTH, BTN_HEIGHT );
		} else {
			left.setRect( 0, y, (WIDTH - MARGIN) / 2, BTN_HEIGHT );
			right.visible = right.active = true;
			right.setRect( left.right() + MARGIN, y, WIDTH - left.right() - MARGIN, BTN_HEIGHT );
		}
	}

	/** What the window shows: the room's state, and who is in it with which hero. */
	private static String room() {
		StringBuilder room = new StringBuilder( Net.state().name() );
		for ( Net.Player player : Net.players() ) {
			room.append( ' ' ).append( player.id ).append( '=' ).append( player.cls );
		}
		return room.toString();
	}

	private String statusText( Net.State state ) {
		switch ( state ) {
			case CONNECTING:
				return Messages.get( this, "connecting" );
			case HOSTING:
				return Messages.get( this, "hosting", Lan.hostPort(), Net.seed() );
			case JOINED:
				return Messages.get( this, "joined", Net.seed() );
			default:
				if ( Lan.lastReject() != null ) {
					String reason = knownReason( Lan.lastReject() );
					String text = Messages.get( this, "reject_" + reason );
					//on a phone the most likely cause of any of these is a permission, not the address
					if ( DeviceCompat.isAndroid() && ( NetProtocol.R_CONNECT.equals( reason )
							|| NetProtocol.R_TIMEOUT.equals( reason ) || NetProtocol.R_DENIED.equals( reason ) ) ) {
						text += "\n" + Messages.get( this, "lan_hint" );
					}
					return text;
				} else if ( Lan.lastLost() != null ) {
					return Messages.get( this, NetProtocol.R_HOST_CLOSE.equals( Lan.lastLost() )
							? "host_close" : "lost" );
				}
				return Messages.get( this, "hint" );
		}
	}

	//only the reasons the protocol defines have a message, anything else counts as a lost connection
	private String knownReason( String reason ) {
		return NetProtocol.R_VERSION.equals( reason ) ? NetProtocol.R_VERSION
				: NetProtocol.R_PROTOCOL.equals( reason ) ? NetProtocol.R_PROTOCOL
				: NetProtocol.R_FULL.equals( reason ) ? NetProtocol.R_FULL
				: NetProtocol.R_STARTED.equals( reason ) ? NetProtocol.R_STARTED
				: NetProtocol.R_CONNECT.equals( reason ) ? NetProtocol.R_CONNECT
				: NetProtocol.R_TIMEOUT.equals( reason ) ? NetProtocol.R_TIMEOUT
				: NetProtocol.R_DENIED.equals( reason ) ? NetProtocol.R_DENIED
				: NetProtocol.R_LOST;
	}

	/** Where the other players can reach this one, one address per line. */
	private String hostAddresses() {
		List<String> addresses = NetProtocol.localAddresses( Lan.hostPort() );
		if ( addresses.isEmpty() ) return Messages.get( this, "address_none" );
		//a few are enough to find one that works, and the window has only so much room
		if ( addresses.size() > 4 ) addresses = addresses.subList( 0, 4 );
		StringBuilder list = new StringBuilder();
		for ( String entry : addresses ) {
			if ( list.length() > 0 ) list.append( "\n" );
			list.append( entry );
		}
		return list.toString();
	}

	private String playerList() {
		List<Net.Player> everyone = Net.players();
		StringBuilder list = new StringBuilder(
				Messages.get( this, "players_in", everyone.size(), NetProtocol.MAX_PLAYERS ) );
		int me = Net.myId();
		for ( Net.Player player : everyone ) {
			list.append( "\n" ).append( Lan.playerName( player.id ) );
			if ( player.id == me ) {
				list.append( Messages.get( this, "you" ) );
			}
			//the hero they play the run with, or that they haven't picked one yet
			list.append( ": " ).append( heroTitle( player.cls ) );
		}
		if ( Lan.hosting() || Lan.mirroring() ) {
			list.append( "\n\n" ).append( Messages.get( this, "running" ) );
		} else if ( !Net.isHost() ) {
			//everyone but the host is waiting for the host to begin
			list.append( "\n\n" ).append( Messages.get( this, "waiting" ) );
		}
		return list.toString();
	}

	/** The hero this player plays, or the first one there is until they have picked one. */
	private static HeroClass picked() {
		Net.Player me = Net.player( Net.myId() );
		for ( HeroClass cls : HeroClass.values() ) {
			if ( me != null && cls.name().equals( me.cls ) ) return cls;
		}
		return HeroClass.WARRIOR;
	}

	/** The title of the hero class picked, by its name as it travels, or that it is none. */
	private static String heroTitle( String name ) {
		for ( HeroClass cls : HeroClass.values() ) {
			if ( cls.name().equals( name ) ) return cls.title();
		}
		return Messages.get( WndLan.class, "no_hero" );
	}

	/** The heroes a run can be played with, one of which is this player's. */
	private void pickHero() {
		final HeroClass[] classes = HeroClass.values();
		String[] names = new String[classes.length];
		for ( int i = 0; i < classes.length; i++ ) {
			names[i] = classes[i].title();
		}
		Lan.showWindow( new WndOptions( Messages.get( this, "pick_title" ), Messages.get( this, "pick_desc" ), names ) {
			@Override
			protected void onSelect( int index ) {
				Net.pick( classes[index].name() );
			}
		} );
	}

	private void promptForPort() {
		Lan.showWindow( new WndTextInput(
				Messages.get( this, "port_title" ),
				Messages.get( this, "port_desc" ),
				Integer.toString( NetProtocol.DEFAULT_PORT ),
				5,
				false,
				Messages.get( this, "create_ok" ),
				Messages.get( this, "cancel" ) ) {
			@Override
			public void onSelect( boolean positive, String text ) {
				if ( !positive ) return;

				final int port = NetProtocol.parsePort( text );
				if ( port < 0 ) {
					Lan.showWindow( new WndMessage( Messages.get( WndLan.class, "bad_port" ) ) );
					return;
				}
				Lan.withLanPermission( new Callback() {
					@Override
					public void call() {
						if ( !Lan.host( port ) ) {
							Lan.showWindow( new WndMessage( Messages.get( WndLan.class, "port_taken" ) ) );
						}
					}
				} );
			}
		} );
	}

	private void promptForAddress() {
		Lan.showWindow( new WndTextInput(
				Messages.get( this, "address_title" ),
				Messages.get( this, "address_desc" ),
				Lan.lastAddress(),
				60,
				false,
				Messages.get( this, "join_ok" ),
				Messages.get( this, "cancel" ) ) {
			@Override
			public void onSelect( boolean positive, String text ) {
				if ( !positive ) return;

				if ( !Lan.join( text ) ) {
					Lan.showWindow( new WndMessage( Messages.get( WndLan.class, "bad_address" ) ) );
				}
			}
		} );
	}
}
