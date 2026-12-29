package com.anitime.clockmodule;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LightingColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Display;
import android.view.View;

import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.WeakHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.IXposedHookZygoteInit;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/** Entry point and shared renderer for the clock picker and SystemUI. */
public final class HookEntry implements IXposedHookZygoteInit, IXposedHookLoadPackage {
    static final String CLOCK_ID = "ANITIME";
    static final String MODULE = "com.anitime.clockmodule";
    public static volatile String MODULE_APK_PATH = "";
    private static final String SYSTEM_UI = "com.android.systemui";

    @Override public void initZygote(StartupParam param) {
        if (param != null && param.modulePath != null) MODULE_APK_PATH = param.modulePath;
    }

    @Override public void handleLoadPackage(XC_LoadPackage.LoadPackageParam param) {
        if (param == null) return;
        boolean picker = "com.android.wallpaper".equals(param.packageName)
                || "com.google.android.apps.wallpaper".equals(param.packageName);
        if (!picker && !(SYSTEM_UI.equals(param.packageName) && SYSTEM_UI.equals(param.processName))) {
            return;
        }
        try {
            SettingsIntegration.hook(param.classLoader, picker);
        } catch (Throwable failure) {
            log("Leaving original clocks in " + param.packageName + ": " + failure);
        }
    }

    static void log(String message) {
        XposedBridge.log("AniTimeHook: " + message);
    }

    private static final List<WeakReference<Face>> faces = new CopyOnWriteArrayList<>();

    static void track(Face face) {
        faces.add(new WeakReference<>(face));
    }

    /** Propagate the current seedColor to every live face, AoD face and picker card. */
    static void applySeedColor(Integer seed) {
        for (WeakReference<Face> ref : faces) {
            Face face = ref.get();
            if (face != null) face.setColor(seed);
        }
    }

    // Decode the module's PNGs once per process, never inside onDraw or in the zygote.
    private static final String PATH = "assets/anitime/";
    private static final Pattern INDEX = Pattern.compile("[0-9]+");
    private static final Pattern DELAY = Pattern.compile("_(\\d+)\\.png$");
    private static volatile Sprites sprites;
    private static boolean loading;
    private static long retryAt;
    private static final WeakHashMap<Object, Boolean> waiting = new WeakHashMap<>();

    private static synchronized void requestSprites(Object target, Context context) {
        if (sprites != null || SystemClock.uptimeMillis() < retryAt) return;
        waiting.put(target, Boolean.TRUE);
        if (loading) return;
        loading = true;
        final Context app = context == null ? null : context.getApplicationContext();
        Thread worker = new Thread(() -> {
            Sprites decoded = null;
            try {
                try {
                    decoded = Sprites.load(MODULE_APK_PATH);
                } catch (IOException first) {
                    if (app == null) throw first;
                    String apk = app.getPackageManager().getApplicationInfo(MODULE, 0).sourceDir;
                    if (apk.equals(MODULE_APK_PATH)) throw first;
                    decoded = Sprites.load(apk);
                }
            } catch (Throwable failure) {
                log("Cannot read module sprites, retaining system digits: " + failure);
            }
            final Sprites result = decoded;
            new Handler(Looper.getMainLooper()).post(() -> {
                List<Object> views;
                synchronized (HookEntry.class) {
                    sprites = result;
                    loading = false;
                    if (result == null) retryAt = SystemClock.uptimeMillis() + 30000;
                    views = new ArrayList<>(waiting.keySet());
                    waiting.clear();
                }
                if (result == null) return;
                for (Object view : views) {
                    if (view instanceof View) ((View) view).invalidate();
                    if (view instanceof Drawable) ((Drawable) view).invalidateSelf();
                }
            });
        }, "AniTime-sprites");
        worker.setPriority(Thread.NORM_PRIORITY - 1);
        worker.start();
    }

    static int frameIndex(String path) {
        Matcher match = INDEX.matcher(path.substring(path.lastIndexOf('/') + 1));
        if (match.find()) {
            try { return Integer.parseInt(match.group()); } catch (NumberFormatException ignored) {}
        }
        return 0;
    }

