//! ★ 应用代码入口：界面需要重绘时，框架调用一次 onFrame。
//!
//! 坐标单位是 dp，原点在左上角；u.width / u.height 是当前可用区域的宽高（dp）。
//! 界面状态（计数、开关等）直接存模块级变量，每次重绘读取并重新绘制整页即可。
//!
//! 流式布局（控件自动向下排、水平居中）：
//!   u.flow(y)             设定整列的起点 y
//!   u.title(文字)         站位标题（26dp）
//!   u.caption(文字)       说明文字（14dp）
//!   u.button(文字)        自动宽度的胶囊按钮，点击这一帧返回 true
//!   u.gap(dp)             增加竖直空隙
//!
//! 精确绘制（自己给坐标）：
//!   u.text(文字, x, y, 颜色)
//!   u.centerText(文字, x, 宽, y, 颜色)
//!   u.rect(x, y, 宽, 高, 颜色)
//!   u.roundRect(x, y, 宽, 高, 圆角, 颜色)
//!   u.buttonAt(文字, x, y, 宽, 高)
//!
//! 颜色可用 ui.bg / surface / ink / sub / accent / white，
//! 也可以 ui.Color.init(r, g, b, a) 自定义。
//! 每帧由 core/entry.zig 调用，绘制细节在 core/ui.zig。

const std = @import("std");
const ui = @import("ui");

var taps: usize = 0; // 点了几次按钮

pub fn onFrame(u: *ui.Ui) void {
    // 整列内容大致居中：从屏幕中间偏上一点开始往下排
    u.flow(@divTrunc(u.height, 2) - 62);

    u.title("Hello World!");
    if (u.button("点我")) taps += 1;

    var buf: [64]u8 = undefined;
    const tip = if (taps == 0)
        "点一下试试"
    else
        std.fmt.bufPrint(&buf, "已经点了 {d} 次", .{taps}) catch "";
    u.caption(tip);
}
