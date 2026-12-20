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

import com.shatteredpixel.shatteredpixeldungeon.Dungeon;
import com.shatteredpixel.shatteredpixeldungeon.actors.hero.Hero;
import com.shatteredpixel.shatteredpixeldungeon.effects.ShadowBox;
import com.shatteredpixel.shatteredpixeldungeon.net.LanCodec;
import com.shatteredpixel.shatteredpixeldungeon.net.Net;
import com.shatteredpixel.shatteredpixeldungeon.net.NetProtocol;
import com.shatteredpixel.shatteredpixeldungeon.sprites.CharSprite;
import com.shatteredpixel.shatteredpixeldungeon.sprites.HeroSprite;
import com.shatteredpixel.shatteredpixeldungeon.sprites.ItemSprite;
import com.watabou.gltextures.SmartTexture;
import com.watabou.gltextures.TextureCache;
import com.watabou.input.KeyEvent;
import com.watabou.noosa.BitmapText;
import com.watabou.noosa.Gizmo;
import com.watabou.noosa.Group;
import com.watabou.noosa.Image;
import com.watabou.noosa.NinePatch;
import com.watabou.noosa.PointerArea;
import com.watabou.noosa.Visual;
import com.watabou.noosa.ui.Component;
import com.watabou.utils.RectF;
import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;

/**
 * Windows that the game opens while it is busy with the hero another player plays: a shop,
 * someone in the dungeon with something to say, the edge of a chasm. Whoever plays that hero
 * is the one to see it and deal with it. So each one is kept here, out of sight, and sent to
 * them as what it is made of, piece by piece (see WndMirror). What they pick on it comes
 * back here, to the window the game is really waiting on.
 *
 * This lives among the game's own interface on purpose: that is what lets it press a button
 * the way a tap does, and read what a window is made of.
 *
 * Everything here runs on the render thread with the logic held, as the game does.
 */
public final class LanWindows {

	/** What isn't a piece of a window at all: it is nothing to draw, such as a place a tap lands. */
	private static final int NOTHING = -1;

	/** A window kept for a player: the window, whose it is, and how to press what is in it. */
	private static final class Kept {
		int id;
		int player;
		Hero hero;
		Window window;
		final HashMap<Integer, Button> buttons = new HashMap<>();
	}

	/** Where the kept windows are. They are someone's children as any shown window is, though nothing draws them. */
	private static final Group offstage = new Group();

	private static final HashMap<Integer, Kept> kept = new HashMap<>();
	private static int lastId;

	private LanWindows() {}

	/**
	 * Keeps a window for the player whose hero the game is busy with, instead of showing it
	 * here, and sends it off to be put together on their own screen.
	 */
	public static void open( int player, Hero hero, Window window ) {
		Kept one = new Kept();
		one.id = ++lastId;
		one.player = player;
		one.hero = hero;
		one.window = window;
		kept.put( one.id, one );
		offstage.add( window );
		//nothing here is to answer this machine's keys
		KeyEvent.removeKeyListener( window );
		Net.sendGame( player, describe( one ) );
	}

	/** What a player did on the window kept for them: pressed something in it, or put it away. */
	public static void click( int player, Hero hero, JSONObject msg ) {
		Kept one = kept.get( msg.optInt( LanCodec.WIN, 0 ) );
		//nobody has any say in it but whoever's it is, and nobody who is out of the game
		if ( one == null || one.player != player || !hero.isAlive() ) return;

		if ( msg.optBoolean( LanCodec.GONE, false ) ) {
			one.window.hide();
		} else {
			Button button = one.buttons.get( msg.optInt( NetProtocol.ID, 0 ) );
			if ( button == null ) return;
			//the same as a tap on it
			button.onClick();
		}
		//it may still be open and say something else now, or be gone
		if ( one.window.parent != null ) {
			Net.sendGame( player, describe( one ) );
		} else {
			kept.remove( one.id );
			gone( one );
		}
	}

	/** Goes on with the kept windows as if they were shown, as some of what they do takes time. */
	public static void update() {
		for ( Kept one : new ArrayList<>( kept.values() ) ) one.window.update();
	}

	/** Lets go of whichever kept windows the game closed on its own, or whose hero is out of the game, and tells whose they were. */
	public static void sweep() {
		Iterator<Kept> it = kept.values().iterator();
		while ( it.hasNext() ) {
			Kept one = it.next();
			if ( one.window.parent == null || !one.hero.isAlive() ) {
				it.remove();
				gone( one );
			}
		}
	}

