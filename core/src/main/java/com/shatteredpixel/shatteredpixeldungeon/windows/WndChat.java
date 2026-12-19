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

import com.shatteredpixel.shatteredpixeldungeon.messages.Messages;
import com.shatteredpixel.shatteredpixeldungeon.net.Lan;
import com.shatteredpixel.shatteredpixeldungeon.net.Net;
import com.shatteredpixel.shatteredpixeldungeon.net.NetProtocol;
import com.shatteredpixel.shatteredpixeldungeon.scenes.PixelScene;
import com.shatteredpixel.shatteredpixeldungeon.ui.Icons;
import com.shatteredpixel.shatteredpixeldungeon.ui.RedButton;
import com.shatteredpixel.shatteredpixeldungeon.ui.RenderedTextBlock;
import com.shatteredpixel.shatteredpixeldungeon.ui.Window;

import java.util.ArrayList;

/**
 * The LAN room's chat. It shows the messages that were received so far, and lets this
 * player send one. New messages show up in the game log as they arrive.
 */
public class WndChat extends Window {

	private static final int WIDTH		= 135;
	private static final int BTN_HEIGHT	= 16;
	private static final int MARGIN		= 2;

	//only the most recent messages, any more would push the window off the screen
	private static final int MAX_LINES	= 6;

	public WndChat() {
		super();

		String titleText = Messages.get( this, "title" );
		RenderedTextBlock title = PixelScene.renderTextBlock( titleText, 9 );
		title.hardlight( TITLE_COLOR );
		title.setPos( (WIDTH - title.width()) / 2, 0 );
		add( title );

		ArrayList<String> lines = Lan.chat();
		StringBuilder text = new StringBuilder();
		for ( int i = Math.max( 0, lines.size() - MAX_LINES ); i < lines.size(); i++ ) {
			if ( text.length() > 0 ) text.append( '\n' );
			text.append( lines.get( i ) );
		}
		if ( lines.isEmpty() ) text.append( Messages.get( this, "empty" ) );

		RenderedTextBlock log = PixelScene.renderTextBlock( text.toString(), 6 );
		log.maxWidth( WIDTH - MARGIN * 2 );
		log.setPos( MARGIN, title.bottom() + MARGIN );
		add( log );

		RedButton btnSend = new RedButton( Messages.get( this, "send" ) ) {
			@Override
			protected void onClick() {
				hide();
				Lan.showWindow( new WndTextInput(
						Messages.get( WndChat.class, "message_title" ),
						null,
						"",
						NetProtocol.MAX_CHAT,
						false,
						Messages.get( WndChat.class, "send" ),
						Messages.get( WndChat.class, "cancel" ) ) {
					@Override
					public void onSelect( boolean positive, String text ) {
						if ( positive ) Net.sendChat( text );
					}
				} );
			}
		};
		btnSend.icon( Icons.get( Icons.ENTER ) );
		btnSend.setRect( 0, log.bottom() + MARGIN, WIDTH, BTN_HEIGHT );
		add( btnSend );

		resize( WIDTH, (int) (btnSend.bottom() + MARGIN) );
	}
}
