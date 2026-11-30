package com.microui.zigeditor;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Typeface;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * 内置开发文档：按项目类型展示应用（ui.zig / JNI）或游戏（game.zig / SDL）接口。
 * 每张卡片给一句通俗说明、示例代码；点「详情」弹窗看完整参数与注意事项。
 * 入口在编辑页侧滑栏，不依赖网络和外部文件。
 */
public class DocsActivity extends ThemedActivity {

    // 配色随应用主题切换，在 onCreate 里初始化
    private int BG, CARD, CODE_BG, ACCENT, TEXT, DESC, EFFECT, CODE_TEXT;
    private int C_COMMENT, C_STRING, C_KEYWORD, C_NUMBER, C_FUNC;

    private void initPalette() {
        boolean dark = ThemeSettings.isDark(this);
        BG = ThemeSettings.color(this, R.attr.palette_surface);
        CARD = ThemeSettings.color(this, R.attr.palette_surface_container);
        ACCENT = ThemeSettings.color(this, R.attr.palette_primary);
        TEXT = ThemeSettings.color(this, R.attr.palette_on_surface);
        DESC = ThemeSettings.color(this, R.attr.palette_on_surface_variant);
        CODE_BG = dark ? 0xFF111111 : 0xFFF3F3FA;
        CODE_TEXT = dark ? 0xFFD4D4D4 : 0xFF1F1F1F;
        EFFECT = dark ? 0xFF9CDCFE : 0xFF001080;
        C_COMMENT = dark ? 0xFF6A9955 : 0xFF008000;
        C_STRING = dark ? 0xFFCE9178 : 0xFFA31515;
        C_KEYWORD = dark ? 0xFF569CD6 : 0xFF0000FF;
        C_NUMBER = dark ? 0xFFB5CEA8 : 0xFF098658;
        C_FUNC = dark ? 0xFFDCDCAA : 0xFF795E26;
    }

    private static final class Doc {
        final String group, title, desc, effect, detail, code;
        Doc(String group, String title, String desc, String effect, String detail, String code) {
            this.group = group; this.title = title; this.desc = desc;
            this.effect = effect; this.detail = detail; this.code = code;
        }
    }

    // ==================================================================== 应用项目
    // 应用项目用 Zig 生成绘制指令，由 Java View 在 Canvas 上执行；文档只讲 ui.zig 的公开接口。

