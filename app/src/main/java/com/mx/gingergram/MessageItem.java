package com.mx.gingergram;

public final class MessageItem {
    public final int id;
    public final int date;
    public final boolean outgoing;
    public final String text;

    public MessageItem(int id, int date, boolean outgoing, String text) {
        if (id <= 0 || text == null) throw new IllegalArgumentException("message");
        this.id = id;
        this.date = date;
        this.outgoing = outgoing;
        this.text = text;
    }
}
