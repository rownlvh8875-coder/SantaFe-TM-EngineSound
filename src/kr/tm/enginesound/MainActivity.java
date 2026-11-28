package kr.tm.enginesound;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.io.OutputStream;

public final class MainActivity extends Activity {
    private static final int EXPORT = 30;
    private static final int BG = Color.rgb(12, 21, 30);
    private static final int CARD = Color.rgb(22, 37, 49);
    private static final int MUTED = Color.rgb(172, 193, 207);
    private static final int ACCENT = Color.rgb(56, 229, 206);
    private static final int TEXT = Color.rgb(239, 247, 250);

    private final Handler handler = new Handler();
    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            showState();
            handler.postDelayed(this, 500);
        }
    };
    private SharedPreferences settings;
    private TextView current, values, level;
    private Button media, navigation, start;
    private boolean navi;
    private int volume;

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        settings = getSharedPreferences("tm", MODE_PRIVATE);
        navi = settings.getBoolean("navi", false);
        volume = settings.getInt("volume", 45);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        scroll.setFillViewport(true);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(22), dp(18), dp(22), dp(18));
        scroll.addView(body);
        setContentView(scroll);

        TextView title = text("싼타페 TM 엔진음", 30, TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        body.addView(title);
        TextView model = text("디젤  ·  V039.001.260902", 14, MUTED);
        body.addView(model);

        boolean wide = getResources().getConfiguration().screenWidthDp >= 650;
        LinearLayout main = new LinearLayout(this);
        main.setOrientation(wide ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        LinearLayout.LayoutParams mainParams = new LinearLayout.LayoutParams(-1, -2);
        mainParams.topMargin = dp(18);
        body.addView(main, mainParams);

        LinearLayout sound = card(main, wide, false);
        sound.addView(text("엔진음 출력", 20, TEXT));
        LinearLayout route = row(sound);
        media = button(route, "MEDIA", new View.OnClickListener() {
            @Override public void onClick(View v) { selectRoute(false); }
        }, false);
        navigation = button(route, "NAVI", new View.OnClickListener() {
            @Override public void onClick(View v) { selectRoute(true); }
        }, true);
        level = text("", 15, MUTED);
        level.setPadding(0, dp(10), 0, 0);
        sound.addView(level);
        SeekBar slider = new SeekBar(this);
        slider.setMax(100);
        slider.setProgress(volume);
        slider.setContentDescription("합성 엔진음 볼륨");
        sound.addView(slider, new LinearLayout.LayoutParams(-1, dp(38)));
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int value, boolean user) {
                volume = value;
                showControls();
            }
            @Override public void onStartTrackingTouch(SeekBar bar) { }
            @Override public void onStopTrackingTouch(SeekBar bar) { saveSettings(); }
        });
        LinearLayout play = row(sound);
        start = button(play, "", new View.OnClickListener() {
            @Override public void onClick(View v) {
                send(EngineService.armed ? EngineService.STOP : EngineService.ENABLE);
            }
        }, false);
        button(play, "정차 미리듣기", new View.OnClickListener() {
            @Override public void onClick(View v) { send(EngineService.PREVIEW); }
        }, true);

        LinearLayout diagnosis = card(main, wide, true);
        diagnosis.addView(text("재생 진단", 20, TEXT));
        current = text("", 16, ACCENT);
        current.setPadding(0, dp(10), 0, dp(10));
        diagnosis.addView(current);
        values = text("", 14, MUTED);
        values.setMinHeight(dp(58));
        diagnosis.addView(values);
        LinearLayout logs = row(diagnosis);
        button(logs, "로그 저장", new View.OnClickListener() {
            @Override public void onClick(View v) { export(); }
        }, false);
        button(logs, "로그 복사", new View.OnClickListener() {
            @Override public void onClick(View v) {
                ClipboardManager clipboard = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                clipboard.setPrimaryClip(ClipData.newPlainText("싼타페 TM 엔진음 진단", EngineService.report()));
                toast("진단 로그를 복사했습니다");
            }
        }, true);
        showControls();
        showState();
    }

    @Override protected void onResume() {
        super.onResume();
        handler.post(refresh);
    }

    @Override protected void onPause() {
        handler.removeCallbacks(refresh);
        super.onPause();
    }

    private void selectRoute(boolean guidance) {
        navi = guidance;
        saveSettings();
        showControls();
    }

    private void saveSettings() {
        settings.edit().putBoolean("navi", navi).putInt("volume", volume).apply();
        if (EngineService.controlsActive) send(EngineService.SETTINGS);
    }

    private void send(String action) {
        startService(new Intent(this, EngineService.class).setAction(action)
                .putExtra("navi", navi).putExtra("volume", volume));
    }

    private void showControls() {
        if (level == null) return;
        level.setText("엔진음 볼륨   " + volume + "%");
        tint(media, !navi);
        tint(navigation, navi);
    }

    private void showState() {
        String label = EngineService.armed ? "끄기" : "켜기";
        if (!label.contentEquals(start.getText())) {
            start.setText(label);
            tint(start, true);
        }
        String value = EngineService.status;
        int newline = value.indexOf('\n');
        current.setText(newline < 0 ? value : value.substring(0, newline));
        values.setText(newline < 0 ? "재생 중 PCM과 출력 경로를 기록합니다." : value.substring(newline + 1));
    }

    private void export() {
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("text/plain").putExtra(Intent.EXTRA_TITLE, "santafe-tm-audio.txt");
        try {
            startActivityForResult(intent, EXPORT);
        } catch (android.content.ActivityNotFoundException missingPicker) {
            toast("파일 선택기가 없습니다. ‘로그 복사’를 사용하세요.");
        }
    }

    @Override protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code != EXPORT || result != RESULT_OK || data == null) return;
        Uri destination = data.getData();
        if (destination == null) return;
        try (OutputStream out = getContentResolver().openOutputStream(destination, "w")) {
            if (out == null) throw new IOException("저장 경로 없음");
            out.write(EngineService.report().getBytes("UTF-8"));
            toast("진단 로그를 저장했습니다");
        } catch (IOException | RuntimeException e) {
            toast("저장 실패. ‘로그 복사’를 사용하세요.");
        }
    }

    private LinearLayout card(LinearLayout parent, boolean wide, boolean second) {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(16), dp(14), dp(16), dp(14));
        panel.setBackground(background(CARD));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(wide ? 0 : -1, -2, wide ? 1f : 0f);
        if (second && wide) params.leftMargin = dp(14);
        if (second && !wide) params.topMargin = dp(14);
        parent.addView(panel, params);
        return panel;
    }

    private LinearLayout row(LinearLayout parent) {
        LinearLayout line = new LinearLayout(this);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(10);
        parent.addView(line, params);
        return line;
    }

    private Button button(LinearLayout line, String label, View.OnClickListener click, boolean right) {
        Button button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextSize(15);
        button.setPadding(dp(6), 0, dp(6), 0);
        button.setOnClickListener(click);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, dp(48), 1f);
        if (right) params.leftMargin = dp(9);
        line.addView(button, params);
        tint(button, false);
        return button;
    }

    private void tint(Button button, boolean selected) {
        if (button == null) return;
        button.setBackground(background(selected ? ACCENT : Color.rgb(38, 58, 74)));
        button.setTextColor(selected ? BG : TEXT);
    }

    private TextView text(String copy, int sp, int color) {
        TextView view = new TextView(this);
        view.setText(copy);
        view.setTextSize(sp);
        view.setTextColor(color);
        view.setGravity(Gravity.START);
        return view;
    }

    private GradientDrawable background(int fill) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(fill);
        shape.setCornerRadius(dp(10));
        return shape;
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private void toast(String message) { Toast.makeText(this, message, Toast.LENGTH_SHORT).show(); }
}
