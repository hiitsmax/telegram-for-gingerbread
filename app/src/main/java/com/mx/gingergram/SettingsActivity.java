package com.mx.gingergram;

import android.os.Bundle;
import android.preference.PreferenceActivity;

public final class SettingsActivity extends PreferenceActivity {
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        setTitle(R.string.title_settings);
        addPreferencesFromResource(R.xml.preferences);
    }
}
