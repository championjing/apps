package com.champ.usbwebcam;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.SurfaceTexture;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CameraMetadata;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;
import android.util.Size;
import android.util.SizeF;
import android.view.Gravity;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 手机端网络摄像头：两级界面（推流设置 / 推流中）+ Camera2 预览 + MediaCodec 裸 H.264 over HTTP。
 *
 * 一级页：分辨率（运行时探测 4K/1080P/720P 等）、推流方式（USB / Wi-Fi）、
 *         画面方向（横屏 / 竖屏，手动锁定，不跟随设备方向）、推流地址卡片、电脑端操作弹窗。
 * 二级页：画面占满，只显示分辨率与推流方式。
 * UI 布局跟随设备方向自适应（横屏左右分栏 / 竖屏上下堆叠），输出画幅不受设备方向影响。
 */
public class MainActivity extends Activity implements SensorEventListener {
    private static final String TAG = "UsbWebcam";
    private static final String PREFS = "usbwebcam";
    private static final String EXTRA_AUTO_START = "auto_start";
    private static final String EXTRA_STREAM_MODE = "stream_mode";

    private static final int FPS = 30;
    private static final int PORT = 8080;
    private static final int CANVAS_W = 1920;
    private static final int CANVAS_H = 1080;

    private static final int BG = 0xFF141615;
    private static final int SURFACE = 0xFF1C1F1D;
    private static final int PREVIEW_BG = 0xFF232725;
    private static final int INK = 0xFFF2F3F0;
    private static final int INK2 = 0xFFA6ABA5;
    private static final int INK3 = 0xFF6E746E;
    private static final int LINE = 0xFF333936;
    private static final int ACCENT = 0xFF5DCAA5;
    private static final int ACCENT_SOFT = 0xFF1E3A31;
    private static final int CODE_BG = 0xFF161A18;

    private final List<Resolution> resolutions = new ArrayList<>();

    private int baseW = 1920;           // 当前档位的横屏尺寸
    private int baseH = 1080;
    private int sensorOrientation = 90; // 当前摄像头 sensor 方向，竖屏旋转依据
    private final List<CameraOption> cameras = new ArrayList<>();
    private String cameraId = "";
    private int cameraIndex = 0;
    private int videoWidth = 1920;      // 实际编码尺寸（竖屏时互换）
    private int videoHeight = 1080;
    private int videoBitrate = 8_000_000;
    private int resIndex = 0;
    private String streamMode = "usb";  // usb | wifi
    private boolean portraitOutput = false;
    private boolean orientationFallback = false;
    private boolean cropPortrait = false;
    private float gravityX, gravityY;
    private SensorManager sensorManager;
    private String phoneIp = "";
    private String streamUrl = "";

    // 根布局与两级页面
    private FrameLayout root;
    private LinearLayout setupView;
    private FrameLayout liveView;
    private LinearLayout setupRow;
    private FrameLayout previewPane;
    private ScrollView setupPane;
    private AspectSurfaceView preview;
    private AspectBox aspectBox;

    // 一级页控件
    private TextView orientValue, resResult, addrValue, ratioTag, statusLine;
    private TextView previewMeta, setupSub;
    private LinearLayout cameraRow;
    private Button[] resButtons, modeButtons, orientButtons, cameraButtons;
    private Button startButton, helpButton, addrCopyButton;
    // 二级页控件
    private TextView liveRes, liveMode;
    private Button endButton;
    private LinearLayout liveBar, liveResItem, liveModeItem;
    private View liveSpacer;

    private HandlerThread worker;
    private Handler handler;

    private CameraDevice cameraDevice;
    private CameraCaptureSession captureSession;
    private volatile MediaCodec encoder;
    private Surface encoderSurface;
    private H264Server server;
    private GlStreamer glStreamer;      // 仅竖屏使用：把横屏相机画面旋转成 9:16

