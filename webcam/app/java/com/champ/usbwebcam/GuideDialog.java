package com.champ.usbwebcam;

import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** 一级页「电脑端怎么操作」弹窗：按 USB / Wi-Fi 分步骤给出地址、命令与选择项。 */
public class GuideDialog extends Dialog {

    private static final int SURFACE = 0xFF1C1F1D;
    private static final int INK = 0xFFF2F3F0;
    private static final int INK2 = 0xFFA6ABA5;
    private static final int INK3 = 0xFF6E746E;
    private static final int LINE = 0xFF333936;
    private static final int ACCENT = 0xFF5DCAA5;
    private static final int CODE_BG = 0xFF161A18;

    private static final class Step {
        final String title;
        final String desc;
        final String code;

        Step(String title, String desc, String code) {
            this.title = title;
            this.desc = desc;
            this.code = code;
        }
    }

    private final String mode;
    private final String url;
    private final String ip;
    private final int width;
    private final int height;

    public GuideDialog(Context context, String mode, String url, String ip,
                       int width, int height) {
        super(context);
        this.mode = mode;
        this.url = url;
        this.ip = ip;
        this.width = width;
        this.height = height;
    }

    private int dp(float v) {
        return (int) (v * getContext().getResources().getDisplayMetrics().density + 0.5f);
    }

