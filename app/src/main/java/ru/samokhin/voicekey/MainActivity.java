package ru.samokhin.voicekey;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.app.Activity;

public class MainActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (24 * getResources().getDisplayMetrics().density);
        root.setPadding(pad, pad, pad, pad);
        root.setGravity(Gravity.TOP);

        TextView title = new TextView(this);
        title.setText("Голос по кнопке");
        title.setTextSize(24);
        root.addView(title);

        TextView info = new TextView(this);
        info.setTextSize(16);
        info.setPadding(0, pad / 2, 0, pad);
        info.setText("Двойное нажатие «громкость вниз» — начать запись, ещё одно двойное — остановить.\n\n"
                + "Записи сохраняются в папку Download/hermes-inbox.\n\n"
                + "Шаг 1. Разрешите микрофон.\n"
                + "Шаг 2. Включите службу «Голос по кнопке» в специальных возможностях.\n"
                + "Шаг 3. Сверните приложение и проверьте кнопкой громкости.");
        root.addView(info);

        Button perm = new Button(this);
        perm.setText("1. Разрешить микрофон и уведомления");
        perm.setOnClickListener(v -> {
            java.util.ArrayList<String> need = new java.util.ArrayList<>();
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                need.add(Manifest.permission.RECORD_AUDIO);
            }
            if (Build.VERSION.SDK_INT >= 33
                    && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                need.add(Manifest.permission.POST_NOTIFICATIONS);
            }
            if (!need.isEmpty()) {
                requestPermissions(need.toArray(new String[0]), 42);
            }
        });
        root.addView(perm);

        Button acc = new Button(this);
        acc.setText("2. Включить перехват кнопки");
        acc.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            } catch (Exception e) {
                startActivity(new Intent(Settings.ACTION_SETTINGS));
            }
        });
        root.addView(acc);

        Button draw = new Button(this);
        draw.setText("Рисовать");
        draw.setOnClickListener(v -> startActivity(new Intent(this, DrawActivity.class)));
        root.addView(draw);

        Button test = new Button(this);
        test.setText("3. Проверить запись (вкл/выкл)");
        test.setOnClickListener(v -> {
            Intent i = new Intent(this, RecordService.class);
            i.setAction(RecordService.ACTION_TOGGLE);
            startForegroundService(i);
        });
        root.addView(test);

        setContentView(root);
    }
}
