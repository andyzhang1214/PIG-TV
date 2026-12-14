package com.pigtv.ui.dialog;

import android.content.Context;
import android.view.View;
import android.widget.TextView;

import androidx.annotation.NonNull;

import com.pigtv.R;

/**
 * 「上次启动崩溃了」回看窗口。
 * <p>
 * 存在的理由：TV 端崩溃日志只写进 Download/PTV-崩溃日志.txt，用户不会去翻，
 * 于是每次闪退都只能口头描述「点一下就退了」，排查全靠猜。手机版早就有这个弹窗，
 * 电视这边一直没有 —— 现在补齐。
 * <p>
 * 只负责展示，不改文件、不上报。读完即改名由 {@code CrashHandler.consumeLast} 做，
 * 所以同一次崩溃不会每次开机都弹。
 */
public class CrashDialog extends BaseDialog {

    public CrashDialog(@NonNull Context context, String report) {
        super(context);
        setContentView(R.layout.dialog_crash);
        setCanceledOnTouchOutside(false);
        setCancelable(true);

        TextView text = findViewById(R.id.crashText);
        final TextView ok = findViewById(R.id.okBtn);
        // 报告可能很长，但一屏塞 8KB 文本对 TV 的 TextView 已经是上限了，
        // 再长就把最关键的堆栈头挤没，这里保留前 8000 字符
        String body = report == null ? "" : report;
        if (body.length() > 8000) body = body.substring(0, 8000) + "\n...(已截断)";
        text.setText(body);

        // 遥控器：弹出即把焦点给「知道了」，否则方向键和 OK 都不响应
        setOnShowListener(d -> ok.requestFocus());
        ok.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismiss();
            }
        });
    }
}
