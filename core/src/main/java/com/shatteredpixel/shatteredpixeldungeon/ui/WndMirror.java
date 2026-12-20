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

package com.shatteredpixel.shatteredpixeldungeon.ui;

import com.shatteredpixel.shatteredpixeldungeon.Chrome;
import com.shatteredpixel.shatteredpixeldungeon.net.LanCodec;
import com.shatteredpixel.shatteredpixeldungeon.net.Net;
import com.shatteredpixel.shatteredpixeldungeon.net.NetProtocol;
import com.shatteredpixel.shatteredpixeldungeon.scenes.PixelScene;
import com.shatteredpixel.shatteredpixeldungeon.sprites.CharSprite;
import com.shatteredpixel.shatteredpixeldungeon.sprites.ItemSprite;
import com.watabou.gltextures.TextureCache;
import com.watabou.noosa.BitmapText;
import com.watabou.noosa.ColorBlock;
import com.watabou.noosa.Gizmo;
import com.watabou.noosa.Group;
import com.watabou.noosa.Image;
import com.watabou.noosa.NinePatch;
import com.watabou.noosa.Visual;
import com.watabou.noosa.ui.Component;
import com.watabou.utils.Reflection;
import com.watabou.utils.RectF;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * A window that the host's game opened for this player's hero, such as a shop, or what someone
 * in the dungeon has to say: put together from what the host says it is made of, piece by
 * piece (see LanWindows). Nothing here knows what the window is about. A press on anything in
 * it only goes to the host, where the real one is waiting for it, and what comes back says
 * what it is like now.
 */
public class WndMirror extends Window {

	private final int id;

	/** What the window says, over the frame every window has. */
	private final Group inside = new Group();

	/** True while the host's game puts it away, so that it isn't told of that again. */
	private boolean closed;

	public WndMirror( JSONObject about ) {
		super( about.optInt( LanCodec.WIDTH, 0 ), about.optInt( LanCodec.HEIGHT, 0 ),
				frame( about.optJSONObject( LanCodec.CHROME ) ) );
		id = about.optInt( LanCodec.WIN, 0 );
		add( inside );
		read( about );
	}

	/** The frame of the window, stretched out of the same corners as at the host. */
	private static NinePatch frame( JSONObject frame ) {
		JSONArray size = frame == null ? null : frame.optJSONArray( LanCodec.FRAME );
		JSONArray margin = frame == null ? null : frame.optJSONArray( LanCodec.MARGIN );
		if ( size == null || margin == null || size.length() < 4 || margin.length() < 4 ) {
			return Chrome.get( Chrome.Type.WINDOW );
		}
		return new NinePatch( frame.optString( LanCodec.TEXTURE, "" ), size.getInt( 0 ), size.getInt( 1 ),
				size.getInt( 2 ) - size.getInt( 0 ), size.getInt( 3 ) - size.getInt( 1 ),
				margin.getInt( 0 ), margin.getInt( 1 ), margin.getInt( 2 ), margin.getInt( 3 ) );
	}

	/** Builds the window over again as it is now, which keeps it where it is on screen. */
	public void read( JSONObject about ) {
		int w = about.optInt( LanCodec.WIDTH, width ), h = about.optInt( LanCodec.HEIGHT, height );
		if ( w != width || h != height ) resize( w, h );

		inside.clear();
		JSONObject tree = about.optJSONObject( LanCodec.TREE );
		fill( inside, tree == null ? null : tree.optJSONArray( LanCodec.KIDS ) );
	}

	/** The host's game put the window away, and so does this go, without telling of it again. */
	public void closed() {
		closed = true;
		hide();
	}

	@Override
	public void hide() {
		boolean open = parent != null;
		super.hide();
		//unless the host's game put it away first, it is told, as the real one there is kept waiting
		if ( open && !closed ) {
			Net.sendGame( LanCodec.msg( LanCodec.ORDER ).put( LanCodec.KIND, LanCodec.CLICK )
					.put( LanCodec.WIN, id ).put( LanCodec.GONE, true ) );
		}
	}