    static int durationMs(String path) {
        Matcher match = DELAY.matcher(path);
        if (match.find()) {
            try { return Math.max(20, Integer.parseInt(match.group(1))); }
            catch (NumberFormatException ignored) {}
        }
        return 200;
    }

    private static final class Frame {
        final Bitmap image;
        final long end;
        Frame(Bitmap bmp, long endMs) { image = bmp; end = endMs; }
    }

    static final class Sprites {
        // The signs don't move within a digit's animation. Their vertical bounds in
        // the original 90 x 200 sprite sheets exclude white hair, clothing and eyes.
        private static final int[] TOP = {52, 64, 64, 80, 60, 104, 114, 140, 148, 142};
        private static final int[] END = {102, 116, 116, 130, 112, 156, 166, 196, 198, 194};
        final Frame[][] digits = new Frame[10][];
        final Bitmap[] signs = new Bitmap[10];
        Bitmap colon;
        Bitmap dots;
        float aspect;

        static Sprites load(String path) throws IOException {
            Sprites result = new Sprites();
            try (ZipFile zip = new ZipFile(path)) {
                List<List<String>> files = new ArrayList<>();
                for (int i = 0; i < 10; i++) files.add(new ArrayList<>());
                Enumeration<? extends ZipEntry> entries = zip.entries();
                while (entries.hasMoreElements()) {
                    String name = entries.nextElement().getName();
                    if (!name.startsWith(PATH) || !name.endsWith(".png")) continue;
                    String file = name.substring(PATH.length());
                    if ("colon.png".equals(file)) {
                        result.colon = decode(zip, name);
                        result.dots = whiteMask(result.colon, 0, 200);
                    } else if (file.indexOf('/') == 1) {
                        int d = file.charAt(0) - '0';
                        if (d >= 0 && d < 10) files.get(d).add(name);
                    }
                }
                for (int d = 0; d < 10; d++) {
                    List<String> names = files.get(d);
                    if (names.isEmpty()) throw new IOException("Missing digit " + d);
                    Collections.sort(names, (a, b) -> {
                        int cmp = Integer.compare(frameIndex(a), frameIndex(b));
                        return cmp == 0 ? a.compareTo(b) : cmp;
                    });
                    Frame[] frames = new Frame[names.size()];
                    long end = 0;
                    for (int i = 0; i < frames.length; i++) {
                        String file = names.get(i);
                        end += durationMs(file);
                        frames[i] = new Frame(decode(zip, file), end);
                    }
                    result.digits[d] = frames;
                    result.signs[d] = whiteMask(frames[0].image, TOP[d], END[d]);
                }
            }
            Bitmap zero = result.digits[0][0].image;
            result.aspect = zero.getWidth() / (float) zero.getHeight();
            return result;
        }

        private static Bitmap whiteMask(Bitmap source, int top, int end) {
            int width = source.getWidth(), height = source.getHeight();
            int[] pixels = new int[width * height];
            source.getPixels(pixels, 0, width, 0, 0, width, height);
            int start = top * height / 200 * width;
            int limit = end * height / 200 * width;
            for (int i = 0; i < pixels.length; i++) {
                int c = pixels[i];
                pixels[i] = i >= start && i < limit && Color.red(c) > 240
                        && Color.green(c) > 240 && Color.blue(c) > 240 ? c & 0xff000000 : 0;
            }
            return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888).extractAlpha();
        }