    private GradientDrawable box(int fill, int stroke) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        if (stroke != 0) d.setStroke(dp(1), stroke);
        d.setCornerRadius(dp(8));
        return d;
    }

    private TextView tv(String s, float size, int color, boolean bold) {
        TextView t = new TextView(getContext());
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return t;
    }

    private Step[] steps() {
        String ext = "系统设置 → 通用 → 登录项与扩展\n→ 相机扩展 → OBS Virtual Camera";
        if ("wifi".equals(mode)) {
            return new Step[]{
                    new Step("确认同一网络",
                            "手机和 Mac 连同一个 Wi-Fi。手机 IP 以 App 显示的地址为准；不需要 adb、不需要数据线。",
                            "手机 IP：" + (ip.isEmpty() ? "见 App 地址卡片" : ip) + "\n端口：8080"),
                    new Step("填写媒体源地址",
                            "OBS → 来源 + → 媒体源 → 取消「本地文件」，输入格式填 h264，地址填下面这行。",
                            url + "\ninput_format: h264"),
                    new Step("启动虚拟摄像头",
                            "OBS 工具栏点「启动虚拟摄像头」。相机扩展需已在系统设置里批准一次。",
                            ext),
                    new Step("选择摄像头",
                            "FaceTime / 腾讯会议 / Zoom 里选它；已经打开的应用要退出重开才会刷新设备列表。",
                            "OBS Virtual Camera")
            };
        }
        return new Step[]{
                new Step("建立 USB 转发",
                        "Mac 上执行一次；重新插线后要重跑。也可以直接跑一键脚本，它会一并建转发并启动 OBS。",
                        "adb forward tcp:18080 tcp:8080\n# 或\n./start-usb-webcam.sh"),
                new Step("填写媒体源地址",
                        "OBS → 来源 + → 媒体源 → 取消「本地文件」，输入格式填 h264，地址填下面这行。",
                        url + "\ninput_format: h264"),
                new Step("启动虚拟摄像头",
                        "OBS 工具栏点「启动虚拟摄像头」。相机扩展需已在系统设置里批准一次。",
                        ext),
                new Step("选择摄像头",
                        "FaceTime / 腾讯会议 / Zoom 里选它；已经打开的应用要退出重开才会刷新设备列表。",
                        "OBS Virtual Camera")
        };
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);

        ScrollView scroll = new ScrollView(getContext());
        scroll.setBackgroundColor(SURFACE);
        scroll.setVerticalScrollBarEnabled(false);

        LinearLayout pane = new LinearLayout(getContext());
        pane.setOrientation(LinearLayout.VERTICAL);
        pane.setPadding(dp(18), dp(18), dp(18), dp(14));

        pane.addView(tv("电脑端怎么操作", 16f, INK, true));
        TextView badge = tv(("wifi".equals(mode) ? "Wi-Fi · 同一网络" : "USB · 本机回环")
                + "  ·  " + width + " × " + height, 10f, ACCENT, false);
        LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        badgeLp.setMargins(0, dp(5), 0, dp(5));
        pane.addView(badge, badgeLp);
        TextView urlView = tv(url, 10f, INK2, false);
        urlView.setTypeface(Typeface.MONOSPACE);
        LinearLayout.LayoutParams urlLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        urlLp.setMargins(0, 0, 0, dp(14));
        pane.addView(urlView, urlLp);

        Step[] steps = steps();
        for (int i = 0; i < steps.length; i++) {
            pane.addView(buildStep(steps[i], i + 1));
        }

        TextView foot = tv("只传画面，声音用 Mac 上的麦克风 · OBS 需保持运行 · 已打开的视频应用要退出重开",
                10f, INK3, false);
        LinearLayout.LayoutParams footLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        footLp.setMargins(0, dp(12), 0, dp(12));
        pane.addView(foot, footLp);

        Button close = new Button(getContext());
        close.setText("知道了");
        close.setTextSize(13f);
        close.setTextColor(0xFFFFFFFF);
        close.setAllCaps(false);
        GradientDrawable cb = new GradientDrawable();
        cb.setColor(ACCENT);
        cb.setCornerRadius(dp(8));
        close.setBackground(cb);
        close.setOnClickListener(v -> dismiss());
        pane.addView(close, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(42)));

        scroll.addView(pane, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(scroll);

        Window w = getWindow();
        if (w != null) {
            w.setLayout(WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.WRAP_CONTENT);
            w.setBackgroundDrawable(box(SURFACE, LINE));
        }
    }

    private View buildStep(Step step, int no) {
        LinearLayout card = new LinearLayout(getContext());
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(11), dp(10), dp(11), dp(10));
        card.setBackground(box(SURFACE, LINE));
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.setMargins(0, 0, 0, dp(9));

        LinearLayout top = new LinearLayout(getContext());
        top.setOrientation(LinearLayout.HORIZONTAL);
        TextView num = tv(String.format("0%d", no), 10f, ACCENT, false);
        num.setTypeface(Typeface.MONOSPACE);
        top.addView(num);
        TextView title = tv(step.title, 11f, INK, true);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        titleLp.setMargins(dp(8), 0, 0, 0);
        top.addView(title, titleLp);
        card.addView(top);

        TextView desc = tv(step.desc, 10f, INK2, false);
        LinearLayout.LayoutParams descLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        descLp.setMargins(0, dp(5), 0, dp(7));
        card.addView(desc, descLp);

        TextView code = tv(step.code, 10f, INK, false);
        code.setTypeface(Typeface.MONOSPACE);
        code.setPadding(dp(9), dp(8), dp(9), dp(8));
        code.setBackground(box(CODE_BG, LINE));
        card.addView(code, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        Button copy = new Button(getContext());
        copy.setText("复制");
        copy.setTextSize(10f);
        copy.setTextColor(INK2);
        copy.setAllCaps(false);
        copy.setPadding(dp(9), 0, dp(9), 0);
        copy.setBackground(box(SURFACE, LINE));
        final String payload = step.code;
        copy.setOnClickListener(v -> {
            try {
                ClipboardManager cm = (ClipboardManager)
                        getContext().getSystemService(Context.CLIPBOARD_SERVICE);
                cm.setPrimaryClip(ClipData.newPlainText("guide", payload));
                copy.setText("已复制");
                copy.postDelayed(() -> copy.setText("复制"), 1400);
            } catch (Exception ignored) {
            }
        });
        LinearLayout.LayoutParams copyLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(26));
        copyLp.gravity = Gravity.END;
        copyLp.setMargins(0, dp(6), 0, 0);
        card.addView(copy, copyLp);

        card.setLayoutParams(cardLp);
        return card;
    }
}