	/** Whoever a window was kept for is out of the game: it is put away as far as the game is concerned. */
	public static void left( int player, Hero hero ) {
		for ( Kept one : new ArrayList<>( kept.values() ) ) {
			if ( one.player != player ) continue;
			kept.remove( one.id );
			if ( hero != null && hero.isAlive() ) {
				Dungeon.asHero( hero, one.window::hide );
			} else {
				one.window.hide();
			}
		}
	}

	/** Every kept window goes, as when the floor changes or the run is over. */
	public static void close() {
		ArrayList<Kept> all = new ArrayList<>( kept.values() );
		kept.clear();
		for ( Kept one : all ) {
			//the game's own way of putting a window away
			one.window.hide();
			gone( one );
		}
	}

	private static void gone( Kept one ) {
		Net.sendGame( one.player, LanCodec.msg( LanCodec.WINDOW ).put( LanCodec.WIN, one.id ).put( LanCodec.GONE, true ) );
	}

	// **********************
	// *** What a window is made of ***
	// **********************

	/** The window as it is now, as what it is made of. */
	private static JSONObject describe( Kept one ) {
		Window window = one.window;
		one.buttons.clear();

		JSONArray inside = new JSONArray();
		for ( int i = 0; i < window.length; i++ ) {
			Gizmo gizmo = window.at( i );
			//the dark around a window and its frame are the same on every screen
			if ( gizmo == null || gizmo == window.chrome || gizmo instanceof PointerArea || gizmo instanceof ShadowBox ) continue;
			JSONObject piece = piece( gizmo, one.buttons );
			if ( piece != null ) inside.put( piece );
		}

		JSONObject about = LanCodec.msg( LanCodec.WINDOW )
				.put( LanCodec.WIN, one.id )
				.put( LanCodec.WIDTH, window.width )
				.put( LanCodec.HEIGHT, window.height )
				.put( LanCodec.TREE, new JSONObject().put( LanCodec.KIDS, inside ) );
		JSONObject frame = piece( window.chrome, one.buttons );
		if ( frame != null ) about.put( LanCodec.CHROME, frame );
		return about;
	}

	/** One piece of a window: where it is on it, what it is like, and what is in it. Nothing if it isn't shown. */
	private static JSONObject piece( Gizmo gizmo, HashMap<Integer, Button> buttons ) {
		if ( gizmo == null ) return null;
		//better a piece missing than no window at all
		try {
			return shown( gizmo, buttons );
		} catch ( RuntimeException e ) {
			return null;
		}
	}

