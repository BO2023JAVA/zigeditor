//! 你的第一个界面：改这个文件就能改应用。
//!
//! 一个界面 = 一个窗口 + 几行文字 + 一个按钮。
//! 坐标单位是 dp（20 就是 20dp），屏幕左上角是 (0, 0)。

const std = @import("std");
const microui = @import("microui");
const appfw = @import("microui_app");

var clicks: usize = 0; // 点了几次按钮

/// 占一行、画一段居中的文字；h 是这一行的高度。
fn text(ctx: *microui.Context, s: []const u8, h: i32) void {
    ctx.layoutRow(1, &.{-1}, h); // -1 = 占满一行
    ctx.drawControlText(s, ctx.layoutNext(), .text, microui.opt_align_center);
}

pub fn onFrame(app: *appfw.App, ctx: *microui.Context, screen: [2]i32) void {
    app.bg = microui.Color.init(243, 237, 247, 255); // 页面底色

    // 屏幕中间一张卡片：手机留边距，宽屏最宽 420
    const w: i32 = @min(screen[0] - 48, 420);
    const h: i32 = 252;
    const x: i32 = @divTrunc(screen[0] - w, 2);
    const y: i32 = @divTrunc(screen[1] - h, 2);
    if (ctx.beginWindowEx("", microui.Rect.init(x, y, w, h),
            microui.opt_no_title | microui.opt_no_close
                | microui.opt_no_resize | microui.opt_no_scroll) == 0) return;

    // 从上到下一行一行往下放
    text(ctx, "Hello, World!", 34);
    text(ctx, "这是你的第一个界面。", 30);
    text(ctx, "打开 app.zig，把它改成你的。", 30);
    ctx.layoutRow(1, &.{-1}, 44);
    if (ctx.button("写一行代码") != 0) clicks += 1;

    var buf: [64]u8 = undefined;
    const tip: []const u8 = if (clicks == 0)
        "点一下，给自己一个开始。"
    else
        std.fmt.bufPrint(&buf, "已经写了 {d} 行，继续。", .{clicks}) catch "";
    text(ctx, tip, 30);

    ctx.endWindow();
}

/// 浅色主题：只改颜色和间距，onFrame 不用动。
pub fn applyTheme(ctx: *microui.Context) void {
    const c = &ctx.style.colors;
    c[@intFromEnum(microui.ColorId.window_bg)] = microui.Color.init(255, 251, 254, 255);
    c[@intFromEnum(microui.ColorId.text)] = microui.Color.init(29, 27, 32, 255);
    c[@intFromEnum(microui.ColorId.button)] = microui.Color.init(232, 222, 248, 255);
    c[@intFromEnum(microui.ColorId.button_hover)] = microui.Color.init(216, 203, 240, 255);
    c[@intFromEnum(microui.ColorId.button_focus)] = microui.Color.init(216, 203, 240, 255);
    c[@intFromEnum(microui.ColorId.border)] = microui.Color.init(0, 0, 0, 0);
    ctx.style.padding = 22;
    ctx.style.spacing = 10;
}