    private static final Doc[] APP_DOCS = {
        new Doc("入门",
            "onFrame",
            "每次界面重绘调用一次。",
            "在这里重建整页界面；点击、尺寸变化等会触发重绘。",
            "参数：fn onFrame(u: *ui.Ui) void\n返回：无\n\n"
            + "用法要点：\n"
            + "1. 界面状态（计数、开关）存模块级变量，每帧读取后重新绘制。\n"
            + "2. u.width / u.height 是当前可用区域，单位 dp。\n"
            + "3. 不需要手动清屏，框架会先铺一层 ui.bg 背景。\n"
            + "4. 入口和 JNI 在 core/entry.zig，一般不用改。",
            "pub fn onFrame(u: *ui.Ui) void {\n"
            + "    if (u.button(\"点我\")) taps += 1;\n"
            + "}"),

        new Doc("布局",
            "flow / gap",
            "流式布局的起点与空隙。",
            "后续 title / caption / button 从 flow 指定的 y 自动往下排。",
            "参数：flow(top: i32)、gap(dp: i32)\n返回：无\n\n"
            + "用法要点：\n"
            + "1. 标题、说明、按钮都会水平居中，宽度不用自己算。\n"
            + "2. 想整块居中：flow(u.height / 2 - 62) 再往下排即可。\n"
            + "3. gap 只是把光标下移，不绘制内容。",
            "u.flow(@divTrunc(u.height, 2) - 62);\n"
            + "u.title(\"Hello\");\n"
            + "u.button(\"点我\");\n"
            + "u.gap(12);"),

        new Doc("布局",
            "title / caption",
            "居中标题与说明文字。",
            "title 26dp，caption 14dp，自动水平居中。",
            "参数：title(文字)、caption(文字)\n返回：无\n\n"
            + "用法要点：\n"
            + "1. 只能在流式布局里使用，会自动推进光标。\n"
            + "2. 需要自定字号或位置时改用 text / centerText。",
            "u.title(\"设置\");\n"
            + "u.caption(\"修改后立即生效\");"),

        new Doc("按钮",
            "button",
            "自动宽度的胶囊按钮。",
            "按下这一帧返回 true；宽度按文字自动计算。",
            "参数：button(文字) bool\n\n"
            + "用法要点：\n"
            + "1. 放在流式布局里，水平居中、高 40dp。\n"
            + "2. 返回值只在点击的那一帧为 true，适合直接写计数或切换状态。\n"
            + "3. 按钮按出现顺序编号，onFrame 里不要按条件跳过按钮，否则点击会错位。",
            "if (u.button(\"保存\")) {\n"
            + "    // 点击处理\n"
            + "}"),

        new Doc("按钮",
            "buttonAt / buttonColor",
            "指定位置、尺寸或颜色的按钮。",
            "buttonAt 用强调色；buttonColor 可换底色和文字色。",
            "参数：buttonAt(文字, x, y, 宽, 高)\n"
            + "      buttonColor(文字, x, y, 宽, 高, 底色, 文字色)\n"
            + "返回：bool，点击这一帧为 true\n\n"
            + "用法要点：\n"
            + "1. 宽、高都给 dp，按钮会按这个矩形绘制和命中。\n"
            + "2. 自定义颜色时注意文字与底色对比度。",
            "if (u.buttonColor(\"删除\", 24, 300, 120, 40,\n"
            + "        ui.Color.init(180, 40, 40, 255), ui.white)) {\n"
            + "    // ...\n"
            + "}"),

        new Doc("绘制",
            "text / centerText",
            "精确位置画一行文字。",
            "text 左上对齐；centerText 在给定宽度内水平居中。",
            "参数：text(文字, x, y, 颜色)\n"
            + "      centerText(文字, x, 宽, y, 颜色)\n"
            + "y 是文字顶部，字号 16dp。\n\n"
            + "用法要点：\n"
            + "1. 需要固定位置、表单对齐时用它们，不要依赖流式光标。\n"
            + "2. 颜色来自 ui.ink / sub 或 ui.Color.init。",
            "u.text(\"用户名\", 24, 120, ui.sub);\n"
            + "u.centerText(\"已保存\", 0, u.width, 160, ui.accent);"),

        new Doc("绘制",
            "rect / roundRect",
            "实心矩形与圆角矩形。",
            "卡片、分割线、按钮底色都用它。",
            "参数：rect(x, y, 宽, 高, 颜色)\n"
            + "      roundRect(x, y, 宽, 高, 圆角, 颜色)\n\n"
            + "用法要点：\n"
            + "1. 坐标和尺寸都是 dp，原点左上角。\n"
            + "2. 圆角会自动限制在半宽 / 半高以内。\n"
            + "3. 绘制顺序就是叠放顺序，后画的盖住先画的。",
            "u.roundRect(16, 80, u.width - 32, 120, 16, ui.surface);\n"
            + "u.rect(16, 240, u.width - 32, 1, ui.sub);"),

        new Doc("绘制",
            "颜色",
            "预置颜色与自定义颜色。",
            "ui.bg / surface / ink / sub / accent / white。",
            "参数：ui.Color.init(r, g, b, a)\n\n"
            + "用法要点：\n"
            + "1. 预置色是 Material 3 浅色配色，直接用于文字和卡片。\n"
            + "2. 自定义颜色时 a 不写默认 255（不透明）。\n"
            + "3. 颜色对象是值类型，可以存到模块变量里复用。",
            "const warn = ui.Color.init(180, 40, 40, 255);\n"
            + "u.text(\"注意\", 24, 200, warn);"),

        new Doc("原理",
            "项目结构",
            "四个文件各管一件事。",
            "app.zig 业务；core/ui.zig 绘制指令；core/entry.zig JNI 入口；Java 壳负责画布。",
            "文件分工：\n"
            + "- app.zig：onFrame 与界面状态，日常只改这里。\n"
            + "- core/ui.zig：把控件编码成绘制指令，维护流式光标与按钮编号。\n"
            + "- core/entry.zig：导出 JNI 方法，连接 Java View 与 Zig。\n"
            + "- Android 壳（ViewActivity.java）：Canvas 绘制、触摸命中、回传点击序号。\n\n"
            + "编译只依赖 Zig 源码，不链接 SDL；Java 壳随模板 APK 提供。",
            "项目根/\n"
            + "  app.zig\n"
            + "  core/\n"
            + "    entry.zig\n"
            + "    ui.zig\n"
            + "  config.json"),

        new Doc("原理",
            "调用链",
            "一帧界面如何从 Zig 走到屏幕上。",
            "View.onDraw → nativeFrame → ui.begin/onFrame/end → 拷贝指令 → Java 解析并绘制。",
            "顺序：\n"
            + "1. View 尺寸确定时调 nativeStart(w, h, density) 记录密度。\n"
            + "2. 每次 onDraw 调 nativeFrame(w, h, byte[])。\n"
            + "3. Zig 把 app.onFrame 产生的指令写进内部缓冲区。\n"
            + "4. entry.zig 通过 JNI 的 SetByteArrayRegion 拷进 Java 的 byte[]。\n"
            + "5. View 用 ByteBuffer(LITTLE_ENDIAN) 逐条解析并画到 Canvas。\n\n"
            + "整条链路没有 EGL / SurfaceView，首帧只受 Activity 启动与一次绘制影响。",
            "onDraw()\n"
            + "  -> nativeFrame(width, height, buf)  // Zig\n"
            + "  -> ui.begin -> app.onFrame -> ui.end\n"
            + "  -> SetByteArrayRegion(buf)\n"
            + "  -> Java 解析指令 -> Canvas.draw*"),

        new Doc("原理",
            "绘制指令协议",
            "Zig 和 Java 之间只传一串小端 int32。",
            "op 后接固定字段；文字按“长度 + UTF-8 + 4 字节对齐”追加。",
            "指令（所有坐标 Zig 已换算成像素）：\n"
            + "1 RECT:   x, y, w, h, color\n"
            + "2 ROUND:  x, y, w, h, radius, color\n"
            + "3 TEXT:   x, y, w, align, size, color, len, 文本\n"
            + "4 BUTTON: x, y, w, h, size, fill, textColor, len, 文本\n\n"
            + "约定：\n"
            + "- align：0 左对齐，1 在 w 内居中，2 右对齐。\n"
            + "- BUTTON 的 w = 0 表示按文字自动宽度并居中。\n"
            + "- 文本 UTF-8 后补 0 到 4 字节边界，Java 按同样规则跳过。\n"
            + "- 颜色是 ARGB（0xAARRGGBB）。",
            "// ui.zig 编码\n"
            + "putU32(OP_TEXT);\n"
            + "putI32(px(x));\n"
            + "putI32(px(y));\n"
            + "putI32(px(w));\n"
            + "putI32(alignment);\n"
            + "putI32(px(size));\n"
            + "putU32(color.argb());\n"
            + "putI32(@intCast(s.len));\n"
            + "putBytes(s);"),

        new Doc("原理",
            "新增绘制指令",
            "以画圆为例，两端各加一段。",
            "先在 ui.zig 编码，再在 ViewActivity.onDraw 里解析并绘制。",
            "步骤：\n"
            + "1. ui.zig 顶部加 op 常量（例如 OP_CIRCLE = 5）。\n"
            + "2. 在 Ui 里加方法，检查 fits 后按固定字段写入。\n"
            + "3. ViewActivity 的解析循环增加同名常量与分支。\n"
            + "4. 指令里的坐标是像素；需要 dp 时在 Zig 侧用 px() 换算。\n"
            + "5. 绘制顺序就是指令顺序，后画的覆盖先画的。",
            "// ui.zig\n"
            + "const OP_CIRCLE: u32 = 5;\n"
            + "pub fn circle(self: *Ui, x: i32, y: i32, r: i32, c: Color) void {\n"
            + "    if (!fits(4 + 4 * 4)) return;\n"
            + "    putU32(OP_CIRCLE);\n"
            + "    putI32(px(x)); putI32(px(y)); putI32(px(r));\n"
            + "    putU32(c.argb());\n"
            + "}\n\n"
            + "// ViewActivity\n"
            + "} else if (op == OP_CIRCLE) {\n"
            + "    float x = bb.getInt(), y = bb.getInt(), r = bb.getInt();\n"
            + "    fill.setColor(bb.getInt());\n"
            + "    canvas.drawCircle(x, y, r, fill);\n"
            + "}"),

        new Doc("原理",
            "Java → Zig 新增接口",
            "让 View 调到一个新的 Zig 函数。",
            "Java 声明 native 方法，Zig 按固定规则导出同名符号。",
            "命名规则：Java_包名_类名_方法名，点全部换成下划线。\n"
            + "参数对应：int→c_int，float→f32，byte[]→?*anyopaque。\n\n"
            + "注意：\n"
            + "1. 方法不要重载；有重载时符号要带签名后缀，建议直接取唯一名字。\n"
            + "2. 静态方法与实例方法都先收 env，再收 class/this。\n"
            + "3. 改类名或包名时，Zig 的导出名必须同步。",
            "// Java\n"
            + "private static native void nativeVibrate(int ms);\n\n"
            + "// Zig (entry.zig)\n"
            + "export fn Java_org_libsdl_app_ViewActivity_nativeVibrate(\n"
            + "    env: ?*anyopaque, cls: ?*anyopaque, ms: c_int,\n"
            + ") callconv(.c) void { /* ... */ }"),

        new Doc("原理",
            "Zig → Java 调用",
            "通过 JNIEnv 的函数表调用 Java 方法。",
            "env 第一个指针是函数表；按下标取函数并强转签名。",
            "模板里已经用到 SetByteArrayRegion（下标 208）。\n"
            + "调用其它方法的步骤：\n"
            + "1. 从 NDK 的 jni.h 查 JNINativeInterface 中函数的下标与签名。\n"
            + "2. FindClass / GetMethodID 拿方法，或把 jclass 缓存成全局引用。\n"
            + "3. 通过函数表下标强转为函数指针后调用。\n"
            + "4. 注意局部引用数量与线程：nativeFrame 在 UI 线程执行。\n"
            + "5. 下标写错会直接崩溃，改完先在模拟器验证。",
            "const JniEnv = extern struct { table: [*]const *const anyopaque };\n"
            + "const e: *const JniEnv = @ptrCast(@alignCast(env.?));\n"
            + "const call: *const fn (?*anyopaque, ?*anyopaque,\n"
            + "    c_int, c_int, [*]const u8) callconv(.c) void =\n"
            + "    @ptrCast(@alignCast(e.table[208])); // SetByteArrayRegion\n"
            + "call(env, arr, 0, len, data.ptr);"),

        new Doc("坐标",
            "dp 与像素",
            "业务按 dp 写，出口统一换算成像素。",
            "View 传入 density，ui.zig 的 px() 负责四舍五入。",
            "规则：\n"
            + "1. app.zig 与 ui.zig 的公开接口全部用 dp，原点左上角。\n"
            + "2. 屏幕尺寸 u.width / u.height 是 dp，已扣除状态栏区域。\n"
            + "3. 生成指令前用 px() 转成像素，Java 不再乘密度。\n"
            + "4. 按钮自动宽度由 Java 用 Paint.measureText 计算，再加 48dp 内边距。",
            "fn px(v: i32) i32 {\n"
            + "    return @intFromFloat(\n"
            + "        @as(f32, @floatFromInt(v)) * density + 0.5);\n"
            + "}"),

        new Doc("坐标",
            "字体与文字",
            "使用系统默认字体，无需打包字体文件。",
            "标题 26dp、说明 14dp、正文 16dp；中文由系统字体覆盖。",
            "说明：\n"
            + "1. 文字由 Java Paint 绘制，Typeface.DEFAULT，支持中英文。\n"
            + "2. ui.title / caption / text 的字号已固定；自定义字号需要扩展 TEXT 指令。\n"
            + "3. 自动宽度按钮依赖 measureText，换字体后宽度会自动适配。\n"
            + "4. 项目里没有 font.ttf；改字体请使用系统字体或扩展绘制层。",
            "textPaint.setTypeface(Typeface.DEFAULT);\n"
            + "textPaint.setTextSize(16 * density);\n"
            + "canvas.drawText(s, x, y - textPaint.ascent(), textPaint);"),

        new Doc("输入",
            "触摸与命中",
            "Java 用上一帧的按钮矩形做命中测试。",
            "点中后把按钮序号回传，下一帧 ui.button 返回 true。",
            "流程：\n"
            + "1. View 绘制时记录每个 BUTTON 的像素矩形，顺序与 Zig 编号一致。\n"
            + "2. ACTION_DOWN 记住按下的序号，ACTION_UP 命中同一按钮才算点击。\n"
            + "3. 点击后调用 nativeSetClick(序号) 并重绘。\n"
            + "4. entry 把序号交给 ui，ui.end 后清空，只生效一帧。\n\n"
            + "因此 onFrame 里按钮顺序必须稳定，不要用 if 跳过按钮。",
            "// ViewActivity\n"
            + "nativeSetClick(index);\n"
            + "invalidate();\n\n"
            + "// app.zig\n"
            + "if (u.button(\"保存\")) { /* 点击处理 */ }"),

        new Doc("调试",
            "常见问题",
            "白屏、点击无效、启动崩溃先看这里。",
            "白屏看 logcat；点击无效查按钮顺序；崩溃查 JNI 符号名。",
            "排查顺序：\n"
            + "1. 白屏 / 闪退：adb logcat 搜 AndroidRuntime 与 libmicrozig。\n"
            + "2. 点击无效：确认按钮顺序稳定，且按钮矩形确实被绘制。\n"
            + "3. 启动崩溃：检查 native 方法名与 Zig 导出名是否完全一致。\n"
            + "4. 不是应用项目：缺 core/entry.zig 时会提示类型不匹配。\n"
            + "5. 改完 Java 壳需要重新构建模板 APK，只改 app.zig 不用。",
            "adb logcat -s AndroidRuntime libc DEBUG\n"
            + "# 或\n"
            + "adb logcat | findstr /i \"microzig FATAL\""),
    };

