package com.baghlava.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.text.InputType;
import android.util.Size;
import android.view.Gravity;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {
    private static final int PICK_FOLDER = 12;
    private static final int MAX_TEXT_BYTES = 5 * 1024 * 1024;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ExecutorService previewWorker = Executors.newFixedThreadPool(2);
    private final List<Item> files = new ArrayList<>();
    private final List<TextView> messageViews = new ArrayList<>();
    private SharedPreferences prefs;
    private Uri tree;
    private String page = "home";
    private boolean dark, locked, controls, scanning;
    private int fontSize, alignment;
    private float lineSpacing;
    private int bg, surface, ink, muted, accent, border, soft;
    private LinearLayout root, body;
    private long scanGeneration;
    private static final String[] TYPES = {"فیلم", "عکس", "ویس", "پیام"};
    private static final String[] SYMBOLS = {"▶", "▧", "♫", "✎"};
    private static final String[] DESCRIPTIONS = {"ویدیوهای شما", "لحظه‌های تصویری", "صداهای ذخیره‌شده", "متن‌ها و یادداشت‌ها"};
    private static final Set<String> VIDEO = new HashSet<>(Arrays.asList("mp4", "mkv", "mov", "avi", "webm"));
    private static final Set<String> IMAGE = new HashSet<>(Arrays.asList("jpg", "jpeg", "png", "webp", "bmp", "tiff"));
    private static final Set<String> AUDIO = new HashSet<>(Arrays.asList("ogg", "oga", "opus", "mp3", "m4a", "wav", "flac", "aac"));

    static class Item {
        Uri uri;
        String name;
        final int type;
        Item(Uri uri, String name, int type) { this.uri = uri; this.name = name; this.type = type; }
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("baghlava", MODE_PRIVATE);
        dark = prefs.getBoolean("dark", false);
        locked = prefs.getBoolean("locked", false);
        fontSize = prefs.getInt("fontSize", 18);
        alignment = prefs.getInt("alignment", 0);
        lineSpacing = prefs.getFloat("lineSpacing", 1.5f);
        String saved = prefs.getString("tree", "");
        if (!saved.isEmpty()) tree = Uri.parse(saved);
        if (state != null) { page = state.getString("page", "home"); controls = state.getBoolean("controls"); }
        render();
        if (tree != null) scan();
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out); out.putString("page", page); out.putBoolean("controls", controls);
    }
    @Override protected void onDestroy() { super.onDestroy(); worker.shutdownNow(); previewWorker.shutdownNow(); }
    private int dp(float n) { return (int)(getResources().getDisplayMetrics().density * n + .5f); }
    private void colors() {
        bg = Color.parseColor(dark ? "#101C1C" : "#F8F8F2");
        surface = Color.parseColor(dark ? "#1B2B2A" : "#FFFFFF");
        ink = Color.parseColor(dark ? "#EDF3E9" : "#1B3430");
        muted = Color.parseColor(dark ? "#A6BBB2" : "#788C83");
        accent = Color.parseColor(dark ? "#A7D5B7" : "#346C57");
        soft = Color.parseColor(dark ? "#263D36" : "#E8F1E8");
        border = Color.parseColor(dark ? "#334940" : "#E4EBE3");
        getWindow().setStatusBarColor(bg); getWindow().setNavigationBarColor(bg);
        getWindow().getDecorView().setSystemUiVisibility(dark ? 0 : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
    }
    private GradientDrawable shape(int color, int stroke, int radius) {
        GradientDrawable d = new GradientDrawable(); d.setColor(color); d.setCornerRadius(dp(radius));
        if (stroke != Color.TRANSPARENT) d.setStroke(dp(1), stroke); return d;
    }
    private LinearLayout column() { LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.VERTICAL); l.setLayoutDirection(View.LAYOUT_DIRECTION_RTL); return l; }
    private LinearLayout row() { LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.HORIZONTAL); l.setLayoutDirection(View.LAYOUT_DIRECTION_RTL); l.setGravity(Gravity.CENTER_VERTICAL); return l; }
    private TextView text(String value, int size, int color, boolean bold) {
        TextView t = new TextView(this); t.setText(value); t.setTextSize(size); t.setTextColor(color);
        t.setGravity(Gravity.RIGHT | Gravity.CENTER_VERTICAL); t.setFontFeatureSettings("kern");
        if (bold) t.setTypeface(Typeface.DEFAULT, Typeface.BOLD); return t;
    }
    private TextView action(String value, boolean filled, Runnable callback) {
        TextView t = text(value, 14, filled ? (dark ? bg : Color.WHITE) : accent, true);
        t.setGravity(Gravity.CENTER); t.setPadding(dp(15), dp(10), dp(15), dp(10));
        t.setBackground(shape(filled ? accent : soft, Color.TRANSPARENT, 15));
        t.setOnClickListener(v -> callback.run()); return t;
    }
    private AlertDialog.Builder dialogBuilder() {
        int theme = dark ? android.R.style.Theme_Material_Dialog_Alert : android.R.style.Theme_Material_Light_Dialog_Alert;
        return new AlertDialog.Builder(this, theme);
    }
    private void space(LinearLayout parent, int h) { View v = new View(this); parent.addView(v, new LinearLayout.LayoutParams(1, dp(h))); }
    private LinearLayout.LayoutParams widthWeight() { return new LinearLayout.LayoutParams(0, -2, 1); }
    private void render() {
        colors(); messageViews.clear();
        root = column(); root.setBackgroundColor(bg);
        // Insets keep content reachable on Android 15's edge-to-edge display.
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            v.setPadding(0, insets.getSystemWindowInsetTop(), 0, insets.getSystemWindowInsetBottom()); return insets;
        });
        setContentView(root);
        if (page.equals("home")) home(); else category();
    }
    private void home() {
        LinearLayout shell = column(); shell.setPadding(dp(24), dp(18), dp(24), dp(24));
        ScrollView scroll = new ScrollView(this); scroll.setFillViewport(true); scroll.addView(shell); root.addView(scroll);
        LinearLayout top = row();
        LinearLayout brand = column(); brand.addView(text("باقلوا", 27, ink, true));
        top.addView(brand, widthWeight());
        TextView settings = action("⚙", false, this::showSettings);
        settings.setContentDescription("تنظیمات مسیر پوشه");
        top.addView(settings); gap(top);
        top.addView(action(dark ? "☀  روز" : "☾  شب", false, () -> {
            dark = !dark; prefs.edit().putBoolean("dark", dark).apply(); render();
        }));
        shell.addView(top);
        space(shell, 28);
        LinearLayout section = row(); TextView title = text("دسته‌بندی‌ها", 18, ink, true); section.addView(title, widthWeight());
        section.addView(text("۴ مجموعه", 12, muted, false)); shell.addView(section); space(shell, 13);
        for (int i = 0; i < TYPES.length; i += 2) {
            LinearLayout r = row();
            r.addView(homeCard(i), widthWeight()); View cardGap = new View(this); r.addView(cardGap, new LinearLayout.LayoutParams(dp(12), 1)); r.addView(homeCard(i + 1), widthWeight());
            shell.addView(r); space(shell, 12);
        }
        space(shell, 10); TextView footer = text("با حوصله، برای لحظه‌های شما  ✳", 12, muted, false); footer.setGravity(Gravity.CENTER); shell.addView(footer);
    }
    private void showSettings() {
        String currentPath = tree == null ? "هنوز مسیری انتخاب نشده است." : "مسیر فعلی:\n" + selectedFolderName();
        AlertDialog.Builder dialog = dialogBuilder()
                .setTitle("تنظیمات")
                .setMessage(currentPath)
                .setPositiveButton(tree == null ? "انتخاب مسیر" : "تغییر مسیر", (d, which) -> pickFolder())
                .setNegativeButton("بستن", null);
        if (tree != null) dialog.setNeutralButton("حذف مسیر", (d, which) -> clearFolder());
        dialog.show();
    }
    private String selectedFolderName() {
        try {
            String documentId = DocumentsContract.getTreeDocumentId(tree);
            int separator = documentId.indexOf(':');
            String path = separator >= 0 ? documentId.substring(separator + 1) : documentId;
            if (path.isEmpty()) return "ریشه‌ی حافظه‌ی انتخاب‌شده";
            return "/" + path.replace(':', '/');
        } catch (Exception e) {
            return "پوشه‌ی ذخیره‌شده";
        }
    }
    private void clearFolder() {
        Uri previous = tree;
        tree = null; scanning = false; scanGeneration++; files.clear(); page = "home";
        prefs.edit().remove("tree").apply();
        if (previous != null) {
            try { getContentResolver().releasePersistableUriPermission(previous, Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION); }
            catch (SecurityException ignored) {}
        }
        render();
    }
    private View homeCard(int index) {
        LinearLayout card = column(); card.setPadding(dp(17), dp(17), dp(17), dp(17)); card.setBackground(shape(surface, border, 20));
        TextView icon = text(SYMBOLS[index], 22, accent, true); icon.setGravity(Gravity.CENTER); icon.setBackground(shape(soft, Color.TRANSPARENT, 14));
        card.addView(icon, new LinearLayout.LayoutParams(dp(46), dp(46))); space(card, 18);
        card.addView(text(TYPES[index], 18, ink, true)); space(card, 3);
        card.addView(text(DESCRIPTIONS[index], 11, muted, false)); space(card, 13);
        card.addView(text(count(index) + " فایل  ←", 12, accent, true));
        card.setOnClickListener(v -> { page = String.valueOf(index); controls = false; render(); }); return card;
    }
    private int count(int type) { int n = 0; for (Item i : files) if (i.type == type) n++; return n; }
    private void category() {
        int type;
        try { type = Integer.parseInt(page); if (type < 0 || type >= TYPES.length) throw new Exception(); }
        catch (Exception e) { page = "home"; home(); return; }
        LinearLayout bar = row(); bar.setPadding(dp(20), dp(12), dp(20), dp(12));
        bar.addView(action("→", false, () -> { page = "home"; render(); }));
        LinearLayout title = column(); title.setPadding(dp(12), 0, dp(12), 0); title.addView(text(TYPES[type], 21, ink, true)); title.addView(text(count(type) + " فایل", 12, muted, false)); bar.addView(title, widthWeight());
        if (type == 3) bar.addView(action(controls ? "تمام" : "ادیت", false, () -> { controls = !controls; render(); }));
        else bar.addView(action("↻", false, this::scan));
        root.addView(bar);
        if (type == 3) messageToolbar();
        ScrollView scroll = type == 3 ? new ZoomScroll() : new ScrollView(this);
        scroll.setFillViewport(true); body = column(); body.setPadding(dp(20), dp(12), dp(20), dp(28)); scroll.addView(body); root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        if (scanning) { empty("در حال بررسی فایل‌ها…", "کمی صبر کن."); return; }
        if (tree == null) { empty("هنوز پوشه‌ای انتخاب نشده", "از تنظیمات، مسیر پوشه‌ی باقلوا را انتخاب کن."); return; }
        if (count(type) == 0) { empty("اینجا هنوز خالی است", "فایلی در این دسته پیدا نشد."); return; }
        if (type == 3) loadMessages(); else for (Item item : files) if (item.type == type) fileCard(item);
    }
    private void empty(String title, String subtitle) {
        space(body, 75); TextView a = text("✳", 34, accent, false); a.setGravity(Gravity.CENTER); body.addView(a); space(body, 15);
        TextView b = text(title, 17, ink, true); b.setGravity(Gravity.CENTER); body.addView(b); space(body, 8);
        TextView c = text(subtitle, 13, muted, false); c.setGravity(Gravity.CENTER); body.addView(c);
    }
    private void fileCard(Item item) {
        LinearLayout card = row(); card.setPadding(dp(14), dp(14), dp(14), dp(14)); card.setBackground(shape(surface, border, 18));
        FrameLayout preview = new FrameLayout(this);
        preview.setBackground(shape(soft, Color.TRANSPARENT, 13)); preview.setClipToOutline(true);
        ImageView image = new ImageView(this); image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        preview.addView(image, new FrameLayout.LayoutParams(-1, -1));
        TextView placeholder = text(SYMBOLS[item.type], 23, accent, true); placeholder.setGravity(Gravity.CENTER);
        placeholder.setBackground(shape(soft, Color.TRANSPARENT, 13));
        preview.addView(placeholder, new FrameLayout.LayoutParams(-1, -1));
        TextView playBadge = text("▶", 11, Color.WHITE, true); playBadge.setGravity(Gravity.CENTER);
        playBadge.setBackground(shape(Color.argb(210, 22, 36, 31), Color.TRANSPARENT, 20));
        playBadge.setVisibility(View.GONE);
        FrameLayout.LayoutParams badgeParams = new FrameLayout.LayoutParams(dp(24), dp(24), Gravity.BOTTOM | Gravity.END);
        badgeParams.setMargins(0, 0, dp(5), dp(5)); preview.addView(playBadge, badgeParams);
        preview.setContentDescription("پیش‌نمایش " + item.name);
        card.addView(preview, new LinearLayout.LayoutParams(dp(72), dp(72)));
        loadPreview(item, image, placeholder, playBadge);

        LinearLayout info = column(); info.setPadding(dp(12), 0, dp(12), 0);
        LinearLayout nameRow = row(); TextView name = text(item.name, 15, ink, true); name.setMaxLines(2);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END); nameRow.addView(name, widthWeight());
        TextView rename = action("✎", false, () -> renameFile(item));
        rename.setPadding(dp(8), dp(7), dp(8), dp(7)); rename.setContentDescription("تغییر نام " + item.name);
        nameRow.addView(rename); info.addView(nameRow);
        info.addView(text(extension(item.name).toUpperCase(Locale.ROOT) + "  ·  لمس برای باز کردن", 11, muted, false));
        card.addView(info, widthWeight()); card.addView(text("‹", 25, muted, false));
        card.setOnClickListener(v -> open(item)); body.addView(card); space(body, 10);
    }
    private void loadPreview(Item item, ImageView image, TextView placeholder, TextView playBadge) {
        final Uri source = item.uri; final int type = item.type; final String key = source.toString();
        image.setTag(key);
        previewWorker.execute(() -> {
            Bitmap bitmap = createPreview(type, source);
            if (bitmap == null) return;
            runOnUiThread(() -> {
                if (isFinishing() || image.getWindowToken() == null || !key.equals(image.getTag())) {
                    if (!bitmap.isRecycled()) bitmap.recycle();
                    return;
                }
                image.setImageBitmap(bitmap); placeholder.setVisibility(View.GONE);
                if (type == 0) playBadge.setVisibility(View.VISIBLE);
            });
        });
    }
    private Bitmap createPreview(int type, Uri source) {
        int targetSize = dp(160);
        if (type == 1) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                try { return getContentResolver().loadThumbnail(source, new Size(targetSize, targetSize), null); }
                catch (Exception ignored) {}
            }
            return decodeImage(source, targetSize);
        }
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        try {
            retriever.setDataSource(this, source);
            if (type == 0) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                    return retriever.getScaledFrameAtTime(-1L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, targetSize, targetSize);
                }
                return scaleBitmap(retriever.getFrameAtTime(-1L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC), targetSize);
            }
            byte[] cover = retriever.getEmbeddedPicture();
            return cover == null ? null : decodeBytes(cover, targetSize);
        } catch (Exception ignored) {
            return null;
        } finally {
            try { retriever.release(); } catch (RuntimeException ignored) {}
        }
    }
    private Bitmap decodeImage(Uri source, int targetSize) {
        try (InputStream input = getContentResolver().openInputStream(source)) {
            if (input == null) return null;
            BitmapFactory.Options bounds = new BitmapFactory.Options(); bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeStream(input, null, bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
            int sample = sampleSize(bounds.outWidth, bounds.outHeight, targetSize);
            try (InputStream data = getContentResolver().openInputStream(source)) {
                if (data == null) return null;
                BitmapFactory.Options options = new BitmapFactory.Options(); options.inSampleSize = sample;
                options.inPreferredConfig = Bitmap.Config.RGB_565;
                return BitmapFactory.decodeStream(data, null, options);
            }
        } catch (Exception ignored) {
            return null;
        }
    }
    private Bitmap decodeBytes(byte[] data, int targetSize) {
        BitmapFactory.Options bounds = new BitmapFactory.Options(); bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, targetSize);
        options.inPreferredConfig = Bitmap.Config.RGB_565;
        return BitmapFactory.decodeByteArray(data, 0, data.length, options);
    }
    private int sampleSize(int width, int height, int targetSize) {
        int sample = 1;
        while (Math.max(width / sample, height / sample) > targetSize * 2 && sample < 64) sample *= 2;
        return sample;
    }
    private Bitmap scaleBitmap(Bitmap bitmap, int targetSize) {
        if (bitmap == null) return null;
        int longestSide = Math.max(bitmap.getWidth(), bitmap.getHeight());
        if (longestSide <= targetSize) return bitmap;
        float scale = targetSize / (float) longestSide;
        Bitmap scaled = Bitmap.createScaledBitmap(bitmap, Math.max(1, Math.round(bitmap.getWidth() * scale)),
                Math.max(1, Math.round(bitmap.getHeight() * scale)), true);
        if (scaled != bitmap) bitmap.recycle();
        return scaled;
    }
    private void renameFile(Item item) {
        int dot = item.name.lastIndexOf('.');
        String extension = dot >= 0 ? item.name.substring(dot) : "";
        String currentBase = dot > 0 ? item.name.substring(0, dot) : item.name;
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES | InputType.TYPE_TEXT_FLAG_AUTO_CORRECT);
        input.setText(currentBase); input.setSelection(input.length());
        AlertDialog dialog = dialogBuilder()
                .setTitle("تغییر نام فایل")
                .setMessage(extension.isEmpty() ? "نام جدید را وارد کن." : "پسوند " + extension + " حفظ می‌شود.")
                .setView(input)
                .setNegativeButton("انصراف", null)
                .setPositiveButton("ذخیره", null)
                .create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String base = input.getText().toString().trim();
            if (base.isEmpty() || base.equals(".") || base.equals("..") || base.contains("/") || base.indexOf((char) 92) >= 0) {
                toast("نام فایل معتبر نیست."); return;
            }
            String newName = base + extension;
            if (newName.equals(item.name)) { dialog.dismiss(); return; }
            Uri previousUri = item.uri;
            worker.execute(() -> {
                try {
                    Uri renamed = DocumentsContract.renameDocument(getContentResolver(), previousUri, newName);
                    if (renamed == null) throw new IllegalStateException("Rename returned no document");
                    runOnUiThread(() -> {
                        if (isFinishing()) return;
                        item.uri = renamed; item.name = newName;
                        Collections.sort(files, Comparator.comparing(i -> i.name.toLowerCase(Locale.ROOT)));
                        dialog.dismiss(); render(); toast("نام فایل تغییر کرد.");
                    });
                } catch (Exception e) {
                    runOnUiThread(() -> {
                        if (!isFinishing()) {
                            if (dialog.isShowing()) dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);
                            toast("تغییر نام ممکن نشد؛ دسترسی نوشتن پوشه را بررسی کن.");
                        }
                    });
                }
            });
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
        }));
        dialog.show();
    }
    private void messageToolbar() {
        LinearLayout wrap = column(); wrap.setPadding(dp(20), 0, dp(20), dp(8));
        LinearLayout zoom = row(); zoom.addView(text("اندازه‌ی متن", 13, muted, true), widthWeight());
        zoom.addView(action("−", false, () -> changeSize(-1))); gap(zoom); zoom.addView(action("+", false, () -> changeSize(1))); gap(zoom);
        zoom.addView(action(locked ? "🔒 قفل" : "🔓 آزاد", false, () -> { locked = !locked; prefs.edit().putBoolean("locked", locked).apply(); render(); })); wrap.addView(zoom);
        if (controls) {
            space(wrap, 8); LinearLayout options = row(); options.addView(action("چینش متن", false, () -> { alignment = (alignment + 1) % 3; prefs.edit().putInt("alignment", alignment).apply(); render(); })); gap(options);
            options.addView(action("فاصله خطوط", false, () -> { lineSpacing = lineSpacing >= 1.9f ? 1.2f : lineSpacing + .2f; prefs.edit().putFloat("lineSpacing", lineSpacing).apply(); render(); }));
            wrap.addView(options); space(wrap, 5); wrap.addView(text("برای ویرایش محتوا، دکمهٔ ویرایش هر پیام را بزن.", 11, muted, false));
        }
        root.addView(wrap);
    }
    private void gap(LinearLayout l) { l.addView(new View(this), new LinearLayout.LayoutParams(dp(7), 1)); }
    private void changeSize(int delta) { if (locked) { toast("ابتدا قفل اندازه را باز کن."); return; } fontSize = Math.max(12, Math.min(36, fontSize + delta)); prefs.edit().putInt("fontSize", fontSize).apply(); for (TextView v : messageViews) v.setTextSize(fontSize); }
    private class ZoomScroll extends ScrollView {
        final ScaleGestureDetector detector;
        ZoomScroll() { super(MainActivity.this); detector = new ScaleGestureDetector(MainActivity.this, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            float accumulated = 1;
            @Override public boolean onScaleBegin(ScaleGestureDetector d) { accumulated = 1; return !locked; }
            @Override public boolean onScale(ScaleGestureDetector d) { accumulated *= d.getScaleFactor(); if (accumulated > 1.08f) { changeSize(1); accumulated = 1; } else if (accumulated < .92f) { changeSize(-1); accumulated = 1; } return true; }
        }); }
        @Override public boolean dispatchTouchEvent(android.view.MotionEvent e) { detector.onTouchEvent(e); return super.dispatchTouchEvent(e); }
    }
    private void loadMessages() {
        final LinearLayout target = body; final List<Item> items = new ArrayList<>(); for (Item i : files) if (i.type == 3) items.add(i);
        TextView loading = text("در حال خواندن پیام‌ها…", 13, muted, false); target.addView(loading);
        worker.execute(() -> {
            List<String> contents = new ArrayList<>(); for (Item item : items) { try { contents.add(readText(item.uri)); } catch (Exception e) { contents.add(null); } }
            runOnUiThread(() -> { if (isFinishing() || body != target || !page.equals("3")) return; target.removeView(loading); for (int i = 0; i < items.size(); i++) messageCard(target, items.get(i), contents.get(i)); });
        });
    }
    private void messageCard(LinearLayout target, Item item, String content) {
        LinearLayout card = column(); card.setPadding(dp(17), dp(17), dp(17), dp(17)); card.setBackground(shape(surface, border, 20));
        LinearLayout header = row(); TextView name = text(item.name, 13, accent, true); name.setMaxLines(1);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END); header.addView(name, widthWeight());
        TextView rename = action("✎", false, () -> renameFile(item));
        rename.setPadding(dp(8), dp(7), dp(8), dp(7)); rename.setContentDescription("تغییر نام " + item.name);
        header.addView(rename);
        if (controls && content != null) header.addView(action("ویرایش", false, () -> editMessage(item, content))); card.addView(header); space(card, 13);
        TextView txt = text(content == null ? "خواندن این فایل ممکن نبود (حداکثر حجم هر متن ۵ مگابایت است)." : content, fontSize, content == null ? muted : ink, false);
        txt.setTextIsSelectable(true); txt.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG); txt.setGravity((alignment == 1 ? Gravity.CENTER : alignment == 2 ? Gravity.LEFT : Gravity.RIGHT) | Gravity.TOP); txt.setLineSpacing(0, lineSpacing); card.addView(txt); messageViews.add(txt);
        target.addView(card); space(target, 12);
    }
    private void editMessage(Item item, String original) {
        EditText edit = new EditText(this); edit.setText(original); edit.setTextSize(fontSize); edit.setTextColor(ink); edit.setBackgroundColor(surface); edit.setGravity(Gravity.TOP | Gravity.RIGHT); edit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES); edit.setMinLines(5); edit.setMaxLines(15);
        dialogBuilder().setTitle("ویرایش " + item.name).setView(edit).setNegativeButton("انصراف", null).setPositiveButton("ذخیره", (dialog, which) -> {
            String value = edit.getText().toString(); worker.execute(() -> {
                try (OutputStream out = getContentResolver().openOutputStream(item.uri, "wt")) {
                    if (out == null) throw new Exception("Cannot open file"); out.write(value.getBytes(StandardCharsets.UTF_8)); out.flush();
                    runOnUiThread(() -> { toast("پیام ذخیره شد."); if (page.equals("3")) render(); });
                } catch (Exception e) { runOnUiThread(() -> toast("ذخیره ممکن نشد؛ دسترسی نوشتن پوشه را بررسی کن.")); }
            });
        }).show();
    }
    private String readText(Uri uri) throws Exception {
        try (InputStream in = getContentResolver().openInputStream(uri); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            if (in == null) throw new Exception("Cannot open file"); byte[] b = new byte[8192]; int n, total = 0;
            while ((n = in.read(b)) != -1) { total += n; if (total > MAX_TEXT_BYTES) throw new Exception("Text too large"); out.write(b, 0, n); }
            String s = new String(out.toByteArray(), StandardCharsets.UTF_8); return s.startsWith("\uFEFF") ? s.substring(1) : s;
        }
    }
    private void pickFolder() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE); intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try { startActivityForResult(intent, PICK_FOLDER); } catch (ActivityNotFoundException e) { toast("انتخاب‌گر پوشه در این دستگاه پیدا نشد."); }
    }
    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != PICK_FOLDER || resultCode != RESULT_OK || data == null || data.getData() == null) return;
        Uri selected = data.getData(); int flags = data.getFlags() & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        try { getContentResolver().takePersistableUriPermission(selected, flags); }
        catch (SecurityException e) { toast("دسترسی به پوشه ثبت نشد؛ دوباره انتخاب کن."); return; }
        Uri previous = tree; tree = selected; prefs.edit().putString("tree", tree.toString()).apply();
        if (previous != null && !previous.equals(tree)) { try { getContentResolver().releasePersistableUriPermission(previous, Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION); } catch (SecurityException ignored) {} }
        page = "home"; scan();
    }
    private void scan() {
        if (tree == null) { render(); return; }
        final Uri selected = tree; final long generation = ++scanGeneration; scanning = true; render();
        worker.execute(() -> {
            List<Item> found = new ArrayList<>(); String error = null;
            try { scanDirectory(selected, DocumentsContract.getTreeDocumentId(selected), found, new HashSet<>()); Collections.sort(found, Comparator.comparing(i -> i.name.toLowerCase(Locale.ROOT))); }
            catch (Exception e) { error = "خواندن پوشه ممکن نشد؛ پوشه را دوباره انتخاب کن."; }
            final String resultError = error;
            runOnUiThread(() -> { if (isFinishing() || generation != scanGeneration) return; scanning = false; files.clear(); if (resultError == null) files.addAll(found); else toast(resultError); render(); });
        });
    }
    private void scanDirectory(Uri selected, String documentId, List<Item> found, Set<String> visited) throws Exception {
        if (!visited.add(documentId)) return;
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(selected, documentId);
        String[] projection = {DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE};
        try (Cursor c = getContentResolver().query(children, projection, null, null, null)) {
            if (c == null) throw new Exception("Cannot list folder");
            while (c.moveToNext()) {
                String id = c.getString(0), name = c.getString(1), mime = c.getString(2); if (id == null || name == null) continue;
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) scanDirectory(selected, id, found, visited);
                else { int type = typeOf(name); if (type >= 0) found.add(new Item(DocumentsContract.buildDocumentUriUsingTree(selected, id), name, type)); }
            }
        }
    }
    private static String extension(String name) { int dot = name.lastIndexOf('.'); return dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT); }
    private static int typeOf(String name) { String ext = extension(name); return VIDEO.contains(ext) ? 0 : IMAGE.contains(ext) ? 1 : AUDIO.contains(ext) ? 2 : ext.equals("txt") ? 3 : -1; }
    private void open(Item item) {
        String ext = extension(item.name), mime;
        switch (ext) {
            case "mkv": mime = "video/x-matroska"; break; case "mov": mime = "video/quicktime"; break; case "avi": mime = "video/x-msvideo"; break;
            case "mp4": mime = "video/mp4"; break; case "webm": mime = "video/webm"; break;
            case "jpg": case "jpeg": mime = "image/jpeg"; break; case "png": mime = "image/png"; break; case "webp": mime = "image/webp"; break; case "bmp": mime = "image/bmp"; break; case "tiff": mime = "image/tiff"; break;
            case "ogg": case "oga": mime = "audio/ogg"; break; case "opus": mime = "audio/opus"; break; case "mp3": mime = "audio/mpeg"; break; case "m4a": mime = "audio/mp4"; break; case "wav": mime = "audio/wav"; break; case "flac": mime = "audio/flac"; break; default: mime = "audio/aac";
        }
        Intent intent = new Intent(Intent.ACTION_VIEW); intent.setDataAndType(item.uri, mime); intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try { startActivity(intent); } catch (ActivityNotFoundException | SecurityException e) { toast("برنامه‌ای برای باز کردن این فایل پیدا نشد."); }
    }
    private void toast(String value) { Toast.makeText(this, value, Toast.LENGTH_LONG).show(); }
    @Override public void onBackPressed() { if (!page.equals("home")) { page = "home"; render(); } else super.onBackPressed(); }
}
