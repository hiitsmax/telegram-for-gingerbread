package com.mx.gingergram;

public final class DialogSummary {
    public final long peerKey;
    public final String title;
    public final String preview;
    public final long avatarKey;
    public final byte[] strippedThumb;
    public final long peerAccessHash;
    public final int photoDcId;
    public final int muteUntil;

    public DialogSummary(long peerKey, String title, String preview, long avatarKey,
                         byte[] strippedThumb, long peerAccessHash, int photoDcId,
                         int muteUntil) {
        this.peerKey = peerKey;
        this.title = title;
        this.preview = preview;
        this.avatarKey = avatarKey;
        this.strippedThumb = strippedThumb;
        this.peerAccessHash = peerAccessHash;
        this.photoDcId = photoDcId;
        this.muteUntil = muteUntil;
    }
}
