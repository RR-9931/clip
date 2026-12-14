package com.weihang.feitie;

import android.app.PendingIntent;
import android.content.Intent;
import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/** 快捷开关：按下去开 SendActivity 做事 */
public abstract class TileBase extends TileService {

    protected abstract String action();
    protected abstract int requestCode();

    @Override public void onStartListening() {
        Tile t = getQsTile();
        if (t != null) { t.setState(Tile.STATE_INACTIVE); t.updateTile(); }
    }

    @SuppressWarnings("deprecation")
    @Override public void onClick() {
        Intent i = new Intent(this, SendActivity.class)
                .setAction(action())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (Build.VERSION.SDK_INT >= 34) {
            PendingIntent p = PendingIntent.getActivity(this, requestCode(), i,
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            startActivityAndCollapse(p);
        } else {
            startActivityAndCollapse(i);
        }
    }
}