	private static JSONObject shown( Gizmo gizmo, HashMap<Integer, Button> buttons ) {
		if ( !gizmo.visible ) return null;

		int kind = kindOf( gizmo );
		if ( kind == NOTHING ) return null;

		JSONObject piece = new JSONObject().put( LanCodec.KIND, kind );
		if ( gizmo instanceof Component ) {
			Component part = (Component) gizmo;
			at( piece, part.left(), part.top(), part.width(), part.height() );
		} else if ( gizmo instanceof Visual ) {
			Visual drawn = (Visual) gizmo;
			at( piece, drawn.x, drawn.y, drawn.width, drawn.height );
			shade( piece, drawn );
		}

		if ( kind == LanCodec.BUTTON ) {
			Button button = (Button) gizmo;
			int id = buttons.size() + 1;
			buttons.put( id, button );
			piece.put( NetProtocol.ID, id );
		} else if ( kind == LanCodec.WRITING ) {
			RenderedTextBlock block = (RenderedTextBlock) gizmo;
			piece.put( LanCodec.TEXT, block.text() )
					.put( LanCodec.SIZE, block.size() )
					.put( LanCodec.ALIGN, block.alignment() )
					.put( LanCodec.MULTILINE, block.multiline )
					.put( LanCodec.MAX_WIDTH, block.maxWidth() )
					.put( LanCodec.COLOR, block.color() );
		} else if ( kind == LanCodec.LETTERING ) {
			piece.put( LanCodec.TEXT, ( (BitmapText) gizmo ).text() );
		} else if ( kind == LanCodec.SPRITE ) {
			piece.put( LanCodec.CLASS, gizmo.getClass().getName() );
		} else if ( kind == LanCodec.PICTURE || kind == LanCodec.BLOCK ) {
			Image image = (Image) gizmo;
			String texture = texture( image.texture );
			if ( texture == null ) return null;
			if ( solid( texture ) ) {
				//one colour all over, however big it is drawn
				piece.put( LanCodec.KIND, LanCodec.BLOCK ).put( LanCodec.COLOR, Integer.parseInt( texture.substring( 4 ) ) );
			} else if ( kind == LanCodec.BLOCK ) {
				return null;
			} else {
				RectF frame = image.frame();
				piece.put( LanCodec.TEXTURE, texture )
						.put( LanCodec.FRAME, new JSONArray().put( frame.left ).put( frame.top ).put( frame.right ).put( frame.bottom ) )
						.put( LanCodec.FLIP, new JSONArray().put( image.flipHorizontal ).put( image.flipVertical ) );
				//a thing as it is drawn in a list shines the way it does there
				if ( image.getClass() == ItemSprite.class ) piece.put( LanCodec.CLASS, true );
			}
		} else if ( kind == LanCodec.PATCH ) {
			NinePatch patch = (NinePatch) gizmo;
			String texture = texture( patch.texture );
			if ( texture == null ) return null;
			RectF frame = patch.frame();
			piece.put( LanCodec.TEXTURE, texture )
					.put( LanCodec.FRAME, new JSONArray().put( Math.round( frame.left ) ).put( Math.round( frame.top ) )
							.put( Math.round( frame.right ) ).put( Math.round( frame.bottom ) ) )
					.put( LanCodec.MARGIN, new JSONArray().put( patch.marginLeft() ).put( patch.marginTop() )
							.put( patch.marginRight() ).put( patch.marginBottom() ) );
		}

		//what it holds, unless it is drawn from its own text
		if ( gizmo instanceof Group && kind != LanCodec.WRITING ) {
			JSONArray kids = new JSONArray();
			if ( kind == LanCodec.SCROLLER ) {
				ScrollPane pane = (ScrollPane) gizmo;
				Component content = pane.content();
				if ( content != null ) {
					piece.put( LanCodec.CONTENT, piece( content, buttons ) );
					piece.put( LanCodec.SCROLL, new JSONArray().put( content.camera.scroll.x ).put( content.camera.scroll.y ) );
				}
			} else {
				Group group = (Group) gizmo;
				for ( int i = 0; i < group.length; i++ ) {
					JSONObject inside = piece( group.at( i ), buttons );
					if ( inside != null ) kids.put( inside );
				}
			}
			piece.put( LanCodec.KIDS, kids );
		}
		return piece;
	}

	/** What a piece of a window is, as far as putting it together somewhere else goes, or nothing if it isn't drawn. */
	private static int kindOf( Gizmo gizmo ) {
		if ( gizmo instanceof ScrollPane ) return LanCodec.SCROLLER;
		if ( gizmo instanceof Button ) return LanCodec.BUTTON;
		if ( gizmo instanceof RenderedTextBlock ) return LanCodec.WRITING;
		if ( gizmo instanceof BitmapText ) return LanCodec.LETTERING;
		if ( gizmo instanceof NinePatch ) return LanCodec.PATCH;
		//someone the player plays isn't drawn from a picture of them standing still
		if ( gizmo instanceof CharSprite && !( gizmo instanceof HeroSprite ) ) return LanCodec.SPRITE;
		if ( gizmo instanceof Image ) return LanCodec.PICTURE;
		//anything else is only what it holds, if it holds anything
		return gizmo instanceof Group ? LanCodec.GROUP : NOTHING;
	}

	/** The name a texture goes by everywhere the game runs, if it has one. */
	private static String texture( SmartTexture texture ) {
		if ( texture == null ) return null;
		Object key = TextureCache.key( texture );
		return key instanceof String ? (String) key : null;
	}

	/** Whether that is the name of a texture that is one colour all over. */
	private static boolean solid( String texture ) {
		return texture.startsWith( "1x1:" );
	}

	/** Where a piece is on its window, in whole pixels. */
	private static void at( JSONObject piece, float x, float y, float width, float height ) {
		piece.put( LanCodec.X, Math.round( x ) ).put( LanCodec.Y, Math.round( y ) )
				.put( LanCodec.W, Math.round( width ) ).put( LanCodec.H, Math.round( height ) );
	}

	/** How a drawn piece is shaded and lit, and how big it is drawn: the game draws from just these. */
	private static void shade( JSONObject piece, Visual drawn ) {
		piece.put( LanCodec.TINT, new JSONArray()
				.put( drawn.rm ).put( drawn.gm ).put( drawn.bm ).put( drawn.am )
				.put( drawn.ra ).put( drawn.ga ).put( drawn.ba ).put( drawn.aa ) );
		if ( drawn.scale.x != 1 || drawn.scale.y != 1 ) {
			piece.put( LanCodec.SCALE, new JSONArray().put( drawn.scale.x ).put( drawn.scale.y ) );
		}
	}
}