	/** A press on what is in the window: only the host's game knows what it means. */
	private void pressed( int button ) {
		Net.sendGame( LanCodec.msg( LanCodec.ORDER ).put( LanCodec.KIND, LanCodec.CLICK )
				.put( LanCodec.WIN, id ).put( NetProtocol.ID, button ) );
	}

	// **********************
	// *** Putting it together ***
	// **********************

	/** Puts what a window is made of into what holds it, each piece where it was. */
	private void fill( Group into, JSONArray kids ) {
		for ( int i = 0; kids != null && i < kids.length(); i++ ) {
			Gizmo gizmo = piece( kids.optJSONObject( i ) );
			if ( gizmo != null ) into.add( gizmo );
		}
	}

	/** One piece of a window as it was at the host: where it was, what it was like, and what was in it. */
	@SuppressWarnings("unchecked")
	private Gizmo piece( JSONObject piece ) {
		if ( piece == null ) return null;
		try {
			int kind = piece.optInt( LanCodec.KIND, LanCodec.GROUP );
			int x = piece.optInt( LanCodec.X );
			int y = piece.optInt( LanCodec.Y );
			int w = Math.max( 1, piece.optInt( LanCodec.W, 1 ) );
			int h = Math.max( 1, piece.optInt( LanCodec.H, 1 ) );

			switch ( kind ) {
				case LanCodec.BUTTON: {
					final int button = piece.optInt( NetProtocol.ID, 0 );
					Button pressed = new Button() {
						@Override
						protected void onClick() {
							WndMirror.this.pressed( button );
						}
					};
					pressed.setRect( x, y, w, h );
					//what it holds is its own writing and picture, which go over the place a tap lands
					fill( pressed, piece.optJSONArray( LanCodec.KIDS ) );
					return pressed;
				}
				case LanCodec.SCROLLER: {
					JSONObject content = piece.optJSONObject( LanCodec.CONTENT );
					Component held = new Component();
					held.setRect( 0, 0, Math.max( w, content == null ? w : content.optInt( LanCodec.W, w ) ),
							Math.max( h, content == null ? h : content.optInt( LanCodec.H, h ) ) );
					fill( held, content == null ? null : content.optJSONArray( LanCodec.KIDS ) );
					ScrollPane scroll = new ScrollPane( held );
					scroll.setRect( x, y, w, h );
					//and it starts out scrolled to where it was
					JSONArray at = piece.optJSONArray( LanCodec.SCROLL );
					if ( at != null && at.length() > 1 ) scroll.scrollTo( (float) at.optDouble( 0 ), (float) at.optDouble( 1 ) );
					return scroll;
				}
				case LanCodec.WRITING: {
					RenderedTextBlock block = PixelScene.renderTextBlock( piece.optInt( LanCodec.SIZE, 6 ) );
					//how it breaks into lines has to be known before there are any lines to break
					block.multiline = piece.optBoolean( LanCodec.MULTILINE, false );
					int maxWidth = piece.optInt( LanCodec.MAX_WIDTH, Integer.MAX_VALUE );
					if ( maxWidth != Integer.MAX_VALUE ) block.text( piece.optString( LanCodec.TEXT, "" ), maxWidth );
					else block.text( piece.optString( LanCodec.TEXT, "" ) );
					block.align( piece.optInt( LanCodec.ALIGN, RenderedTextBlock.LEFT_ALIGN ) );
					if ( piece.optInt( LanCodec.COLOR, -1 ) != -1 ) block.hardlight( piece.optInt( LanCodec.COLOR ) );
					block.setRect( x, y, w, h );
					return block;
				}
				case LanCodec.LETTERING: {
					BitmapText text = new BitmapText( piece.optString( LanCodec.TEXT, "" ), PixelScene.pixelFont );
					text.x = x;
					text.y = y;
					return shade( text, piece );
				}
				case LanCodec.PICTURE: {
					Image image = picture( piece );
					if ( image == null ) return null;
					image.x = x;
					image.y = y;
					return shade( image, piece );
				}
				case LanCodec.PATCH: {
					JSONArray size = piece.optJSONArray( LanCodec.FRAME ), margin = piece.optJSONArray( LanCodec.MARGIN );
					if ( size == null || margin == null || size.length() < 4 || margin.length() < 4 ) return null;
					NinePatch patch = new NinePatch( piece.optString( LanCodec.TEXTURE, "" ), size.getInt( 0 ), size.getInt( 1 ),
							size.getInt( 2 ) - size.getInt( 0 ), size.getInt( 3 ) - size.getInt( 1 ),
							margin.getInt( 0 ), margin.getInt( 1 ), margin.getInt( 2 ), margin.getInt( 3 ) );
					patch.size( w, h );
					patch.x = x;
					patch.y = y;
					return shade( patch, piece );
				}
				case LanCodec.BLOCK: {
					ColorBlock block = new ColorBlock( w, h, piece.optInt( LanCodec.COLOR, 0 ) );
					block.x = x;
					block.y = y;
					return shade( block, piece );
				}
				case LanCodec.SPRITE: {
					Class<? extends CharSprite> sort = (Class<? extends CharSprite>) Class.forName( piece.optString( LanCodec.CLASS, "" ) );
					CharSprite sprite = Reflection.newInstance( sort );
					if ( sprite == null ) return null;
					sprite.idle();
					sprite.x = x;
					sprite.y = y;
					return shade( sprite, piece );
				}
				default: {
					Group group = new Group();
					fill( group, piece.optJSONArray( LanCodec.KIDS ) );
					return group;
				}
			}
		} catch ( Exception e ) {
			//better a piece missing than no window at all
			return null;
		}
	}

