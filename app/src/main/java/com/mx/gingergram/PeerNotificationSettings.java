package com.mx.gingergram;

/** Per-peer notification overrides kept in SQLite and cached by TelegramService. */
public final class PeerNotificationSettings {
    public static final int VIBRATION_DEFAULT = 0;
    public static final int VIBRATION_OFF = 1;
    public static final int VIBRATION_SHORT = 2;
    public static final int VIBRATION_DOUBLE = 3;
    public static final PeerNotificationSettings DEFAULT =
            new PeerNotificationSettings(false, 0, null, VIBRATION_DEFAULT);

    public final boolean muted;
    public final int muteUntil;
    public final String sound;
    public final int vibration;

    public PeerNotificationSettings(boolean muted, int muteUntil, String sound, int vibration) {
        if (muteUntil < 0) throw new IllegalArgumentException("muteUntil");
        if (sound != null && sound.length() > 2048) throw new IllegalArgumentException("sound");
        if (vibration < VIBRATION_DEFAULT || vibration > VIBRATION_DOUBLE)
            throw new IllegalArgumentException("vibration");
        this.muted = muted;
        this.muteUntil = muteUntil;
        this.sound = sound;
        this.vibration = vibration;
    }

    public boolean isMuted(long unixSeconds) { return muted && muteUntil > unixSeconds; }

    public boolean isDefault() {
        return !muted && muteUntil == 0 && sound == null && vibration == VIBRATION_DEFAULT;
    }

    public PeerNotificationSettings withMute(boolean value, int until) {
        return new PeerNotificationSettings(value, value ? until : 0, sound, vibration);
    }

    public PeerNotificationSettings withSound(String value) {
        return new PeerNotificationSettings(muted, muteUntil, value, vibration);
    }

    public PeerNotificationSettings withVibration(int value) {
        return new PeerNotificationSettings(muted, muteUntil, sound, value);
    }

    @Override public boolean equals(Object value) {
        if (!(value instanceof PeerNotificationSettings)) return false;
        PeerNotificationSettings other = (PeerNotificationSettings) value;
        return muted == other.muted && muteUntil == other.muteUntil
                && vibration == other.vibration
                && (sound == null ? other.sound == null : sound.equals(other.sound));
    }

    @Override public int hashCode() {
        int result = muted ? 1 : 0;
        result = result * 31 + muteUntil;
        result = result * 31 + (sound == null ? 0 : sound.hashCode());
        return result * 31 + vibration;
    }

    public static void main(String[] args) {
        PeerNotificationSettings value = DEFAULT.withMute(true, 10)
                .withSound("").withVibration(VIBRATION_DOUBLE);
        assert value.isMuted(9);
        assert !value.isMuted(10);
        assert !value.isDefault();
        assert value.withMute(false, 0).withSound(null)
                .withVibration(VIBRATION_DEFAULT).isDefault();
    }
}
