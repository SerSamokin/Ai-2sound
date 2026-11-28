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

        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);

        for (int c : COLORS) {
            TextView sw = new TextView(this);
            sw.setText("  ");
            sw.setBackgroundColor(c);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(40), dp(40));
            lp.setMargins(dp(3), dp(3), dp(3), dp(3));
            sw.setLayoutParams(lp);
            sw.setOnClickListener(v -> canvasView.setColor(c));
            bar.addView(sw);
        }

        Button eraser = new Button(this);
        eraser.setText("Стереть");
        eraser.setOnClickListener(v -> canvasView.setEraser(true));
        bar.addView(eraser);

        Button clear = new Button(this);
        clear.setText("Очистить");
        clear.setOnClickListener(v -> canvasView.clear());
        bar.addView(clear);

        Button save = new Button(this);
        save.setText("Сохранить");
        save.setOnClickListener(v -> saveImage());
        bar.addView(save);

        scroll.addView(bar);
        root.addView(scroll);

        canvasView = new CanvasView(this);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        canvasView.setLayoutParams(cp);
        root.addView(canvasView);

        setContentView(root);
    }

    private void saveImage() {
        try {
            Bitmap bmp = canvasView.snapshot();
            if (bmp == null) {
                toast("Нечего сохранять");
                return;
            }
            String name = "draw_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date()) + ".png";
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.Downloads.DISPLAY_NAME, name);
            cv.put(MediaStore.Downloads.MIME_TYPE, "image/png");
            cv.put(MediaStore.Downloads.RELATIVE_PATH, SessionStore.current(this));
            Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
            if (uri == null) {
                toast("Не удалось создать файл");
                return;
            }
            OutputStream os = getContentResolver().openOutputStream(uri);
            bmp.compress(Bitmap.CompressFormat.PNG, 100, os);
            if (os != null) {
                os.close();
            }
            SessionStore.refreshMeta(this);
            toast("Сохранено: " + SessionStore.folder(SessionStore.activeName(this)) + name);
        } catch (Exception e) {
            toast("Ошибка сохранения: " + e.getClass().getSimpleName());
        }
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