    // ==================================================================== 游戏项目
    // 游戏项目用 SDL3 绘制；文档讲 game.zig 的公开接口。

    private static final Doc[] GAME_DOCS = {
        new Doc("入门",
            "onFrame",
            "游戏主循环每帧调用一次。",
            "在这里更新状态并绘制画面，约 60 次/秒。",
            "参数：fn onFrame(g: *game.Game) void\n返回：无\n\n"
            + "用法要点：\n"
            + "1. 第一句通常用 g.clear 清屏，否则会叠上一帧。\n"
            + "2. g.dt 是距上一帧的秒数，运动量乘它才是匀速。\n"
            + "3. 启动代码在 core/entry.zig，主循环在 core/game.zig。",
            "pub fn onFrame(g: *game.Game) void {\n"
            + "    g.clear(game.black);\n"
            + "    g.rect(40, 40, 56, 56, game.accent);\n"
            + "}"),

        new Doc("绘制",
            "clear",
            "用纯色清屏。",
            "填充整个可用区域，一般每帧第一句。",
            "参数：clear(颜色)\n返回：无\n\n"
            + "用法要点：\n"
            + "1. 不清屏时上一帧的内容会留在画面上。\n"
            + "2. 想用图片当背景时，后续可以补 SDL 贴图绑定后自己绘制。",
            "g.clear(game.Color.init(16, 18, 24, 255));"),

        new Doc("绘制",
            "rect",
            "画实心矩形。",
            "玩家、障碍物、进度条都可以用它。",
            "参数：rect(x, y, 宽, 高, 颜色)\n坐标与尺寸单位 dp。\n\n"
            + "用法要点：\n"
            + "1. x / y 是左上角。\n"
            + "2. 宽或高 <= 0 时直接跳过。\n"
            + "3. 后画的矩形盖住先画的。",
            "g.rect(player_x, player_y, 56, 56, game.accent);"),

        new Doc("绘制",
            "text",
            "画一行文字。",
            "分数、提示、调试信息；字号固定 20dp。",
            "参数：text(文字, x, y, 颜色)\n(x, y) 是文字左上角。\n\n"
            + "用法要点：\n"
            + "1. 文字按内容缓存纹理，分数变化会重新栅格化，属于正常开销。\n"
            + "2. 超过 96 字节的单行文字不会绘制，长文本请自己拆分。\n"
            + "3. 需要更多字号时，可以在 core/game.zig 里再开一个字体。",
            "g.text(\"Score 100\", 24, 24, game.white);"),

        new Doc("循环",
            "dt",
            "每帧时间（秒）。",
            "用于把速度换算成每帧位移。",
            "参数：g.dt，f32\n\n"
            + "用法要点：\n"
            + "1. 位置更新写成 x += speed * g.dt。\n"
            + "2. dt 最大限制为 0.05 秒，切后台回来不会一次跳太远。\n"
            + "3. 固定步长逻辑可以自己累加 dt 处理。",
            "x += speed_x * g.dt;\n"
            + "y += speed_y * g.dt;"),

        new Doc("输入",
            "触摸",
            "按住状态与点击事件。",
            "g.touch_down 是否按住；g.tapped 本帧松手。",
            "字段：touch_down: bool、touch_x / touch_y: f32、tapped: bool\n"
            + "坐标单位 dp，原点在状态栏下方。\n\n"
            + "用法要点：\n"
            + "1. 点击计分 / 开火通常用 g.tapped。\n"
            + "2. 拖动或按住移动用 touch_down + touch_x / touch_y。\n"
            + "3. 只跟踪第一根手指。",
            "if (g.tapped) score += 1;\n"
            + "if (g.touch_down) {\n"
            + "    g.rect(g.touch_x - 8, g.touch_y - 8, 16, 16, game.white);\n"
            + "}"),

        new Doc("循环",
            "画面尺寸",
            "当前可用区域。",
            "g.width / g.height（dp），已避开状态栏。",
            "字段：width: f32、height: f32\n\n"
            + "用法要点：\n"
            + "1. 旋转屏幕后尺寸会变化，每帧读取即可。\n"
            + "2. 做边界反弹时用它们限制物体范围。",
            "if (x + size > g.width) {\n"
            + "    x = g.width - size;\n"
            + "}"),

        new Doc("原理",
            "项目结构",
            "四个文件的分工。",
            "app.zig 游戏逻辑；core/game.zig 循环与绘制；core/sdl3_android.zig 绑定；core/entry.zig 入口。",
            "- app.zig：onFrame 与游戏状态。\n"
            + "- core/game.zig：窗口、主循环、触摸、绘制、文字缓存。\n"
            + "- core/sdl3_android.zig：SDL3 / SDL_ttf 的 extern 声明。\n"
            + "- core/entry.zig：导出 SDL_main，启动 game.run。\n"
            + "- core/font.ttf：编译期嵌入，用于 g.text。",
            "项目根/\n"
            + "  app.zig\n"
            + "  core/\n"
            + "    entry.zig\n"
            + "    game.zig\n"
            + "    sdl3_android.zig\n"
            + "    font.ttf"),

        new Doc("原理",
            "SDL 绑定方式",
            "手写 extern，不依赖 C 头文件。",
            "声明函数与结构体布局，链接 SDL3 与 SDL3_ttf。",
            "做法：\n"
            + "1. 在 core/sdl3_android.zig 里写 extern fn，名字与 SDL3 完全一致。\n"
            + "2. 返回 bool 的函数在 SDL3 里是 SDL_bool（c_int），不是 bool。\n"
            + "3. 结构体按头文件字段顺序用 extern struct 声明，指针 8 字节对齐。\n"
            + "4. 构建时链接 ./sdl/libSDL3.so 与 ./sdl/libSDL3_ttf.so（配方已配好）。\n"
            + "5. 字符串参数用 [*:0]const u8，SDL 结构体用 *SDL_XXX。",
            "// sdl3_android.zig\n"
            + "pub const SDL_FRect = extern struct {\n"
            + "    x: f32, y: f32, w: f32, h: f32,\n"
            + "};\n"
            + "extern fn SDL_RenderFillRect(r: *SDL_Renderer,\n"
            + "    rect: *const SDL_FRect) bool;"),

        new Doc("原理",
            "新增 SDL 调用",
            "以读取窗口标题为例。",
            "查 SDL3 头文件的签名，写 extern，再加一个 pub const 别名。",
            "步骤：\n"
            + "1. 在 SDL3 文档或头文件里找到函数签名。\n"
            + "2. 按 C 类型映射：int→c_int，Uint32→u32，SDL_bool 按 c_int 处理。\n"
            + "3. extern 声明后加 pub const 导出别名，业务里用别名调用。\n"
            + "4. 结构体 / 枚举要一起声明，字段顺序不能错。\n"
            + "5. 加完先在模拟器编译运行；绑定错误通常表现为崩溃或返回值异常。",
            "extern fn SDL_GetWindowTitle(window: *SDL_Window) [*:0]const u8;\n"
            + "pub const getWindowTitle = SDL_GetWindowTitle;\n\n"
            + "// 使用\n"
            + "const title = sdl.getWindowTitle(window);"),

        new Doc("原理",
            "主循环",
            "一帧的执行顺序是固定的。",
            "事件 → dt → onFrame → renderPresent → delay(16)。",
            "顺序：\n"
            + "1. 轮询所有 SDL 事件，更新触摸与退出状态。\n"
            + "2. 计算 dt（秒），超过 0.05 截断。\n"
            + "3. 调用 app.onFrame 更新逻辑并绘制。\n"
            + "4. renderPresent 把画面提交到屏幕。\n"
            + "5. delay(16) 控制约 60fps；主循环里不要做阻塞操作。",
            "while (true) {\n"
            + "    pollEvents();\n"
            + "    const dt = calcDt();\n"
            + "    onFrame(&g);\n"
            + "    _ = sdl.renderPresent(renderer);\n"
            + "    sdl.delay(16);\n"
            + "}"),

        new Doc("绘制",
            "添加贴图",
            "先补绑定，再用纹理绘制。",
            "图片可编进 .so，也可以运行时读取；纹理启动时创建一次。",
            "步骤：\n"
            + "1. 在 sdl3_android.zig 补 SDL_CreateTexture、SDL_UpdateTexture、\n"
            + "   SDL_RenderTexture 等声明。\n"
            + "2. 用 @embedFile(\"player.png\") 把图片编进 .so，或用 SDL_IOFromFile 读取。\n"
            + "3. 启动时创建纹理，不要每帧创建。\n"
            + "4. 每帧用 SDL_RenderTexture 画到目标矩形。\n"
            + "5. 纹理尺寸是像素，绘制坐标仍按 dp 乘密度。",
            "var dst = sdl.SDL_FRect{ .x = x, .y = y, .w = w, .h = h };\n"
            + "_ = sdl.renderTexture(renderer, tex, null, &dst);"),

        new Doc("进阶",
            "音频与其他子系统",
            "需要时再初始化，不用的子系统不要开。",
            "SDL_Init 可以按位或组合标志，音频、手柄各有独立接口。",
            "说明：\n"
            + "1. 音频：SDL_INIT_AUDIO + SDL_OpenAudioDevice，回调里填 PCM。\n"
            + "2. 手柄：SDL_INIT_GAMEPAD，轮询 SDL_EVENT_GAMEPAD_* 事件。\n"
            + "3. 文件：SDL_IOFromFile 读资源，配合 @embedFile 可以完全离线。\n"
            + "4. 新增依赖的库要同时在 BuildProfile 的 libs 里登记。\n"
            + "5. 子系统越多，启动越慢；按需开启。",
            "if (!sdl.init(sdl.SDL_INIT_VIDEO | sdl.SDL_INIT_AUDIO)) return;"),

        new Doc("调试",
            "常见问题",
            "启动闪退、没声音、帧率低的排查顺序。",
            "先看 logcat，再确认绑定签名与资源路径。",
            "排查顺序：\n"
            + "1. 闪退：logcat 搜 AndroidRuntime、dlopen、cannot locate symbol。\n"
            + "2. 黑屏：确认 onFrame 里先调了 g.clear，且 renderPresent 正常返回。\n"
            + "3. 点击不准：坐标是 dp，已扣掉状态栏；用 g.touch_x / touch_y 打点确认。\n"
            + "4. 帧率低：减少每帧创建纹理，贴图放到启动阶段。\n"
            + "5. 模拟器与真机 ABI 不同：编译要在 arm64 或支持的翻译层上进行。",
            "adb logcat -s AndroidRuntime SDL libc\n"
            + "adb shell dumpsys gfxinfo <包名>"),
    };

