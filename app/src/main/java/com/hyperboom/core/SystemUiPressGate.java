package com.hyperboom.core;

/** Main-thread gesture state for the asynchronous system-panel preflight. */
public final class SystemUiPressGate {
    public static final class Point {
        public final float x, y;
        Point(float x, float y) { this.x = x; this.y = y; }
    }
    public static final class Release {
        public final float x, y, startX, startY;
        Release(float x, float y, float startX, float startY) {
            this.x = x; this.y = y; this.startX = startX; this.startY = startY;
        }
    }
    public static final class Replay {
        public final Point drag;
        public final Release release;
        Replay(Point drag, Release release) { this.drag = drag; this.release = release; }
    }
    private volatile long generation;
    private boolean waiting;
    private volatile boolean rejected;
    private Point drag;
    private Release release;

    public long generation() { return generation; }
    public boolean isRejected() { return rejected; }
    public long reset() {
        generation++;
        waiting = false;
        rejected = false;
        drag = null;
        release = null;
        return generation;
    }
    public long begin() {
        if (waiting || rejected) return -1;
        waiting = true;
        return generation;
    }
    public Replay accept(long token) {
        if (token != generation || rejected || !waiting) return null;
        waiting = false;
        Replay replay = new Replay(drag, release);
        drag = null;
        release = null;
        return replay;
    }
    public boolean reject(long token) {
        if (token != generation) return false;
        rejected = true;
        waiting = false;
        drag = null;
        release = null;
        return true;
    }
    public boolean deferDrag(float x, float y) {
        if (!waiting) return false;
        drag = new Point(x, y);
        return true;
    }
    public boolean deferRelease(float x, float y, float startX, float startY) {
        if (!waiting) return false;
        release = new Release(x, y, startX, startY);
        return true;
    }
}
