package com.baixatube.app;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.InputStream;
import java.net.URL;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity {

    private static final int RED = 0xFFE53935;

    private final Handler main = new Handler(Looper.getMainLooper());
    private EditText urlInput;
    private ProgressBar spinner, progress;
    private LinearLayout infoBox;
    private ImageView thumb;
    private TextView titleView, metaView, statusView;
    private RadioGroup optionsGroup;
    private Button downloadButton;

    private YouTube.VideoInfo info;
    private List<DownloadOption> options;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        buildUi();
        askPermissions();
        handleIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleIntent(intent);
    }

    @Override
    protected void onResume() {
        super.onResume();
        DownloadService.setListener((text, percent, finished) -> {
            statusView.setVisibility(View.VISIBLE);
            statusView.setText(text);
            progress.setVisibility(finished ? View.GONE : View.VISIBLE);
            progress.setProgress(percent);
        });
    }

    @Override
    protected void onPause() {
        super.onPause();
        DownloadService.setListener(null);
    }

    private void handleIntent(Intent intent) {
        if (intent == null) return;
        String text = null;
        if (Intent.ACTION_SEND.equals(intent.getAction())) text = intent.getStringExtra(Intent.EXTRA_TEXT);
        else if (Intent.ACTION_VIEW.equals(intent.getAction()) && intent.getData() != null)
            text = intent.getData().toString();
        if (text != null) {
            urlInput.setText(text);
            search();
        }
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private Button button(String text, boolean primary) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(primary ? Color.WHITE : RED);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(24));
        if (primary) bg.setColor(RED);
        else {
            bg.setColor(Color.TRANSPARENT);
            bg.setStroke(dp(1), RED);
        }
        b.setBackground(bg);
        b.setPadding(dp(18), 0, dp(18), 0);
        return b;
    }

    private void buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFitsSystemWindows(true);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(20), dp(20), dp(32));
        scroll.addView(root);

        TextView header = new TextView(this);
        header.setText(R.string.app_name);
        header.setTextSize(28);
        header.setTypeface(Typeface.DEFAULT_BOLD);
        header.setTextColor(RED);
        root.addView(header);

        TextView sub = new TextView(this);
        sub.setText("Cole o link de um vídeo do YouTube ou compartilhe direto do app do YouTube.");
        sub.setPadding(0, dp(4), 0, dp(16));
        root.addView(sub);

        urlInput = new EditText(this);
        urlInput.setHint("https://youtube.com/watch?v=…");
        urlInput.setSingleLine(true);
        urlInput.setInputType(InputType.TYPE_TEXT_VARIATION_URI);
        urlInput.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        urlInput.setOnEditorActionListener((v, id, e) -> {
            search();
            return true;
        });
        root.addView(urlInput);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(8), 0, dp(8));
        Button paste = button("Colar", false);
        paste.setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            ClipData clip = cm.getPrimaryClip();
            if (clip != null && clip.getItemCount() > 0) {
                CharSequence t = clip.getItemAt(0).coerceToText(this);
                urlInput.setText(t);
                search();
            }
        });
        Button go = button("Buscar", true);
        go.setOnClickListener(v -> search());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(48), 1);
        lp.setMargins(0, 0, dp(8), 0);
        row.addView(paste, lp);
        row.addView(go, new LinearLayout.LayoutParams(0, dp(48), 1));
        root.addView(row);

        spinner = new ProgressBar(this);
        spinner.setVisibility(View.GONE);
        root.addView(spinner);

        infoBox = new LinearLayout(this);
        infoBox.setOrientation(LinearLayout.VERTICAL);
        infoBox.setVisibility(View.GONE);
        infoBox.setPadding(0, dp(12), 0, 0);
        root.addView(infoBox);

        thumb = new ImageView(this);
        thumb.setAdjustViewBounds(true);
        thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
        infoBox.addView(thumb, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(190)));

        titleView = new TextView(this);
        titleView.setTextSize(18);
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        titleView.setPadding(0, dp(10), 0, 0);
        infoBox.addView(titleView);

        metaView = new TextView(this);
        metaView.setPadding(0, dp(2), 0, dp(12));
        infoBox.addView(metaView);

        TextView choose = new TextView(this);
        choose.setText("Escolha o formato:");
        choose.setTypeface(Typeface.DEFAULT_BOLD);
        infoBox.addView(choose);

        optionsGroup = new RadioGroup(this);
        infoBox.addView(optionsGroup);

        downloadButton = button("Baixar", true);
        downloadButton.setOnClickListener(v -> startDownload());
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(52));
        dlp.setMargins(0, dp(12), 0, 0);
        infoBox.addView(downloadButton, dlp);

        statusView = new TextView(this);
        statusView.setPadding(0, dp(16), 0, dp(4));
        statusView.setVisibility(View.GONE);
        root.addView(statusView);

        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        progress.setVisibility(View.GONE);
        root.addView(progress);

        TextView note = new TextView(this);
        note.setText("Os arquivos vão para Filmes/BaixaTube e Música/BaixaTube. Baixe apenas conteúdo que você tem direito de usar.");
        note.setTextSize(12);
        note.setAlpha(0.6f);
        note.setGravity(Gravity.CENTER);
        note.setPadding(0, dp(28), 0, 0);
        root.addView(note);

        setContentView(scroll);
    }

    private void search() {
        String id = YouTube.extractId(urlInput.getText().toString());
        if (id == null) {
            Toast.makeText(this, "Link do YouTube inválido", Toast.LENGTH_SHORT).show();
            return;
        }
        spinner.setVisibility(View.VISIBLE);
        infoBox.setVisibility(View.GONE);
        new Thread(() -> {
            try {
                YouTube.VideoInfo vi = YouTube.fetch(id);
                List<DownloadOption> opts = DownloadOption.build(vi);
                Bitmap bmp = loadThumb(id);
                main.post(() -> show(vi, opts, bmp));
            } catch (Exception e) {
                main.post(() -> {
                    spinner.setVisibility(View.GONE);
                    Toast.makeText(this, "Não foi possível carregar: " + e.getMessage(), Toast.LENGTH_LONG).show();
                });
            }
        }).start();
    }

    private static Bitmap loadThumb(String id) {
        for (String q : new String[]{"maxresdefault", "hqdefault"}) {
            try (InputStream in = new URL("https://i.ytimg.com/vi/" + id + "/" + q + ".jpg").openStream()) {
                Bitmap b = BitmapFactory.decodeStream(in);
                if (b != null) return b;
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    private void show(YouTube.VideoInfo vi, List<DownloadOption> opts, Bitmap bmp) {
        spinner.setVisibility(View.GONE);
        info = vi;
        options = opts;
        if (opts.isEmpty()) {
            Toast.makeText(this, "Nenhum formato disponível para este vídeo", Toast.LENGTH_LONG).show();
            return;
        }
        thumb.setImageBitmap(bmp);
        thumb.setVisibility(bmp != null ? View.VISIBLE : View.GONE);
        titleView.setText(vi.title);
        int s = vi.lengthSeconds;
        String dur = s >= 3600
                ? String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60)
                : String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60);
        metaView.setText(vi.author + "  •  " + dur);
        optionsGroup.removeAllViews();
        for (int i = 0; i < opts.size(); i++) {
            RadioButton rb = new RadioButton(this);
            rb.setId(View.generateViewId());
            rb.setTag(i);
            rb.setText(opts.get(i).label);
            rb.setPadding(dp(4), dp(8), 0, dp(8));
            optionsGroup.addView(rb);
            if (i == 0) rb.setChecked(true);
        }
        infoBox.setVisibility(View.VISIBLE);
    }

    private void startDownload() {
        if (info == null || options == null) return;
        View checked = optionsGroup.findViewById(optionsGroup.getCheckedRadioButtonId());
        if (checked == null) return;
        DownloadOption opt = options.get((Integer) checked.getTag());
        DownloadService.enqueue(this, info.title, opt, info.lengthSeconds * 1_000_000L);
        statusView.setVisibility(View.VISIBLE);
        statusView.setText("Download adicionado. Você pode sair do app, ele continua em segundo plano.");
        progress.setVisibility(View.VISIBLE);
        progress.setProgress(0);
    }

    private void askPermissions() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        if (Build.VERSION.SDK_INT <= 28
                && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, 2);
    }
}
