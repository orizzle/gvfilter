package dev.gvfilter;

import android.content.Context;
import android.content.SharedPreferences;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/** Quick Settings tile toggling the filter without opening the app. */
public class FilterTile extends TileService {

    @Override
    public void onStartListening() {
        super.onStartListening();
        render();
    }

    @Override
    public void onClick() {
        super.onClick();
        SharedPreferences prefs = openPrefs();
        if (prefs == null) return;
        boolean next = !prefs.getBoolean(Prefs.ENABLED, Prefs.ENABLED_DEFAULT);
        // commit(), not apply(): the tile's process can be torn down immediately after onClick,
        // and a lost write would leave the tile showing a state the filter is not in.
        prefs.edit().putBoolean(Prefs.ENABLED, next).commit();
        render();
    }

    private void render() {
        Tile tile = getQsTile();
        if (tile == null) return;

        SharedPreferences prefs = openPrefs();
        boolean enabled = prefs != null && prefs.getBoolean(Prefs.ENABLED, Prefs.ENABLED_DEFAULT);

        tile.setState(enabled ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        tile.setLabel(enabled ? "Contacts only" : "All calls");
        tile.updateTile();
    }

    @SuppressWarnings("deprecation")
    private SharedPreferences openPrefs() {
        try {
            return getSharedPreferences(Prefs.FILE, Context.MODE_WORLD_READABLE);
        } catch (Throwable t) {
            return null;
        }
    }
}