    /** 从编辑页进入时带上项目类型：view = 应用开发文档，其它 = 游戏开发文档。 */
    public static final String EXTRA_KIND = "extra_kind";
    private String kind = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        kind = getIntent().getStringExtra(EXTRA_KIND);
        if (kind == null) kind = "";
        initPalette();

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        int pad = dp(16);
        root.setPadding(pad, pad, pad, 0);

        TextView head = new TextView(this);
        head.setText("view".equals(kind) ? "应用开发文档" : "游戏开发文档");
        head.setTextColor(TEXT);
        head.setTypeface(Typeface.DEFAULT_BOLD);
        head.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        head.setPadding(0, 0, 0, dp(4));
        root.addView(head);

        // 顶部 tab 栏：横向可滚动，同一时间只显示一页
        android.widget.HorizontalScrollView hs = new android.widget.HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setPadding(0, dp(8), 0, dp(4));
        hs.addView(bar, new android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT));
        root.addView(hs);

        pagesView = new android.widget.FrameLayout(this);
        root.addView(pagesView, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        // API 放第一个 tab，项目/配置/编译/字体/框架各占一页（来自 assets/docs/*.md）
        addPage(bar, "API", buildApiPage("view".equals(kind) ? APP_DOCS : GAME_DOCS));
        addDocPages(bar);
        selectTab(0);

        setContentView(root);
    }

    private android.widget.FrameLayout pagesView;
    private final java.util.List<TextView> tabViews = new java.util.ArrayList<>();
    private int currentTab = -1;

    /** 新建一个 tab：chip 按钮 + 一页内容（内容自带 ScrollView）。 */
    private void addPage(LinearLayout bar, String label, View page) {
        final int index = pagesView.getChildCount();
        TextView chip = new TextView(this);
        chip.setText(label);
        chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        chip.setPadding(dp(14), dp(8), dp(14), dp(8));
        chip.setOnClickListener(v -> selectTab(index));
        bar.addView(chip);
        tabViews.add(chip);
        page.setVisibility(View.GONE);
        pagesView.addView(page, new android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT));
    }

    private void selectTab(int index) {
        if (index == currentTab || index < 0 || index >= tabViews.size()) return;
        currentTab = index;
        for (int i = 0; i < tabViews.size(); i++) {
            TextView t = tabViews.get(i);
            boolean on = i == index;
            t.setTextColor(on ? ACCENT : DESC);
            t.setTypeface(Typeface.DEFAULT, on ? Typeface.BOLD : Typeface.NORMAL);
            t.setBackgroundColor(on ? CARD : android.graphics.Color.TRANSPARENT);
        }
        for (int i = 0; i < pagesView.getChildCount(); i++) {
            View page = pagesView.getChildAt(i);
            boolean on = i == index;
            page.setVisibility(on ? View.VISIBLE : View.GONE);
            // 首次显示时回到顶部；之后切换保留各自的滚动位置
            if (on && page instanceof ScrollView && page.getTag() == null) {
                page.setTag(Boolean.TRUE);
                ScrollView sv = (ScrollView) page;
                sv.post(() -> sv.scrollTo(0, 0));
            }
        }
    }

    /** API 页：原有 23 条卡片。 */
    private View buildApiPage(Doc[] docs) {
        LinearLayout body = pageBody();
        String lastGroup = null;
        for (Doc d : docs) {
            if (!d.group.equals(lastGroup)) {
                body.addView(groupHeader(d.group));
                lastGroup = d.group;
            }
            body.addView(card(d));
        }
        return wrapScroll(body);
    }

    private void addDocPages(LinearLayout bar) {
        String[] names;
        try {
            names = getAssets().list("docs");
        } catch (IOException e) {
            return;
        }
        if (names == null || names.length == 0) return;
        java.util.Arrays.sort(names);
        for (String name : names) {
            if (!name.endsWith(".md")) continue;
            // 应用项目用系统字体，没有内置 font.ttf
            if ("view".equals(kind) && name.startsWith("04-")) continue;
            String md = readAsset("docs/" + name);
            if (md == null) continue;
            addPage(bar, tabLabel(md, name), buildDocPage(md));
        }
    }

    private View buildDocPage(String md) {
        LinearLayout body = pageBody();
        renderMarkdown(body, md);
        return wrapScroll(body);
    }

    private LinearLayout pageBody() {
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        int p = dp(16);
        body.setPadding(p, dp(4), p, p);
        return body;
    }

    private ScrollView wrapScroll(LinearLayout body) {
        ScrollView sv = new ScrollView(this);
        sv.addView(body);
        return sv;
    }

    private String readAsset(String path) {
        try (InputStream in = getAssets().open(path)) {
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            return new String(bo.toByteArray(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return null;
        }
    }

    /** tab 名：优先读文档里的 <!-- tab: xxx -->，没有就用去掉序号的文件名。 */
    private static String tabLabel(String md, String file) {
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("<!--\\s*tab:\\s*([^>]+?)\\s*-->").matcher(md);
        if (m.find()) return m.group(1);
        return file.replaceFirst("^\\d+-", "").replace(".md", "");
    }

    private TextView groupHeader(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(ACCENT);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        tv.setPadding(0, dp(10), 0, dp(8));
        return tv;
    }

    private LinearLayout card(Doc d) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackgroundColor(CARD);
        int p = dp(12);
        c.setPadding(p, p, p, p);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(12);
        c.setLayoutParams(lp);

        TextView title = new TextView(this);
        title.setText(d.title);
        title.setTextColor(ACCENT);
        title.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        c.addView(title);

        c.addView(line(d.desc, TEXT, 13, dp(6)));
        c.addView(line("效果：" + d.effect, EFFECT, 13, dp(10)));

        TextView code = new TextView(this);
        code.setText(highlight(d.code));
        code.setTextColor(CODE_TEXT);
        code.setTypeface(Typeface.MONOSPACE);
        code.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        code.setBackgroundColor(CODE_BG);
        int cp = dp(10);
        code.setPadding(cp, cp, cp, cp);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        clp.topMargin = dp(8);
        code.setLayoutParams(clp);
        c.addView(code);

        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(4);
        btns.setLayoutParams(blp);

        Button copy = new Button(this);
        copy.setText("复制代码");
        copy.setAllCaps(false);
        copy.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        copy.setOnClickListener(v -> copyCode(d.code, d.title));
        btns.addView(copy);

        Button detail = new Button(this);
        detail.setText("详情");
        detail.setAllCaps(false);
        detail.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        dlp.leftMargin = dp(8);
        detail.setLayoutParams(dlp);
        detail.setOnClickListener(v -> showDetail(d));
        btns.addView(detail);

        c.addView(btns);
        return c;
    }

    /** 详情弹窗：完整参数、返回值与注意事项。 */
    private void showDetail(Doc d) {
        TextView body = new TextView(this);
        body.setText(d.detail);
        body.setTextColor(TEXT);
        body.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        body.setLineSpacing(dp(4), 1f);
        int p = dp(20);
        body.setPadding(p, dp(8), p, dp(8));

        ScrollView sv = new ScrollView(this);
        sv.addView(body);

        new AlertDialog.Builder(this)
                .setTitle(d.title)
                .setView(sv)
                .setPositiveButton("复制代码", (dialog, which) -> copyCode(d.code, d.title))
                .setNegativeButton("关闭", null)
                .show();
    }

    private void copyCode(String code, String title) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("代码", code));
            Toast.makeText(this, "已复制：" + title, Toast.LENGTH_SHORT).show();
        }
    }

    private TextView line(String text, int color, int sp, int bottomMargin) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(color);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = bottomMargin;
        t.setLayoutParams(lp);
        return t;
    }

    // ------------------------------------------------------------ 项目文档（assets/docs/*.md）

    /** 极简 Markdown 渲染：# 标题、## 小节、``` 代码块、- 列表，其余按段落合并。 */
    private void renderMarkdown(LinearLayout root, String md) {
        StringBuilder para = new StringBuilder();
        StringBuilder code = null;
        for (String raw : md.split("\n", -1)) {
            String l = raw.trim();
            if (code != null) {
                if (l.startsWith("```")) {
                    addCodeBlock(root, code.toString());
                    code = null;
                } else {
                    code.append(raw).append('\n');
                }
                continue;
            }
            if (l.startsWith("```")) {
                flushParagraph(root, para);
                code = new StringBuilder();
                continue;
            }
            if (l.startsWith("<!--")) continue; // 元信息（如 tab 名），不渲染
            if (l.isEmpty()) { flushParagraph(root, para); continue; }
            if (l.startsWith("# ")) {
                flushParagraph(root, para);
                addDocTitle(root, l.substring(2));
                continue;
            }
            if (l.startsWith("## ")) {
                flushParagraph(root, para);
                root.addView(groupHeader(l.substring(3)));
                continue;
            }
            if (l.startsWith("- ")) {
                flushParagraph(root, para);
                addDocText(root, "• " + inline(l.substring(2)), dp(4));
                continue;
            }
            para.append(inline(l)).append('\n');
        }
        if (code != null) addCodeBlock(root, code.toString());
        flushParagraph(root, para);
    }

    /** 去掉行内 Markdown 标记（**粗体**、`代码`），保持纯文本。 */
    private static String inline(String s) {
        return s.replace("**", "").replace("`", "");
    }

    private void flushParagraph(LinearLayout root, StringBuilder para) {
        String t = para.toString().trim();
        para.setLength(0);
        if (!t.isEmpty()) addDocText(root, t, dp(8));
    }

    private void addDocTitle(LinearLayout root, String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(TEXT);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        tv.setPadding(0, dp(14), 0, dp(6));
        root.addView(tv);
    }

    private void addDocText(LinearLayout root, String text, int bottomMargin) {
        TextView tv = line(text, TEXT, 13, bottomMargin);
        tv.setLineSpacing(dp(4), 1f);
        root.addView(tv);
    }

    private void addCodeBlock(LinearLayout root, String code) {
        TextView tv = new TextView(this);
        tv.setText(highlight(code.trim()));
        tv.setTextColor(CODE_TEXT);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setBackgroundColor(CODE_BG);
        int p = dp(10);
        tv.setPadding(p, p, p, p);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        tv.setLayoutParams(lp);
        root.addView(tv);
    }

    // ------------------------------------------------------------ 代码高亮

    /** 简易 Zig 高亮：注释 / 字符串 / 关键字 / 数字 / 函数名。 */
    private static final java.util.regex.Pattern RE_COMMENT =
            java.util.regex.Pattern.compile("//[^\\n]*");
    private static final java.util.regex.Pattern RE_STRING =
            java.util.regex.Pattern.compile("\"(?:\\\\.|[^\"\\\\])*\"");
    private static final java.util.regex.Pattern RE_KEYWORD = java.util.regex.Pattern.compile(
            "\\b(if|else|while|for|switch|return|var|const|fn|pub|try|catch|struct|enum|union"
                    + "|defer|orelse|and|or|break|continue|unreachable|inline|comptime"
                    + "|null|true|false)\\b");
    private static final java.util.regex.Pattern RE_NUMBER =
            java.util.regex.Pattern.compile("\\b\\d+(?:\\.\\d+)?\\b");
    private static final java.util.regex.Pattern RE_FUNC =
            java.util.regex.Pattern.compile("\\b[A-Za-z_][A-Za-z0-9_]*\\s*(?=\\()");

    private CharSequence highlight(String src) {
        android.text.SpannableStringBuilder sb = new android.text.SpannableStringBuilder(src);
        boolean[] locked = new boolean[src.length()];   // 已着色的区间，后面的规则不再覆盖
        paint(sb, locked, RE_COMMENT, C_COMMENT);
        paint(sb, locked, RE_STRING, C_STRING);
        paint(sb, locked, RE_KEYWORD, C_KEYWORD);
        paint(sb, locked, RE_NUMBER, C_NUMBER);
        paint(sb, locked, RE_FUNC, C_FUNC);
        return sb;
    }

    private void paint(android.text.SpannableStringBuilder sb, boolean[] locked,
                              java.util.regex.Pattern p, int color) {
        java.util.regex.Matcher m = p.matcher(sb.toString());
        while (m.find()) {
            int s = m.start(), e = m.end();
            boolean free = true;
            for (int i = s; i < e; i++) {
                if (locked[i]) { free = false; break; }
            }
            if (!free) continue;
            for (int i = s; i < e; i++) locked[i] = true;
            sb.setSpan(new android.text.style.ForegroundColorSpan(color), s, e,
                    android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }
}
