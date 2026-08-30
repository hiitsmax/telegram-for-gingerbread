package com.mx.gingergram.mtproto;

/** Compact server update cursor; chat data remains outside the protocol core. */
public final class UpdateState {
    public int pts;
    public int qts;
    public int date;
    public int seq;

    public synchronized void set(int pts, int qts, int date, int seq) {
        this.pts = pts; this.qts = qts; this.date = date; this.seq = seq;
    }

    public synchronized void advancePts(int nextPts, int count, int nextDate) {
        if (count < 0 || nextPts < pts || nextPts - pts < count) return;
        pts = nextPts; date = nextDate;
    }
}
