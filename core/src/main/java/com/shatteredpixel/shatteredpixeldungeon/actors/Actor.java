/*
 * Pixel Dungeon
 * Copyright (C) 2012-2015 Oleg Dolya
 *
 * Shattered Pixel Dungeon
 * Copyright (C) 2014-2026 Evan Debenham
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

import com.shatteredpixel.shatteredpixeldungeon.Dungeon;
import com.shatteredpixel.shatteredpixeldungeon.ShatteredPixelDungeon;
import com.shatteredpixel.shatteredpixeldungeon.Statistics;
import com.shatteredpixel.shatteredpixeldungeon.actors.blobs.Blob;
import com.shatteredpixel.shatteredpixeldungeon.actors.buffs.Buff;
import com.shatteredpixel.shatteredpixeldungeon.actors.hero.Hero;
import com.shatteredpixel.shatteredpixeldungeon.actors.hero.Party;
import com.shatteredpixel.shatteredpixeldungeon.actors.mobs.Mob;
import com.shatteredpixel.shatteredpixeldungeon.effects.TargetedCell;
import com.watabou.noosa.Game;
import com.watabou.utils.Bundlable;
import com.watabou.utils.Bundle;
import com.watabou.utils.SparseArray;

import java.util.HashSet;

public abstract class Actor implements Bundlable {
	
	public static final float TICK	= 1f;

	private float time;

	private int id = 0;

	//default priority values for general actor categories
	//note that some specific actors pick more specific values
	//e.g. a buff acting before all normal buffs might have priority BUFF_PRIO + 1
	protected static final int VFX_PRIO    = 100;   //visual effects take priority
	protected static final int HERO_PRIO   = 0;     //positive is before hero, negative after
	protected static final int BLOB_PRIO   = -10;   //blobs act after hero, before mobs
	protected static final int MOB_PRIO    = -20;   //mobs act between buffs and blobs
	protected static final int BUFF_PRIO   = -30;   //buffs act last in a turn
	private static final int   DEFAULT     = -100;  //if no priority is given, act after all else

	//used to determine what order actors act in if their time is equal. Higher values act earlier.
	protected int actPriority = DEFAULT;

	public int actPriority(){
		return actPriority;
	}

	protected abstract boolean act();

	//Always spends exactly the specified amount of time, regardless of time-influencing factors
	protected void spendConstant( float time ){
		this.time += time;
		//if time is very close to a whole number, round to a whole number to fix errors
		float ex = Math.abs(this.time % 1f);
		if (ex < .001f){
			this.time = Math.round(this.time);
		}
	}

	//sends time, but the amount can be influenced
	protected void spend( float time ) {
		spendConstant( time );
	}

	public void spendToWhole(){
		time = (float)Math.ceil(time);
	}
	
	protected void postpone( float time ) {
		if (this.time < now + time) {
			this.time = now + time;
			//if time is very close to a whole number, round to a whole number to fix errors
			float ex = Math.abs(this.time % 1f);
			if (ex < .001f){
				this.time = Math.round(this.time);
			}
		}
	}
	
	public float cooldown() {
		return time - now;
	}

	public void clearTime() {
		spendConstant(-Actor.now());
		if (this instanceof Char){
			for (Buff b : ((Char) this).buffs()){
				b.spendConstant(-Actor.now());
			}
		}
	}

	public void timeToNow() {
		time = now;
	}

	//used so that a hero who stood waiting for their player acts from the present on, not from when they stopped
	public void catchUp( float present ){
		if (time < present) time = present;
	}

	//used when now is being cleared as a part of static fixTime()
	public void fixTime(float decrement){
		time -= decrement;
	}

	//set when a turn ended without asking for the next one, so that the world leaves the actor
	//alone until it asks, see next(). Written by the actor thread as a turn ends, read by the
	//render thread when a hero asks to go on, so it must be seen by both straight away.
	volatile boolean waiting;

	/** Whether this actor has ended its turn without asking for the next one. */
	public boolean isWaiting() {
		return waiting;
	}

	/**
	 * Whether this is a hero whose turn has ended on something that hasn't let them go on yet,
	 * such as an animation. Nothing else would ever do that for them, so if it never comes the
	 * world stands on them for good, see StallWatch.
	 */
	public boolean isHeldUp() {
		return this instanceof Hero && ((Hero) this).isAlive() && waiting && !Party.isIdle( this );
	}
	
	protected void diactivate() {
		time = Float.MAX_VALUE;
	}
	
	protected void onAdd() {}
	
	protected void onRemove() {}

	private static final String TIME    = "time";
	private static final String ID      = "id";

	@Override
	public void storeInBundle( Bundle bundle ) {
		bundle.put( TIME, time );
		bundle.put( ID, id );
	}

	@Override
	public void restoreFromBundle( Bundle bundle ) {
		time = bundle.getFloat( TIME );
		int incomingID = bundle.getInt( ID );
		if (Actor.findById(incomingID) == null){
			id = incomingID;
		} else {
			id = nextID++;
		}
	}

	public int id() {
		if (id > 0) {
			return id;
		} else {
			return (id = nextID++);
		}
	}

	// **********************
	// *** Static members ***
	// **********************
	
	private static HashSet<Actor> all = new HashSet<>();
	private static HashSet<Char> chars = new HashSet<>();
	private static volatile Actor current;

	private static SparseArray<Actor> ids = new SparseArray<>();
	private static int nextID = 1;

	private static float now = 0;
	
	/** Puts the world's clock where the host of a LAN room has it, for whoever only shows that game. */
	public static void setTime( float time ) {
		now = time;
	}

	public static float now(){
		return now;
	}
	
	public static synchronized void clear() {
		
		now = 0;

		all.clear();
		chars.clear();

		ids.clear();
	}

	public static synchronized void fixTime() {
		
		if (all.isEmpty()) return;
		
		float min = Float.MAX_VALUE;
		for (Actor a : all) {
			if (a.time < min) {
				min = a.time;
			}
		}

		//Only pull everything back by whole numbers
		//So that turns always align with a whole number
		min = (int)min;
		for (Actor a : all) {
			a.fixTime(min);
		}
		TargetedCell.fixTime(min);

		if (Dungeon.hero != null && all.contains( Dungeon.hero )) {
			Statistics.duration += min;
		}
		now -= min;
	}
	
	public static void init() {

		for (Hero hero : Party.heroes()) {
			//the player's own hero stays in the run, dead or not, anyone else only while alive
			if (hero == Party.local() || hero.isAlive()) {
				//whatever they were waiting on is gone with the old level
				((Actor) hero).waiting = false;
				add( hero );
			}
		}

		for (Mob mob : Dungeon.level.mobs) {
			add( mob );
		}

		//mobs need to remember their targets after every actor is added
		for (Mob mob : Dungeon.level.mobs) {
			mob.restoreEnemy();
		}
		
		for (Blob blob : Dungeon.level.blobs.values()) {
			add( blob );
		}
		
		current = null;
	}

	private static final String NEXTID = "nextid";

	public static void storeNextID( Bundle bundle){
		bundle.put( NEXTID, nextID );
	}

	public static void restoreNextID( Bundle bundle){
		nextID = bundle.getInt( NEXTID );
	}

	public static void resetNextID(){
		nextID = 1;
	}

	/*protected*/public void next() {
		waiting = false;
		if (current == this) {
			current = null;
		}
	}

	/**
	 * Asks for the next turn as next() does, and also gets the world going again when it was
	 * standing on someone else who has nothing to do about it. For heroes, whose orders come in
	 * from outside the actor thread: a tap for the player's own, a decision for a companion.
	 */
	protected void claimTurn() {
		waiting = false;
		if (current == this || current != null && (current.waiting || Party.isIdle( current ))) {
			current = null;
		}
	}

	//used to cancel a prior next call to ensure that acting does not progress while something is happening
	//(which we'll then call next() again at the end of)
	//Currently this is only used to solve a weird interaction between fury and time freeze
	//because fury spends time at the start of the hit chain instead of at the end.
	public void cancelNext(){
		if (current == null){
			current = this;
		}
	}

	public static boolean processing(){
		return current != null;
	}

	public static int curActorPriority() {
		return current != null ? current.actPriority() : HERO_PRIO;
	}
	
	public static boolean keepActorThreadAlive = true;

	//how long, in milliseconds, a turn waits for its character's sprite to arrive somewhere
	private static final long MOTION_LIMIT = 5000;

	public static void process() {
		
		boolean doNext;
		boolean interrupted = false;

		do {
			
			current = null;
			if (!interrupted && !Game.switchingScene()) {
				float earliest = Float.MAX_VALUE;

				//heroes with nothing to do step aside, but only while another one still has something to do
				boolean heroesIdle = Party.allIdle();

				synchronized (Actor.class) {
					for (Actor actor : all) {

						//someone who stopped in the middle of something waits to be told to go on,
						//and anyone with nothing to do steps aside while another hero still has something to do
						if (actor.waiting && !Party.isIdle( actor )) continue;
						if (!heroesIdle && Party.isIdle( actor )) continue;

						//some actors will always go before others if time is equal.
						if (actor.time < earliest ||
								actor.time == earliest && (current == null || actor.actPriority() > current.actPriority())) {
							earliest = actor.time;
							current = actor;
						}

					}
				}
			}

			Actor acting = current;

			if  (acting != null) {

				now = acting.time;

				//a hero that stood waiting for its player acts from now on, never in the past
				Party.catchUpIdle( now );

				if (acting instanceof Char && ((Char) acting).sprite != null) {
					// If it's character's turn to act, but its sprite
					// is moving, wait till the movement is over
					try {
						synchronized (((Char)acting).sprite) {
							//a move takes a fraction of a second, so it is never waited on for longer
							//than a few: one that has gone missing mustn't hold the whole world up
							long until = System.currentTimeMillis() + MOTION_LIMIT;
							while (((Char) acting).sprite.isMoving && System.currentTimeMillis() < until) {
								//never 0, as that would be a wait without end
								((Char) acting).sprite.wait( Math.max( 1, until - System.currentTimeMillis() ) );
							}
							if (((Char) acting).sprite.isMoving) {
								((Char) acting).sprite.isMoving = false;
								ShatteredPixelDungeon.reportException(
										new Exception("a sprite's movement never ended: " + acting) );
							}
						}
					} catch (InterruptedException e) {
						interrupted = true;
					}
				}
				
				interrupted = interrupted || Thread.interrupted();
				
				if (interrupted){
					doNext = false;
					current = null;
				} else {
					doNext = act( acting );
					if (doNext && !Party.anyAlive()) {
						doNext = false;
						current = null;
					}
				}
			} else {
				doNext = false;
			}

			if (!doNext){

				//whoever stopped without asking for their next turn is left alone until they do
				if (acting != null && current == acting) {
					acting.waiting = true;
				}

				//the world stands still only once no hero has anything queued anymore: one who has
				//only just gone idle mustn't stop it while another is still in the middle of a move
				if (current == null || !Party.anyBusy()) {
					synchronized (Thread.currentThread()) {

						interrupted = interrupted || Thread.interrupted();

						if (interrupted){
							current = null;
							interrupted = false;
						}

						//signals to the gamescene that actor processing is finished for now
						Thread.currentThread().notify();

						try {
							Thread.currentThread().wait();
						} catch (InterruptedException e) {
							interrupted = true;
						}
					}
				}
			}

		} while (keepActorThreadAlive);
	}

	/**
	 * Runs one actor's turn. Nothing else may change the game while it runs, and the hero the turn
	 * belongs to is "the hero" for its duration, so that the game's hero-centric code looks at them.
	 */
	private static boolean act( Actor acting ) {
		Hero hero = acting instanceof Hero ? (Hero) acting
				: acting instanceof Buff && ((Buff) acting).target instanceof Hero ? (Hero) ((Buff) acting).target
				: null;

		LogicLock.hold();
		try {
			if ( hero == null ) return acting.act();
			return Dungeon.asHeroResult( hero, acting::act );
		} finally {
			LogicLock.release();
		}
	}
	
	public static void add( Actor actor ) {
		add( actor, now );
	}
	
	public static void addDelayed( Actor actor, float delay ) {
		add( actor, now + Math.max(delay, 0) );
	}
	
	private static synchronized void add( Actor actor, float time ) {
		
		if (all.contains( actor )) {
			return;
		}

		ids.put( actor.id(),  actor );

		all.add( actor );
		actor.time += time;
		actor.onAdd();
		
		if (actor instanceof Char) {
			Char ch = (Char)actor;
			chars.add( ch );
			for (Buff buff : ch.buffs()) {
				add(buff);
			}
		}
	}
	
	public static synchronized void remove( Actor actor ) {
		
		if (actor != null) {
			all.remove( actor );
			chars.remove( actor );
			actor.onRemove();

			if (actor.id > 0) {
				ids.remove( actor.id );
			}
		}
	}

	//'freezes' a character in time for a specified amount of time
	//USE CAREFULLY! Manipulating time like this is useful for some gameplay effects but is tricky
	public static void delayChar( Char ch, float time ){
		ch.spendConstant(time);
		for (Buff b : ch.buffs()){
			b.spendConstant(time);
		}
	}
	
	public static synchronized Char findChar( int pos ) {
		for (Char ch : chars){
			if (ch.pos == pos)
				return ch;
		}
		return null;
	}

	public static synchronized Actor findById( int id ) {
		return ids.get( id );
	}

	public static synchronized HashSet<Actor> all() {
		return new HashSet<>(all);
	}

	public static synchronized HashSet<Char> chars() { return new HashSet<>(chars); }
}
