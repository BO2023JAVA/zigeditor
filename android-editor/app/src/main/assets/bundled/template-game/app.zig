//! ★ 游戏代码入口：框架每秒约 60 次调用 onFrame。
//!
//! 坐标单位 dp，原点在左上角、状态栏下方；g.width / g.height 是可用区域。
//! 每帧流程：g.clear 清屏 → 更新状态 → 用 g.rect / g.text 绘制。
//!
//! 常用接口（core/game.zig）：
//!   g.clear(颜色)                    纯色清屏，一般每帧第一句
//!   g.rect(x, y, 宽, 高, 颜色)       实心矩形
//!   g.text(文字, x, y, 颜色)         一行文字（固定 20dp）
//!   g.dt                             距上一帧的秒数，做匀速运动乘它
//!   g.touch_down / g.touch_x / g.touch_y   当前触摸状态与位置
//!   g.tapped                         本帧松手时为 true，适合点击计分
//!
//! 颜色：game.black / white / gray / accent，或 game.Color.init(r, g, b, a)。
//! 入口与主循环在 core/entry.zig 与 core/game.zig。

const std = @import("std");
const game = @import("game");

var x: f32 = 60;
var y: f32 = 120;
var vx: f32 = 180;
var vy: f32 = 140;
var taps: usize = 0;

pub fn onFrame(g: *game.Game) void {
    g.clear(game.black);

    // 方块按速度移动，碰到边缘反弹
    x += vx * g.dt;
    y += vy * g.dt;
    const size: f32 = 56;
    if (x < 0) {
        x = 0;
        vx = @abs(vx);
    } else if (x + size > g.width) {
        x = g.width - size;
        vx = -@abs(vx);
    }
    if (y < 0) {
        y = 0;
        vy = @abs(vy);
    } else if (y + size > g.height) {
        y = g.height - size;
        vy = -@abs(vy);
    }
    g.rect(x, y, size, size, game.accent);

    if (g.tapped) taps += 1;

    var buf: [64]u8 = undefined;
    const tip = std.fmt.bufPrint(&buf, "点击次数 {d}", .{taps}) catch "";
    g.text(tip, 24, 24, game.white);
    g.text("点击任意位置计数", 24, 56, game.gray);
}