	/** A still picture out of a texture, or a thing as it is drawn in a list. */
	private static Image picture( JSONObject piece ) {
		JSONArray frame = piece.optJSONArray( LanCodec.FRAME );
		if ( frame == null || frame.length() < 4 ) return null;
		Image image = piece.optBoolean( LanCodec.CLASS, false ) ? new ItemSprite() : new Image();
		image.texture( TextureCache.get( piece.optString( LanCodec.TEXTURE, "" ) ) );
		image.frame( new RectF( (float) frame.optDouble( 0 ), (float) frame.optDouble( 1 ),
				(float) frame.optDouble( 2 ), (float) frame.optDouble( 3 ) ) );
		JSONArray flip = piece.optJSONArray( LanCodec.FLIP );
		image.flipHorizontal = flip != null && flip.optBoolean( 0, false );
		image.flipVertical = flip != null && flip.optBoolean( 1, false );
		return image;
	}

	/** Gives a drawn piece the shade, the lightness and the size it has at the host. */
	private static Visual shade( Visual drawn, JSONObject piece ) {
		JSONArray tint = piece.optJSONArray( LanCodec.TINT );
		if ( tint != null && tint.length() >= 8 ) {
			drawn.rm = (float) tint.optDouble( 0 );
			drawn.gm = (float) tint.optDouble( 1 );
			drawn.bm = (float) tint.optDouble( 2 );
			drawn.am = (float) tint.optDouble( 3 );
			drawn.ra = (float) tint.optDouble( 4 );
			drawn.ga = (float) tint.optDouble( 5 );
			drawn.ba = (float) tint.optDouble( 6 );
			drawn.aa = (float) tint.optDouble( 7 );
		}
		JSONArray scale = piece.optJSONArray( LanCodec.SCALE );
		drawn.scale.set( scale == null ? 1 : (float) scale.optDouble( 0 ), scale == null ? 1 : (float) scale.optDouble( 1 ) );
		return drawn;
	}
}
