package ru.samokhin.voicekey;

import android.app.Activity;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.net.Uri;
import android.os.Bundle;
import android.provider.MediaStore;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Button;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Холст: рисование пальцем, цвета, ластик, сохранение PNG в папку текущей сессии. */
public class DrawActivity extends Activity {

    private static final int[] COLORS = {
            Color.parseColor("#111111"), // чёрный
            Color.parseColor("#E53935"), // красный
            Color.parseColor("#1E88E5"), // синий
            Color.parseColor("#43A047"), // зелёный
            Color.parseColor("#FDD835")  // жёлтый
    };

    private CanvasView canvasView;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // Холст открывается поверх экрана блокировки из плавающей панели.
        if (android.os.Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
        } else {
            getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                    | android.view.WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
        }

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(8);
        root.setPadding(pad, pad, pad, pad);

        // Верхняя панель: инструменты. «Сохранить» — первой, она нужна чаще всего.
        LinearLayout tools = new LinearLayout(this);
        tools.setOrientation(LinearLayout.HORIZONTAL);
        tools.setPadding(0, 0, 0, dp(4));
        tools.addView(toolButton("Сохранить", v -> saveImage()), toolWeight());
        tools.addView(toolButton("Стереть", v -> canvasView.setEraser(true)), toolWeight());
        tools.addView(toolButton("Очистить", v -> canvasView.clear()), toolWeight());
        root.addView(tools);

        canvasView = new CanvasView(this);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        canvasView.setLayoutParams(cp);
        root.addView(canvasView);

        // Нижняя панель: палитра цветов во всю ширину — удобно попадать пальцем.
        LinearLayout palette = new LinearLayout(this);
        palette.setOrientation(LinearLayout.HORIZONTAL);
        palette.setGravity(Gravity.CENTER_VERTICAL);
        palette.setPadding(0, dp(6), 0, 0);
        for (int c : COLORS) {
            TextView sw = new TextView(this);
            sw.setBackgroundColor(c);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(44), 1f);
            lp.setMargins(dp(3), 0, dp(3), 0);
            sw.setLayoutParams(lp);
            sw.setOnClickListener(v -> canvasView.setColor(c));
            palette.addView(sw);
        }
        root.addView(palette);

        setContentView(root);
    }

    private void saveImage() {
        try {
            Bitmap bmp = canvasView.snapshot();
            if (bmp == null) {
                toast("Нечего сохранять");
                return;
            }
            String name = "sketch_"
                    + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date()) + ".png";
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            bmp.compress(Bitmap.CompressFormat.PNG, 100, bos);
            String rel = SessionStore.current(this);
            SessionStore.writeFile(this, rel, name, "image/png", bos.toByteArray());
            SessionStore.refreshMeta(this);
            toast("Сохранено: " + SessionStore.folder(rel) + name);
        } catch (Exception e) {
            toast("Ошибка сохранения: " + e.getClass().getSimpleName());
        }
    }

    /** Компактная кнопка панели инструментов — три штуки влезают в строку целиком. */
    private Button toolButton(String text, View.OnClickListener listener) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(12);
        b.setPadding(dp(4), 0, dp(4), 0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(dp(34));
        b.setMinimumHeight(dp(34));
        b.setOnClickListener(listener);
        return b;
    }

    private LinearLayout.LayoutParams toolWeight() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(38), 1f);
        lp.setMargins(dp(3), 0, dp(3), 0);
        return lp;
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    /** Холст на битмапе: линии не «затухают», рисунок сохраняется как есть. */
    private class CanvasView extends View {

        private Bitmap bitmap;
        private Canvas bmpCanvas;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private float lastX, lastY;
        private int color = COLORS[0];
        private boolean eraser = false;

        CanvasView(Context context) {
            super(context);
            setBackgroundColor(Color.WHITE);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            applyPaint();
        }

        private void applyPaint() {
            paint.setColor(eraser ? Color.WHITE : color);
            paint.setStrokeWidth(dp(eraser ? 26 : 7));
        }

        void setColor(int c) {
            color = c;
            eraser = false;
            applyPaint();
            postInvalidate();
        }

        void setEraser(boolean on) {
            eraser = on;
            applyPaint();
            postInvalidate();
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            if (w <= 0 || h <= 0) {
                return;
            }
            Bitmap old = bitmap;
            bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            bmpCanvas = new Canvas(bitmap);
            bmpCanvas.drawColor(Color.WHITE);
            if (old != null) {
                bmpCanvas.drawBitmap(old, 0, 0, null);
                old.recycle();
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (bitmap != null) {
                canvas.drawBitmap(bitmap, 0, 0, null);
            }
            canvas.drawPath(path, paint);
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            float x = event.getX();
            float y = event.getY();
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    path.reset();
                    path.moveTo(x, y);
                    lastX = x;
                    lastY = y;
                    invalidate();
                    return true;
                case MotionEvent.ACTION_MOVE:
                    path.quadTo(lastX, lastY, (x + lastX) / 2f, (y + lastY) / 2f);
                    lastX = x;
                    lastY = y;
                    invalidate();
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (bmpCanvas != null) {
                        bmpCanvas.drawPath(path, paint);
                    }
                    path.reset();
                    invalidate();
                    return true;
                default:
                    return super.onTouchEvent(event);
            }
        }

        void clear() {
            if (bmpCanvas != null) {
                bmpCanvas.drawColor(Color.WHITE);
            }
            path.reset();
            invalidate();
        }

        Bitmap snapshot() {
            return bitmap;
        }
    }
}