        private static Bitmap decode(ZipFile zip, String path) throws IOException {
            try (InputStream stream = zip.getInputStream(zip.getEntry(path))) {
                Bitmap bitmap = BitmapFactory.decodeStream(stream);
                if (bitmap == null) throw new IOException("Invalid sprite " + path);
                return bitmap;
            }
        }
    }

    /** A face belongs to one native clock view. No new windows, time broadcasts or global draw hooks. */
    static final class Face {
        final boolean small;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final RectF box = new RectF();
        private final int[] digits = new int[4];
        private long minute = -1;
        private long delay;
        private long nextFrame;
        Runnable onColorChanged;

        Face(boolean small) { this.small = small; }

        void setColor(Integer seed) {
            // Multiplicative tint keeps the original dark outlines, shading and alpha
            // intact while shifting the light sprite areas to the selected seedColor.
            paint.setColorFilter(seed == null ? null
                    : new LightingColorFilter(seed | 0xff000000, 0));
            if (onColorChanged != null) onColorChanged.run();
        }

        boolean ready(View view) {
            if (sprites == null) {
                requestSprites(view, view.getContext());
                return false;
            }
            return view.getWidth() > 0 && view.getHeight() > 0;
        }

        void draw(View view, Canvas canvas) {
            int width = view.getWidth(), height = view.getHeight();
            long wall = System.currentTimeMillis();
            long localMinute = (wall + java.util.TimeZone.getDefault().getOffset(wall)) / 60000L;
            if (minute != localMinute) {
                minute = localMinute;
                int hour = (int) (localMinute / 60 % 24);
                int min = (int) (localMinute % 60);
                digits[0] = hour / 10;
                digits[1] = hour % 10;
                digits[2] = min / 10;
                digits[3] = min % 10;
            }
            long now = SystemClock.uptimeMillis();
            render(canvas, sprites, width, height, now);
            Display display = view.getDisplay();
            if (delay != Long.MAX_VALUE && (display == null || display.getState() == Display.STATE_ON)
                    && view.isShown() && (nextFrame <= now || nextFrame > now + delay)) {
                nextFrame = now + delay;
                view.postInvalidateDelayed(delay);
            }
        }

        void render(Canvas canvas, Sprites data, float width, float height, long elapsed) {
            delay = Long.MAX_VALUE;
            float ratio = data.aspect;
            float h = small ? Math.min(height * .96f, width / (4.52f * ratio))
                    : Math.min(height / 2.12f, width / (2.08f * ratio));
            float w = h * ratio;
            float colonWidth = .52f * w;
            float left = small ? 0f : (width - 2.08f * w) / 2f;
            float top = (height - (small ? h : h * 2.04f)) / 2f;
            for (int i = 0; i < 4; i++) {
                Frame[] frames = data.digits[digits[i]];
                long at = elapsed % frames[frames.length - 1].end;
                int index = 0;
                while (frames[index].end <= at) index++;
                Frame f = frames[index];
                if (frames.length > 1) delay = Math.min(delay, f.end - at);
                float x = small ? left + i * w + (i >= 2 ? colonWidth : 0f)
                        : left + (i % 2) * w * 1.08f;
                float y = small ? top : top + (i / 2) * h * 1.04f;
                box.set(x, y, x + w, y + h);
                canvas.drawBitmap(f.image, null, box, paint);
            }
            if (small) {
                float x = left + 2 * w + colonWidth / 2;
                if (data.colon != null) {
                    float scale = Math.min(h / data.colon.getHeight(), colonWidth / data.colon.getWidth());
                    float dx = data.colon.getWidth() * scale / 2, dy = data.colon.getHeight() * scale / 2;
                    box.set(x - dx, height / 2 - dy, x + dx, height / 2 + dy);
                    canvas.drawBitmap(data.colon, null, box, paint);
                } else {
                    canvas.drawCircle(x, top + .37f*h, w * .08f, paint);
                    canvas.drawCircle(x, top + .63f*h, w * .08f, paint);
                }
            }
        }
    }

    static final class Thumbnail extends Drawable {
        private final Face face = new Face(false);
        Thumbnail(Context context) { this(context, null); }
        Thumbnail(Context context, Integer seed) {
            face.digits[1] = 9;
            face.digits[2] = 3;
            face.onColorChanged = this::invalidateSelf;
            face.setColor(seed);
            track(face);
            requestSprites(this, context);
        }

        @Override public void draw(Canvas canvas) {
            Sprites data = sprites;
            if (data == null) return;
            Rect bounds = getBounds();
            int save = canvas.save();
            canvas.translate(bounds.left, bounds.top);
            face.render(canvas, data, bounds.width(), bounds.height(), 0);
            canvas.restoreToCount(save);
        }

        @Override public int getIntrinsicWidth() { return 144; }
        @Override public int getIntrinsicHeight() { return 144; }
        @Override public void setAlpha(int alpha) { face.paint.setAlpha(alpha); invalidateSelf(); }
        @Override public void setColorFilter(ColorFilter filter) {
            // A flat SRC_IN tint would erase the dark sprite details. The face keeps its
            // own multiplicative LightingColorFilter driven by the selected seedColor.
        }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
