package ru.samokhin.voicekey;

import android.content.Intent;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/** Плитка в шторке: запуск и остановка записи одним касанием. */
public class RecordTileService extends TileService {

    @Override
    public void onStartListening() {
        super.onStartListening();
        updateTile();
    }

    @Override
    public void onClick() {
        super.onClick();
        Intent i = new Intent(this, RecordService.class);
        i.setAction(RecordService.ACTION_TOGGLE);
        startForegroundService(i);
        updateTile();
    }

    private void updateTile() {
        try {
            Tile tile = getQsTile();
            if (tile == null) {
                return;
            }
            tile.setState(RecordService.recording ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
            tile.setLabel(RecordService.recording ? "Запись идёт" : "Запись");
            tile.updateTile();
        } catch (Exception ignored) {
        }
    }
}