    private volatile byte[] codecConfig;
    private volatile boolean running = false;
    private boolean wantRunning = false;
    private boolean surfaceReady = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                        | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
                        | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                        | WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD);

        worker = new HandlerThread("camera-worker");
        worker.start();
        handler = new Handler(worker.getLooper());

        sensorManager = (SensorManager) getSystemService(Context.SENSOR_SERVICE);
        Sensor accel = sensorManager != null
                ? sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) : null;
        if (accel != null) {
            sensorManager.registerListener(this, accel, SensorManager.SENSOR_DELAY_NORMAL);
        }

        loadCameras();
        loadResolutions();
        loadSettings();
        computeDerived();

        buildUi();
        setContentView(root);
        applyLayoutOrientation();
        refreshSetupUi();

        preview.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override
            public void surfaceCreated(SurfaceHolder holder) {
                surfaceReady = true;
                if (wantRunning) tryStart();
            }

            @Override
            public void surfaceChanged(SurfaceHolder holder, int format, int w, int h) {
            }

            @Override
            public void surfaceDestroyed(SurfaceHolder holder) {
                surfaceReady = false;
                stopAll();
            }
        });

        Intent intent = getIntent();
        if (intent != null) {
            String m = intent.getStringExtra(EXTRA_STREAM_MODE);
            if ("usb".equals(m) || "wifi".equals(m)) {
                streamMode = m;
                saveSettings();
                computeDerived();
                refreshSetupUi();
            }
            if (intent.getBooleanExtra(EXTRA_AUTO_START, false)) {
                wantRunning = true;
            }
        }

        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, 100);
        } else if (wantRunning) {
            root.postDelayed(this::autoStartWithOrientation, 300);
        }

        writeState();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        String m = intent.getStringExtra(EXTRA_STREAM_MODE);
        if ("usb".equals(m) || "wifi".equals(m)) {
            if (!m.equals(streamMode)) {
                streamMode = m;
                saveSettings();
                computeDerived();
                refreshSetupUi();
            }
        }
        if (intent.getBooleanExtra(EXTRA_AUTO_START, false)) {
            boolean wasRunning = running;
            wantRunning = true;
            if (wasRunning) stopAll();
            root.postDelayed(this::autoStartWithOrientation, 300);
        }
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        applyLayoutOrientation();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode != 100) return;
        if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
            if (cameras.isEmpty()) {
                loadCameras();
                if (!selectCamera(cameraId)) selectDefaultCamera();
                saveSettings();
                rebuildCameraButtons();
                refreshSetupUi();
            }
            if (wantRunning) {
                root.postDelayed(this::autoStartWithOrientation, 300);
            }
        } else {
            wantRunning = false;
            setStatus("相机权限被拒绝，无法预览和推流");
        }
    }

    // ---------- UI 构建 ----------

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private GradientDrawable box(int fill, int stroke, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        if (stroke != 0) d.setStroke(dp(1), stroke);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    private TextView text(String s, float sizeSp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sizeSp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return t;
    }

    private Button flatButton(String s) {
        Button b = new Button(this);
        b.setText(s);
        b.setTextSize(12f);
        b.setTextColor(INK2);
        b.setAllCaps(false);
        b.setPadding(dp(8), 0, dp(8), 0);
        b.setBackground(box(SURFACE, LINE, 7));
        return b;
    }

    private void setSelected(Button b, boolean on) {
        b.setBackground(box(on ? ACCENT_SOFT : SURFACE, on ? ACCENT : LINE, 7));
        b.setTextColor(on ? ACCENT : INK2);
    }

    private LinearLayout row(int gapDp) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setPadding(0, 0, 0, 0);
        return l;
    }

    private LinearLayout.LayoutParams lp(int w, int h, float weight) {
        return new LinearLayout.LayoutParams(w, h, weight);
    }

    private void buildUi() {
        root = new FrameLayout(this);
        root.setBackgroundColor(BG);

        /* ============ 一级：推流设置 ============ */
        setupView = new LinearLayout(this);
        setupView.setBackgroundColor(BG);
        setupRow = new LinearLayout(this);
        setupRow.setOrientation(LinearLayout.HORIZONTAL);

        // 左/上：输出画幅示意
        previewPane = new FrameLayout(this);
        previewPane.setBackgroundColor(PREVIEW_BG);
        aspectBox = new AspectBox(this);
        FrameLayout.LayoutParams boxLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        previewPane.addView(aspectBox, boxLp);
        ratioTag = text("输出 16:9", 11f, ACCENT, false);
        FrameLayout.LayoutParams tagLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.END);
        tagLp.setMargins(0, 0, dp(16), dp(14));
        previewPane.addView(ratioTag, tagLp);
        previewMeta = text("预览 · 后置主摄", 11f, INK2, false);
        FrameLayout.LayoutParams metaLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.START);
        metaLp.setMargins(dp(16), 0, 0, dp(14));
        previewPane.addView(previewMeta, metaLp);

        // 右/下：设置区（可滚动）
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(SURFACE);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout pane = new LinearLayout(this);
        pane.setOrientation(LinearLayout.VERTICAL);
        pane.setPadding(dp(18), dp(16), dp(18), dp(14));
        pane.setBackgroundColor(SURFACE);
        scroll.addView(pane, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        setupPane = scroll;

        TextView title = text("推流设置", 17f, INK, true);
        pane.addView(title);
        TextView sub = text("小米 15 Ultra · 后置主摄", 11f, INK3, false);
        LinearLayout.LayoutParams subLp = lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0);
        subLp.setMargins(0, dp(3), 0, dp(16));
        setupSub = sub;
        pane.addView(sub, subLp);

        // 摄像头（前置 / 后置各镜头）
        pane.addView(text("摄像头", 11f, INK2, false));
        cameraRow = row(0);
        cameraRow.setPadding(dp(3), dp(3), dp(3), dp(3));
        cameraRow.setBackground(box(BG, LINE, 8));
        LinearLayout.LayoutParams cameraRowLp = lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0);
        cameraRowLp.setMargins(0, dp(7), 0, dp(16));
        pane.addView(cameraRow, cameraRowLp);

        // 清晰度（三档）
        pane.addView(text("清晰度", 11f, INK2, false));
        LinearLayout resRow = row(0);
        resRow.setPadding(dp(3), dp(3), dp(3), dp(3));
        resRow.setBackground(box(BG, LINE, 8));
        resButtons = makeSegmented(resRow);
        LinearLayout.LayoutParams resRowLp = lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0);
        resRowLp.setMargins(0, dp(7), 0, dp(16));
        pane.addView(resRow, resRowLp);

        // 推流方式
        pane.addView(text("推流方式", 11f, INK2, false));
        LinearLayout modeRow = row(0);
        modeButtons = new Button[]{
                choiceButton("USB", "低延迟 · 需数据线"),
                choiceButton("Wi-Fi", "免线缆 · 同一网络")};
        for (Button b : modeButtons) {
            LinearLayout.LayoutParams p = lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            p.setMargins(dp(4), dp(7), dp(4), dp(16));
            modeRow.addView(b, p);
        }
        pane.addView(modeRow, lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0));

        // 画面方向
        LinearLayout orientHead = row(0);
        orientHead.addView(text("画面方向", 11f, INK2, false),
                lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        orientValue = text("横屏", 11f, ACCENT, false);
        orientHead.addView(orientValue, lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0));
        pane.addView(orientHead);
        LinearLayout orientRow = row(0);
        orientButtons = new Button[]{flatButton("横屏  16:9"), flatButton("竖屏  9:16")};
        for (int i = 0; i < orientButtons.length; i++) {
            LinearLayout.LayoutParams p = lp(0, dp(40), 1f);
            p.setMargins(dp(4), dp(7), dp(4), dp(16));
            orientRow.addView(orientButtons[i], p);
        }
        pane.addView(orientRow, lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0));

        // 分辨率：清晰度 × 画面方向的只读结果
        LinearLayout resInfo = new LinearLayout(this);
        resInfo.setOrientation(LinearLayout.VERTICAL);
        resInfo.setPadding(dp(11), dp(9), dp(11), dp(9));
        resInfo.setBackground(box(BG, LINE, 8));
        resInfo.addView(text("分辨率", 10f, INK2, false));
        resResult = text("", 16f, ACCENT, true);
        LinearLayout.LayoutParams resResultLp = lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0);
        resResultLp.setMargins(0, dp(2), 0, 0);
        resInfo.addView(resResult, resResultLp);
        resInfo.addView(text("由清晰度 × 画面方向决定", 9f, INK3, false));
        LinearLayout.LayoutParams resInfoLp = lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0);
        resInfoLp.setMargins(0, 0, 0, dp(16));
        pane.addView(resInfo, resInfoLp);

        // 推流地址卡片
        LinearLayout addrCard = new LinearLayout(this);
        addrCard.setOrientation(LinearLayout.VERTICAL);
        addrCard.setPadding(dp(11), dp(10), dp(11), dp(10));
        addrCard.setBackground(box(BG, LINE, 8));
        LinearLayout addrTop = row(0);
        addrTop.addView(text("推流地址 · 随设置生成", 10f, INK2, false),
                lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        helpButton = new Button(this);
        helpButton.setText("电脑端怎么操作 →");
        helpButton.setTextSize(10f);
        helpButton.setTextColor(ACCENT);
        helpButton.setAllCaps(false);
        helpButton.setPadding(0, 0, 0, 0);
        helpButton.setBackground(null);
        helpButton.setOnClickListener(v -> new GuideDialog(
                MainActivity.this, streamMode, streamUrl, phoneIp,
                videoWidth, videoHeight).show());
        addrTop.addView(helpButton, lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0));
        addrCard.addView(addrTop);
        LinearLayout addrRow = row(0);
        addrValue = text("", 10f, INK, false);
        addrValue.setTypeface(Typeface.MONOSPACE);
        addrValue.setSingleLine(false);
        addrRow.addView(addrValue, lp(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        addrCopyButton = flatButton("复制");
        addrCopyButton.setTextSize(10f);
        addrCopyButton.setMinHeight(0);
        addrCopyButton.setMinimumHeight(0);
        addrCopyButton.setPadding(dp(8), 0, dp(8), 0);
        addrCopyButton.setOnClickListener(v -> copyToClipboard(streamUrl, addrCopyButton));
        addrRow.addView(addrCopyButton, lp(ViewGroup.LayoutParams.WRAP_CONTENT, dp(24), 0));
        LinearLayout.LayoutParams addrRowLp = lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0);
        addrRowLp.setMargins(0, dp(6), 0, 0);
        addrCard.addView(addrRow, addrRowLp);
        pane.addView(addrCard, lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0));

        // 开始推流
        startButton = new Button(this);
        startButton.setText("开始推流");
        startButton.setTextSize(13f);
        startButton.setTextColor(Color.WHITE);
        startButton.setAllCaps(false);
        startButton.setBackground(box(ACCENT, 0, 8));
        LinearLayout.LayoutParams startLp = lp(ViewGroup.LayoutParams.MATCH_PARENT, dp(42), 0);
        startLp.setMargins(0, dp(10), 0, 0);
        startButton.setOnClickListener(v -> onStartClicked());
        pane.addView(startButton, startLp);

        statusLine = text("", 10f, INK3, false);
        LinearLayout.LayoutParams statusLp = lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0);
        statusLp.setMargins(0, dp(6), 0, 0);
        statusLine.setGravity(Gravity.CENTER);
        pane.addView(statusLine, statusLp);

        setupRow.addView(previewPane, lp(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.32f));
        setupRow.addView(setupPane, lp(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        setupView.addView(setupRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(setupView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        /* ============ 二级：推流中 ============ */
        liveView = new FrameLayout(this);
        liveView.setBackgroundColor(PREVIEW_BG);
        liveView.setVisibility(View.GONE);

        preview = new AspectSurfaceView(this);
        preview.getHolder().setFixedSize(videoWidth, videoHeight);
        liveView.addView(preview, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        liveBar = new LinearLayout(this);
        liveBar.setPadding(dp(16), dp(12), dp(16), dp(12));
        liveBar.setBackground(box(0xE61C1F1D, LINE, 12));

        liveRes = text("", 16f, INK, true);
        liveMode = text("", 16f, INK, true);
        liveResItem = hudItem(liveRes, "分辨率");
        liveModeItem = hudItem(liveMode, "推流方式");
        liveSpacer = new View(this);

        endButton = new Button(this);
        endButton.setText("结束推流");
        endButton.setTextSize(12f);
        endButton.setTextColor(Color.WHITE);
        endButton.setAllCaps(false);
        endButton.setGravity(Gravity.CENTER);
        endButton.setPadding(dp(18), 0, dp(18), 0);
        endButton.setBackground(box(ACCENT, 0, 9));
        endButton.setOnClickListener(v -> onStopClicked());

        liveBar.addView(liveResItem);
        liveBar.addView(liveModeItem);
        liveBar.addView(liveSpacer);
        liveBar.addView(endButton);
        liveView.addView(liveBar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM));

        root.addView(liveView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        wireSetupButtons();
        rebuildCameraButtons();
    }

    private LinearLayout hudItem(TextView value, String key) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.addView(value);
        TextView k = text(key, 10f, INK3, false);
        k.setLetterSpacing(0.08f);
        l.addView(k);
        return l;
    }

    private Button choiceButton(String title, String subText) {
        Button b = new Button(this);
        b.setText(title + "\n" + subText);
        b.setTextSize(11f);
        b.setTextColor(INK2);
        b.setAllCaps(false);
        b.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        b.setPadding(dp(10), dp(8), dp(10), dp(8));
        b.setBackground(box(SURFACE, LINE, 8));
        return b;
    }

    private Button[] makeSegmented(LinearLayout container) {
        int n = resolutions.size();
        Button[] arr = new Button[n];
        for (int i = 0; i < n; i++) {
            Button b = flatButton(resolutions.get(i).label());
            LinearLayout.LayoutParams p = lp(0, dp(32), 1f);
            p.setMargins(dp(2), 0, dp(2), 0);
            container.addView(b, p);
            arr[i] = b;
        }
        return arr;
    }

    private void wireSetupButtons() {
        for (int i = 0; i < resButtons.length; i++) {
            final int idx = i;
            resButtons[i].setOnClickListener(v -> {
                resIndex = idx;
                computeDerived();
                saveSettings();
                refreshSetupUi();
                setStatus("已选择 " + resolutions.get(idx).label());
            });
        }
        modeButtons[0].setOnClickListener(v -> {
            streamMode = "usb";
            saveSettings();
            computeDerived();
            refreshSetupUi();
        });
        modeButtons[1].setOnClickListener(v -> {
            streamMode = "wifi";
            saveSettings();
            computeDerived();
            refreshSetupUi();
        });
        orientButtons[0].setOnClickListener(v -> {
            portraitOutput = false;
            saveSettings();
            computeDerived();
            refreshSetupUi();
        });
        orientButtons[1].setOnClickListener(v -> {
            portraitOutput = true;
            saveSettings();
            computeDerived();
            refreshSetupUi();
        });
    }

    /** 摄像头选择按钮随枚举结果重建；权限授予后也可再次调用。 */
    private void rebuildCameraButtons() {
        if (cameraRow == null) return;
        cameraRow.removeAllViews();
        if (cameras.isEmpty()) {
            cameraButtons = new Button[0];
            TextView empty = text("未发现可用摄像头", 10f, INK3, false);
            empty.setGravity(Gravity.CENTER);
            cameraRow.addView(empty, lp(ViewGroup.LayoutParams.MATCH_PARENT, dp(34), 0));
            return;
        }
        cameraButtons = new Button[cameras.size()];
        for (int i = 0; i < cameras.size(); i++) {
            final int idx = i;
            Button b = flatButton(cameras.get(i).label);
            b.setTextSize(10f);
            b.setPadding(dp(2), 0, dp(2), 0);
            b.setOnClickListener(v -> {
                applyCamera(idx);
                saveSettings();
                computeDerived();
                refreshSetupUi();
                setStatus("已选择 " + cameras.get(idx).label);
            });
            LinearLayout.LayoutParams q = lp(0, dp(34), 1f);
            q.setMargins(dp(1), 0, dp(1), 0);
            cameraRow.addView(b, q);
            cameraButtons[i] = b;
        }
    }

    /** UI 布局跟随设备方向：横屏左右分栏，竖屏上下堆叠。输出画幅不受影响。 */
    private void applyLayoutOrientation() {
        if (setupRow == null) return;
        boolean land = getResources().getConfiguration().orientation
                == Configuration.ORIENTATION_LANDSCAPE;
        setupRow.setOrientation(land ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        LinearLayout.LayoutParams pp = (LinearLayout.LayoutParams) previewPane.getLayoutParams();
        LinearLayout.LayoutParams sp = (LinearLayout.LayoutParams) setupPane.getLayoutParams();
        if (land) {
            pp.width = 0;
            pp.height = ViewGroup.LayoutParams.MATCH_PARENT;
            pp.weight = 1.32f;
            sp.width = 0;
            sp.height = ViewGroup.LayoutParams.MATCH_PARENT;
            sp.weight = 1f;
        } else {
            pp.width = ViewGroup.LayoutParams.MATCH_PARENT;
            pp.height = 0;
            pp.weight = 0.92f;
            sp.width = ViewGroup.LayoutParams.MATCH_PARENT;
            sp.height = 0;
            sp.weight = 1.08f;
        }
        previewPane.setLayoutParams(pp);
        setupPane.setLayoutParams(sp);
        applyLiveBarLayout(land);
    }

    /** 二级页信息栏：竖屏放底部横向排列，横屏放右侧纵向排列。 */
    private void applyLiveBarLayout(boolean land) {
        if (liveBar == null) return;
        liveBar.setOrientation(land ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);

        LinearLayout.LayoutParams resLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        LinearLayout.LayoutParams modeLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        LinearLayout.LayoutParams endLp;
        FrameLayout.LayoutParams barLp;

        if (land) {
            resLp.setMargins(0, 0, 0, dp(12));
            modeLp.setMargins(0, 0, 0, dp(14));
            endLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(42));
            liveSpacer.setVisibility(View.GONE);
            barLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.END | Gravity.CENTER_VERTICAL);
            barLp.setMargins(0, 0, dp(16), 0);
        } else {
            resLp.setMargins(0, 0, dp(20), 0);
            modeLp.setMargins(0, 0, dp(20), 0);
            endLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(42));
            liveSpacer.setVisibility(View.VISIBLE);
            liveSpacer.setLayoutParams(new LinearLayout.LayoutParams(0, 0, 1f));
            barLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM);
            barLp.setMargins(dp(16), 0, dp(16), dp(16));
        }
        liveResItem.setLayoutParams(resLp);
        liveModeItem.setLayoutParams(modeLp);
        endButton.setLayoutParams(endLp);
        liveBar.setLayoutParams(barLp);
        liveBar.requestLayout();
    }

    private void refreshSetupUi() {
        resResult.setText(String.format(Locale.getDefault(), "%d × %d",
                videoWidth, videoHeight));
        orientValue.setText(portraitOutput ? "竖屏" : "横屏");
        ratioTag.setText("输出 " + (portraitOutput ? "9:16" : "16:9"));
        addrValue.setText(streamUrl);
        for (int i = 0; i < resButtons.length; i++) setSelected(resButtons[i], i == resIndex);
        setSelected(modeButtons[0], "usb".equals(streamMode));
        setSelected(modeButtons[1], "wifi".equals(streamMode));
        setSelected(orientButtons[0], !portraitOutput);
        setSelected(orientButtons[1], portraitOutput);
        if (cameraButtons != null) {
            for (int i = 0; i < cameraButtons.length; i++) {
                setSelected(cameraButtons[i], i == cameraIndex);
            }
        }
        String camLabel = currentCameraLabel();
        if (!camLabel.isEmpty()) {
            previewMeta.setText("预览 · " + camLabel);
            setupSub.setText("小米 15 Ultra · " + camLabel);
        }
        aspectBox.requestLayout();
        writeState();
    }

    private void setStatus(final String s) {
        runOnUiThread(() -> {
            if (statusLine != null) statusLine.setText(s);
            Log.i(TAG, s);
        });
    }

    private void copyToClipboard(String s, Button feedback) {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("stream-url", s));
            if (feedback != null) {
                final String old = feedback.getText().toString();
                feedback.setText("已复制");
                feedback.postDelayed(() -> feedback.setText(old), 1400);
            }
        } catch (Exception e) {
            Log.w(TAG, "clipboard failed", e);
        }
    }

    // ---------- 设置 / 分辨率 ----------

    private static final class Resolution {
        final int w;   // 横屏尺寸，w > h
        final int h;
        final int bitrate;

        Resolution(int w, int h, int bitrate) {
            this.w = w;
            this.h = h;
            this.bitrate = bitrate;
        }

        String name() {
            if (w >= 2560) return "2K";
            if (w >= 1920) return "全高清";
            return "高清";
        }

        String tag() {
            if (w >= 2560) return "1440P";
            if (w >= 1920) return "1080P";
            return "720P";
        }

        String label() {
            return name() + " " + tag();
        }

        String detail() {
            return String.format(Locale.getDefault(), "%d × %d  (%.1f Mbps)",
                    w, h, bitrate / 1_000_000.0);
        }
    }

    private static int bitrateFor(int w, int h) {
        long bits = (long) (w * h * FPS * 0.13);
        if (bits < 2_000_000L) bits = 2_000_000L;
        if (bits > 35_000_000L) bits = 35_000_000L;
        return (int) bits;
    }

    private static final class CameraOption {
        final String id;
        final int facing;
        final float eqFocal;      // 等效焦距（35mm），0 表示未知
        final int sensorOrientation;
        final Set<String> physicalIds;
        String label;

        CameraOption(String id, int facing, float eqFocal, int sensorOrientation,
                     Set<String> physicalIds) {
            this.id = id;
            this.facing = facing;
            this.eqFocal = eqFocal;
            this.sensorOrientation = sensorOrientation;
            this.physicalIds = physicalIds;
        }
    }

    /** 枚举前置 + 后置各物理镜头；后置优先用逻辑相机的 physicalCameraIds。 */
    private void loadCameras() {
        cameras.clear();
        try {
            CameraManager manager = (CameraManager) getSystemService(Context.CAMERA_SERVICE);
            List<String> publicIds = Arrays.asList(manager.getCameraIdList());
            List<CameraOption> backs = new ArrayList<>();
            List<CameraOption> logicalBacks = new ArrayList<>();
            List<CameraOption> fronts = new ArrayList<>();

            for (String id : publicIds) {
                CameraCharacteristics c = manager.getCameraCharacteristics(id);
                Integer facing = c.get(CameraCharacteristics.LENS_FACING);
                if (facing == null) continue;
                CameraOption o = buildCameraOption(manager, id, c, facing);
                if (o == null) continue;
                boolean logical = !o.physicalIds.isEmpty();
                if (facing == CameraCharacteristics.LENS_FACING_BACK) {
                    if (logical) logicalBacks.add(o); else backs.add(o);
                } else if (facing == CameraCharacteristics.LENS_FACING_FRONT) {
                    fronts.add(o);
                }
            }

            // 有些机型（如小米）不在 getCameraIdList 里暴露后摄物理镜头，
            // 但逻辑后摄的 getPhysicalCameraIds() 会列出它们，可尝试直接打开。
            if (backs.isEmpty() && !logicalBacks.isEmpty()) {
                List<CameraOption> physicalBacks = new ArrayList<>();
                Set<String> added = new HashSet<>();
                for (CameraOption logical : logicalBacks) {
                    for (String pid : logical.physicalIds) {
                        if (publicIds.contains(pid) || added.contains(pid)) continue;
                        try {
                            CameraCharacteristics pc = manager.getCameraCharacteristics(pid);
                            Integer pf = pc.get(CameraCharacteristics.LENS_FACING);
                            if (pf == null || pf != CameraCharacteristics.LENS_FACING_BACK) continue;
                            CameraOption po = buildCameraOption(manager, pid, pc, pf);
                            if (po != null) {
                                physicalBacks.add(po);
                                added.add(pid);
                            }
                        } catch (Exception e) {
                            Log.w(TAG, "physical camera " + pid + " not accessible", e);
                        }
                    }
                }
                backs.addAll(physicalBacks.isEmpty() ? logicalBacks : physicalBacks);
            }
            Collections.sort(backs, (a, b) -> Float.compare(
                    a.eqFocal > 0 ? a.eqFocal : 24f, b.eqFocal > 0 ? b.eqFocal : 24f));
            labelBackCameras(backs);

            // 只用一颗前置；优先有焦距信息的那颗
            if (!fronts.isEmpty()) {
                CameraOption front = fronts.get(0);
                for (CameraOption f : fronts) {
                    if (f.eqFocal > 0) { front = f; break; }
                }
                front.label = "前置";
                fronts.clear();
                fronts.add(front);
            }

            cameras.addAll(backs);
            cameras.addAll(fronts);
            Log.i(TAG, "cameras: " + cameras.size());
            for (CameraOption o : cameras) {
                Log.i(TAG, "  camera id=" + o.id + " label=" + o.label
                        + " facing=" + o.facing + " orient=" + o.sensorOrientation
                        + " eq=" + o.eqFocal);
            }
        } catch (Exception e) {
            Log.w(TAG, "enumerate cameras failed", e);
        }
    }

    private CameraOption buildCameraOption(CameraManager manager, String id,
                                           CameraCharacteristics c, int facing) {
        Integer so = c.get(CameraCharacteristics.SENSOR_ORIENTATION);
        int orient = so != null ? so
                : (facing == CameraCharacteristics.LENS_FACING_FRONT ? 270 : 90);
        float[] focal = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS);
        SizeF physical = c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE);
        float eq = 0f;
        if (focal != null && focal.length > 0 && physical != null
                && physical.getWidth() > 0 && physical.getHeight() > 0) {
            double diag = Math.hypot(physical.getWidth(), physical.getHeight());
            eq = (float) (focal[0] * 43.2666 / diag);
        }
        Set<String> physicalIds = new HashSet<>();
        if (Build.VERSION.SDK_INT >= 28) {
            try {
                Set<String> physicalSet = c.getPhysicalCameraIds();
                if (physicalSet != null) physicalIds.addAll(physicalSet);
            } catch (Exception ignored) {
            }
        }
        StreamConfigurationMap map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        Size[] sizes = map != null ? map.getOutputSizes(SurfaceTexture.class) : null;
        Log.i(TAG, "camera " + id + " facing=" + facing + " orient=" + orient
                + " eq=" + eq + " sizes=" + (sizes == null ? 0 : sizes.length)
                + " 720=" + hasSize(sizes, 1280, 720)
                + " 1080=" + hasSize(sizes, 1920, 1080)
                + " 1440=" + hasSize(sizes, 2560, 1440)
                + " physical=" + physicalIds);
        return new CameraOption(id, facing, eq, orient, physicalIds);
    }

    private static boolean hasSize(Size[] sizes, int w, int h) {
        if (sizes == null) return false;
        for (Size s : sizes) {
            if (s.getWidth() == w && s.getHeight() == h) return true;
        }
        return false;
    }

    /** 按等效焦距给后摄命名：超广角 / 主摄 / 长焦 Nx。 */
    private static void labelBackCameras(List<CameraOption> backs) {
        if (backs.isEmpty()) return;
        int mainIdx = 0;
        float best = Float.MAX_VALUE;
        for (int i = 0; i < backs.size(); i++) {
            float eq = backs.get(i).eqFocal > 0 ? backs.get(i).eqFocal : 24f;
            float d = Math.abs(eq - 24f);
            if (d < best) { best = d; mainIdx = i; }
        }
        float mainEq = backs.get(mainIdx).eqFocal > 0 ? backs.get(mainIdx).eqFocal : 24f;
        Set<String> used = new HashSet<>();
        for (int i = 0; i < backs.size(); i++) {
            CameraOption o = backs.get(i);
            float eq = o.eqFocal > 0 ? o.eqFocal : mainEq;
            String label;
            if (i == mainIdx) label = "主摄";
            else if (eq < mainEq * 0.85f) label = "超广角";
            else if (eq > mainEq * 1.5f) label = "长焦 " + Math.round(eq / mainEq) + "x";
            else label = "镜头 " + (i + 1);
            String unique = label;
            int n = 2;
            while (used.contains(unique)) unique = label + " " + (n++);
            o.label = unique;
            used.add(unique);
        }
    }

    private boolean selectCamera(String id) {
        if (id != null) {
            for (int i = 0; i < cameras.size(); i++) {
                if (cameras.get(i).id.equals(id)) {
                    applyCamera(i);
                    return true;
                }
            }
        }
        return false;
    }

    private void selectDefaultCamera() {
        if (cameras.isEmpty()) return;
        int idx = 0;
        for (int i = 0; i < cameras.size(); i++) {
            if ("主摄".equals(cameras.get(i).label)) { idx = i; break; }
        }
        applyCamera(idx);
    }

    private void applyCamera(int idx) {
        if (idx < 0 || idx >= cameras.size()) return;
        cameraIndex = idx;
        cameraId = cameras.get(idx).id;
        sensorOrientation = cameras.get(idx).sensorOrientation;
    }

    private String currentCameraLabel() {
        if (cameraIndex < 0 || cameraIndex >= cameras.size()) return "";
        return cameras.get(cameraIndex).label;
    }

    private void loadResolutions() {
        resolutions.clear();
        // 固定三档：高清 720P → 全高清 1080P → 2K 1440P（默认全高清）
        resolutions.add(new Resolution(1280, 720, bitrateFor(1280, 720)));
        resolutions.add(new Resolution(1920, 1080, bitrateFor(1920, 1080)));
        resolutions.add(new Resolution(2560, 1440, bitrateFor(2560, 1440)));
    }

    private void loadSettings() {
        SharedPreferences p = getSharedPreferences(PREFS, MODE_PRIVATE);
        baseW = p.getInt("width", 1920);
        baseH = p.getInt("height", 1080);
        streamMode = p.getString("mode", "usb");
        portraitOutput = p.getBoolean("portrait", false);
        String savedCam = p.getString("camera_id", "");
        if (!selectCamera(savedCam)) selectDefaultCamera();
        resIndex = 1;  // 默认全高清 1080P
        for (int i = 0; i < resolutions.size(); i++) {
            if (resolutions.get(i).w == baseW && resolutions.get(i).h == baseH) {
                resIndex = i;
                break;
            }
        }
        Resolution r = resolutions.get(resIndex);
        baseW = r.w;
        baseH = r.h;
    }

    private void saveSettings() {
        Resolution r = resolutions.get(resIndex);
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putInt("width", r.w)
                .putInt("height", r.h)
                .putString("mode", streamMode)
                .putString("camera_id", cameraId)
                .putBoolean("portrait", portraitOutput)
                .apply();
    }

    /** 由档位 + 画面方向推导实际编码尺寸、码率、手机 IP 与 Mac 端 URL。 */
    private void computeDerived() {
        Resolution r = resolutions.get(resIndex);
        baseW = r.w;
        baseH = r.h;
        videoBitrate = r.bitrate;
        orientationFallback = false;

        if (portraitOutput) {
            // 相机仍以横屏尺寸采集，再由 GlStreamer 旋转成 9:16 编码，避免依赖 HAL 的竖屏尺寸
            videoWidth = r.h;
            videoHeight = r.w;
        } else {
            videoWidth = r.w;
            videoHeight = r.h;
        }

        phoneIp = findWifiIp();
        if ("wifi".equals(streamMode)) {
            streamUrl = phoneIp.isEmpty()
                    ? "http://<手机IP>:" + PORT + "/live.h264"
                    : "http://" + phoneIp + ":" + PORT + "/live.h264";
        } else {
            streamUrl = "http://127.0.0.1:18080/live.h264";
        }
        if (preview != null) {
            preview.getHolder().setFixedSize(videoWidth, videoHeight);
            preview.requestLayout();
        }
    }

    private static String findWifiIp() {
        try {
            Enumeration<NetworkInterface> nis = NetworkInterface.getNetworkInterfaces();
            while (nis != null && nis.hasMoreElements()) {
                NetworkInterface ni = nis.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                String name = ni.getName().toLowerCase(Locale.ROOT);
                if (!name.startsWith("wlan") && !name.startsWith("wifi")
                        && !name.startsWith("eth")) continue;
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (a instanceof Inet4Address && !a.isLoopbackAddress()) {
                        return a.getHostAddress();
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return "";
    }

    /** 写状态文件供 Mac 端脚本读取，避免两边手工对齐 URL / 分辨率 / 模式。 */
    private void writeState() {
        try {
            JSONObject o = new JSONObject();
            o.put("pkg", getPackageName());
            o.put("mode", streamMode);
            o.put("url", streamUrl);
            o.put("width", videoWidth);
            o.put("height", videoHeight);
            o.put("portrait", portraitOutput);
            o.put("fallback", orientationFallback);
            o.put("ip", phoneIp);
            o.put("port", PORT);
            o.put("running", running);
            o.put("bitrate", videoBitrate);
            o.put("camera_id", cameraId);
            o.put("camera", currentCameraLabel());
            byte[] data = o.toString().getBytes(StandardCharsets.UTF_8);
            // 内部目录：脚本可用 run-as 读；外部目录：adb shell cat 直接可读
            writeOne(getFilesDir(), data);
            File ext = getExternalFilesDir(null);
            if (ext != null) writeOne(ext, data);
        } catch (Exception e) {
            Log.w(TAG, "writeState failed", e);
        }
    }

    private static void writeOne(File dir, byte[] data) throws Exception {
        File tmp = new File(dir, "stream_state.json.tmp");
        try (FileOutputStream fos = new FileOutputStream(tmp)) {
            fos.write(data);
        }
        File dst = new File(dir, "stream_state.json");
        if (!tmp.renameTo(dst)) {
            //noinspection ResultOfMethodCallIgnored
            dst.delete();
            //noinspection ResultOfMethodCallIgnored
            tmp.renameTo(dst);
        }
    }

    // ---------- 两级页面切换 / 开始停止 ----------

    private void showSetup() {
        liveView.setVisibility(View.GONE);
        setupView.setVisibility(View.VISIBLE);
    }

    private void showLive() {
        liveRes.setText(String.format(Locale.getDefault(), "%d × %d",
                videoWidth, videoHeight));
        liveMode.setText("usb".equals(streamMode) ? "USB" : "Wi-Fi");
        setupView.setVisibility(View.GONE);
        liveView.setVisibility(View.VISIBLE);
    }

    /** 开始推流前检查当前设置是否具备推流条件，避免 OBS 端黑屏。 */
    private boolean checkPrerequisites() {
        if ("usb".equals(streamMode)) {
            if (!isUsbConnected()) {
                String msg = "未检测到 USB 连接：请插好数据线并确保 USB 调试已授权";
                setStatus(msg);
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
                return false;
            }
        } else {
            phoneIp = findWifiIp();
            if (phoneIp.isEmpty()) {
                String msg = "未连接 Wi-Fi：请连上与电脑相同的网络";
                setStatus(msg);
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
                return false;
            }
            computeDerived();
            refreshSetupUi();
        }
        if (resolutions.isEmpty()) {
            setStatus("没有可用分辨率，请检查相机权限后重试");
            return false;
        }
        return true;
    }

    /**
     * 判断是否插着 USB 数据线并连接电脑。
     * 优先读系统 USB 状态广播（CONNECTED/CONFIGURED），部分机型接电脑时电池只会
     * 报告 AC 供电，不能只看 BATTERY_PLUGGED_USB，所以两者都作为兜底。
     */
    private boolean isUsbConnected() {
        try {
            Intent usb = registerReceiver(null,
                    new IntentFilter("android.hardware.usb.action.USB_STATE"));
            if (usb != null) {
                boolean connected = usb.getBooleanExtra("connected", false);
                boolean configured = usb.getBooleanExtra("configured", false);
                Log.i(TAG, "USB_STATE connected=" + connected + " configured=" + configured);
                if (connected) return true;
            }
        } catch (Exception e) {
            Log.w(TAG, "usb broadcast check failed", e);
        }
        try {
            Intent battery = registerReceiver(null,
                    new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (battery == null) return false;
            int plugged = battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
            return plugged == BatteryManager.BATTERY_PLUGGED_USB;
        } catch (Exception e) {
            Log.w(TAG, "battery check failed", e);
            return false;
        }
    }

    /** 按所选输出方向锁定屏幕；手机横放却选竖屏时改用居中裁切，避免画面转 90°。 */
    private void applyStartOrientation() {
        int rotation = getWindowManager().getDefaultDisplay().getRotation();
        boolean physicalLandscape = isPhysicallyLandscape(rotation);
        cropPortrait = portraitOutput && physicalLandscape;
        Log.i(TAG, "start orientation: displayRotation=" + rotation
                + " gravity=(" + gravityX + "," + gravityY + ")"
                + " portrait=" + portraitOutput + " crop=" + cropPortrait);
        setRequestedOrientation(portraitOutput
                ? ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                : ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
    }

    /**
     * 判断手机是否横放。优先用重力方向，系统关闭自动旋转时也有效；
     * 手机平放（重力接近 0）时退回 displayRotation。
     */
    private boolean isPhysicallyLandscape(int displayRotation) {
        float ax = Math.abs(gravityX);
        float ay = Math.abs(gravityY);
        if (Math.max(ax, ay) > 2.0f) return ax > ay;
        return displayRotation == Surface.ROTATION_90
                || displayRotation == Surface.ROTATION_270;
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        if (event.sensor.getType() == Sensor.TYPE_ACCELEROMETER) {
            gravityX = event.values[0];
            gravityY = event.values[1];
        }
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {
    }

    /** auto_start 时等一小会儿再锁定方向，让加速度计拿到当前手持方向。 */
    private void autoStartWithOrientation() {
        if (!wantRunning) return;
        applyStartOrientation();
        showLive();
        if (surfaceReady) tryStart();
    }

    private void onStartClicked() {
        if (!checkPrerequisites()) return;
        if (checkSelfPermission(Manifest.permission.CAMERA)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, 100);
            wantRunning = true;
            return;
        }
        wantRunning = true;
        applyStartOrientation();
        setStatus("正在启动…");
        showLive();
        if (surfaceReady) tryStart();
    }

    private void onStopClicked() {
        wantRunning = false;
        stopAll();
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        showSetup();
        setStatus("已停止 · 设置好后点「开始推流」");
    }

    private synchronized void tryStart() {
        if (running || !wantRunning || !surfaceReady) return;
        if (checkSelfPermission(Manifest.permission.CAMERA)
                != PackageManager.PERMISSION_GRANTED) return;
        running = true;
        writeState();
        handler.post(this::startAll);
    }

    private void startAll() {
        try {
            codecConfig = null;
            server = new H264Server(PORT);
            startEncoder();
            server.setKeyFrameRequester(this::requestKeyFrame);
            if (portraitOutput) {
                // 相机输出横屏画面 → GL 旋转 → 竖屏编码器
                glStreamer = new GlStreamer(baseW, baseH, videoWidth, videoHeight,
                        cropPortrait ? 0 : sensorOrientation, cropPortrait,
                        encoderSurface, handler);
                Surface previewSurface = preview.getHolder().getSurface();
                if (previewSurface != null && previewSurface.isValid()) {
                    glStreamer.setPreviewSurface(previewSurface);
                }
            }
            openCamera();
            setStatus("H.264 " + videoWidth + "x" + videoHeight
                    + "@30 · " + ("usb".equals(streamMode) ? "USB" : "Wi-Fi")
                    + " · " + streamUrl);
        } catch (Exception e) {
            Log.e(TAG, "startAll failed", e);
            failStart("启动失败: " + e.getMessage());
        }
    }

    private void failStart(String message) {
        stopAll();
        wantRunning = false;
        writeState();
        runOnUiThread(() -> {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
            showSetup();
            setStatus(message);
            Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show();
        });
    }

    /** 新客户端接入时请求一个关键帧，避免等 1 秒的 I 帧间隔。 */
    private void requestKeyFrame() {
        MediaCodec enc = encoder;
        if (enc == null) return;
        try {
            Bundle params = new Bundle();
            params.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0);
            enc.setParameters(params);
        } catch (Exception e) {
            Log.w(TAG, "request sync frame failed", e);
        }
    }

    private void startEncoder() throws Exception {
        MediaFormat format = MediaFormat.createVideoFormat(
                MediaFormat.MIMETYPE_VIDEO_AVC, videoWidth, videoHeight);
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
        format.setInteger(MediaFormat.KEY_BIT_RATE, videoBitrate);
        format.setInteger(MediaFormat.KEY_FRAME_RATE, FPS);
        format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
        format.setInteger(MediaFormat.KEY_BITRATE_MODE,
                MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR);
        // 直播低延迟：不要 B 帧（会引入重排缓冲），让编码器优先实时。
        format.setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0);
        format.setInteger(MediaFormat.KEY_PRIORITY, 0);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            format.setInteger(MediaFormat.KEY_LATENCY, 1);
        }

        encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
        encoder.setCallback(new MediaCodec.Callback() {
            @Override
            public void onInputBufferAvailable(MediaCodec mc, int index) {
            }

            @Override
            public void onOutputBufferAvailable(MediaCodec mc, int index,
                                               MediaCodec.BufferInfo info) {
                try {
                    ByteBuffer buffer = mc.getOutputBuffer(index);
                    if (buffer != null && info.size > 0) {
                        buffer.position(info.offset);
                        buffer.limit(info.offset + info.size);
                        byte[] data = new byte[info.size];
                        buffer.get(data);
                        boolean isConfig = (info.flags
                                & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0;
                        boolean isKeyFrame = (info.flags
                                & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0;
                        H264Server s = server;
                        if (isConfig) {
                            codecConfig = data;
                            if (s != null) s.setCodecConfig(data);
                        } else if (s != null) {
                            byte[] config = codecConfig;
                            if (isKeyFrame && config != null) s.offer(config);
                            s.offer(data);
                        }
                    }
                } catch (Exception e) {
                    Log.e(TAG, "onOutputBufferAvailable", e);
                } finally {
                    try {
                        mc.releaseOutputBuffer(index, false);
                    } catch (Exception ignored) {
                    }
                }
            }

            @Override
            public void onError(MediaCodec mc, MediaCodec.CodecException e) {
                Log.e(TAG, "codec error", e);
                failStart("编码器错误: " + e.getMessage());
            }

            @Override
            public void onOutputFormatChanged(MediaCodec mc, MediaFormat format) {
            }
        }, handler);

        encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        encoderSurface = encoder.createInputSurface();
        encoder.start();
    }

    private void openCamera() throws CameraAccessException {
        CameraManager manager = (CameraManager) getSystemService(Context.CAMERA_SERVICE);
        String targetId = cameraId;
        if (targetId == null || targetId.isEmpty()) targetId = pickBackCamera(manager);
        if (targetId == null) {
            failStart("找不到可用摄像头");
            return;
        }
        final String openedId = targetId;
        Log.i(TAG, "openCamera id=" + openedId);
        manager.openCamera(openedId, new CameraDevice.StateCallback() {
            @Override
            public void onOpened(CameraDevice device) {
                cameraDevice = device;
                try {
                    createSession();
                } catch (Exception e) {
                    Log.e(TAG, "createSession", e);
                    failStart("相机会话创建失败: " + e.getMessage());
                }
            }

            @Override
            public void onDisconnected(CameraDevice device) {
                Log.w(TAG, "camera disconnected");
            }

            @Override
            public void onError(CameraDevice device, int error) {
                failStart("相机错误 code=" + error);
            }
        }, handler);
    }

    private String pickBackCamera(CameraManager manager) throws CameraAccessException {
        String[] ids = manager.getCameraIdList();
        for (String id : ids) {
            CameraCharacteristics c = manager.getCameraCharacteristics(id);
            Integer facing = c.get(CameraCharacteristics.LENS_FACING);
            if (facing != null && facing == CameraCharacteristics.LENS_FACING_BACK) return id;
        }
        return ids.length > 0 ? ids[0] : null;
    }

    private void createSession() throws CameraAccessException {
        final Surface previewSurface = preview.getHolder().getSurface();
        // 竖屏走 GL：相机只输出到 SurfaceTexture（横屏尺寸），预览与编码由 GL 旋转后绘制
        List<Surface> targets = glStreamer != null
                ? Collections.singletonList(glStreamer.getCameraSurface())
                : Arrays.asList(previewSurface, encoderSurface);
        cameraDevice.createCaptureSession(
                targets,
                new CameraCaptureSession.StateCallback() {
                    @Override
                    public void onConfigured(CameraCaptureSession session) {
                        captureSession = session;
                        try {
                            CaptureRequest.Builder builder = cameraDevice.createCaptureRequest(
                                    CameraDevice.TEMPLATE_RECORD);
                            if (glStreamer != null) {
                                builder.addTarget(glStreamer.getCameraSurface());
                            } else {
                                builder.addTarget(previewSurface);
                                builder.addTarget(encoderSurface);
                            }
                            builder.set(CaptureRequest.CONTROL_MODE,
                                    CameraMetadata.CONTROL_MODE_AUTO);
                            builder.set(CaptureRequest.CONTROL_AF_MODE,
                                    CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO);
                            session.setRepeatingRequest(builder.build(), null, handler);
                        } catch (Exception e) {
                            Log.e(TAG, "setRepeatingRequest", e);
                            failStart("预览请求失败: " + e.getMessage());
                        }
                    }

                    @Override
                    public void onConfigureFailed(CameraCaptureSession session) {
                        failStart("相机会话配置失败：设备不支持 "
                                + videoWidth + "x" + videoHeight + "，请换一档分辨率或改回横屏");
                    }
                }, handler);
    }

    private synchronized void stopAll() {
        running = false;
        codecConfig = null;
        if (captureSession != null) {
            try { captureSession.close(); } catch (Exception ignored) {}
            captureSession = null;
        }
        if (cameraDevice != null) {
            try { cameraDevice.close(); } catch (Exception ignored) {}
            cameraDevice = null;
        }
        if (glStreamer != null) {
            glStreamer.release();
            glStreamer = null;
        }
        if (encoder != null) {
            try { encoder.stop(); encoder.release(); } catch (Exception ignored) {}
            encoder = null;
        }
        encoderSurface = null;
        if (server != null) {
            server.close();
            server = null;
        }
        writeState();
    }

    /** 按视频宽高比测量，居中留黑边，绝不拉伸。 */
    private final class AspectSurfaceView extends SurfaceView {
        AspectSurfaceView(Context context) {
            super(context);
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int maxW = View.MeasureSpec.getSize(widthMeasureSpec);
            int maxH = View.MeasureSpec.getSize(heightMeasureSpec);
            if (maxW <= 0 || maxH <= 0 || videoWidth <= 0 || videoHeight <= 0) {
                super.onMeasure(widthMeasureSpec, heightMeasureSpec);
                return;
            }
            double ratio = (double) videoWidth / videoHeight;
            int w, h;
            if ((double) maxW / maxH > ratio) {
                h = maxH;
                w = (int) (h * ratio + 0.5);
            } else {
                w = maxW;
                h = (int) (w / ratio + 0.5);
            }
            setMeasuredDimension(w, h);
        }
    }

    /** 一级页的输出画幅示意框，按当前设置比例测量。 */
    private final class AspectBox extends View {
        AspectBox(Context context) {
            super(context);
            setBackground(box(Color.TRANSPARENT, ACCENT, 2));
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int maxW = View.MeasureSpec.getSize(widthMeasureSpec);
            int maxH = View.MeasureSpec.getSize(heightMeasureSpec);
            double ratio = (double) videoWidth / videoHeight;
            int w, h;
            if (maxW <= 0 || maxH <= 0) {
                super.onMeasure(widthMeasureSpec, heightMeasureSpec);
                return;
            }
            // 占父容器约 72%，按视频比例
            double targetH = maxH * 0.72;
            if ((double) maxW / maxH > ratio) {
                h = (int) targetH;
                w = (int) (h * ratio + 0.5);
            } else {
                w = (int) (maxW * 0.72);
                h = (int) (w / ratio + 0.5);
            }
            setMeasuredDimension(w, h);
        }
    }

    @Override
    protected void onDestroy() {
        if (sensorManager != null) sensorManager.unregisterListener(this);
        wantRunning = false;
        stopAll();
        if (worker != null) worker.quitSafely();
        super.onDestroy();
    }
}
