//! 绘制层：把界面写成绘制指令，交给 Java 的 View 在 Canvas 上执行。
//!
//! 坐标与尺寸单位都是 dp，原点在左上角。文字大小也用 dp。
//! 每帧由 core/entry.zig 调 begin，业务在 app.onFrame 里写控件，帧末统一提交。
//!
//! 流式布局（自动向下排、水平居中）：
//!   u.flow(top)            设定整列的起点 y
//!   u.gap(dp)              增加竖直空隙
//!   u.title(文字)          居中标题，26dp
//!   u.caption(文字)        居中说明，14dp
//!   u.button(文字)         40dp 高、宽度随文字自适应的胶囊按钮
//!
//! 精确绘制：
//!   u.text(文字, x, y, 颜色)
//!   u.centerText(文字, x, 宽, y, 颜色)
//!   u.rect(x, y, 宽, 高, 颜色)
//!   u.roundRect(x, y, 宽, 高, 圆角, 颜色)
//!   u.buttonAt(文字, x, y, 宽, 高)
//!   u.buttonColor(文字, x, y, 宽, 高, 底色, 文字色)
//!
//! 点击流程：Java 命中测试后把按钮序号回传给 entry，下一帧 button 返回 true。
//! 按钮按调用顺序编号，因此 onFrame 里的按钮顺序要保持稳定（不要条件性跳过）。

const OP_RECT: u32 = 1;
const OP_ROUND: u32 = 2;
const OP_TEXT: u32 = 3;
const OP_BUTTON: u32 = 4;

/// 颜色：RGBA，默认不透明。
pub const Color = struct {
    r: u8,
    g: u8,
    b: u8,
    a: u8 = 255,

    pub fn init(r: u8, g: u8, b: u8, a: u8) Color {
        return .{ .r = r, .g = g, .b = b, .a = a };
    }

    fn argb(self: Color) u32 {
        return (@as(u32, self.a) << 24) | (@as(u32, self.r) << 16) |
            (@as(u32, self.g) << 8) | @as(u32, self.b);
    }
};

// 常用颜色：ui.ink / ui.accent 这样直接用（Material 3 浅色配色）
pub const bg = Color.init(254, 247, 255, 255); // 页面底色 surface
pub const surface = Color.init(247, 242, 250, 255); // 卡片 surface_container_low
pub const ink = Color.init(29, 27, 32, 255); // 正文 on_surface
pub const sub = Color.init(73, 69, 79, 255); // 次要文字 on_surface_variant
pub const accent = Color.init(103, 80, 164, 255); // 强调色 primary
pub const white = Color.init(255, 255, 255, 255);

const MAX_BYTES = 64 * 1024;

var buf: [MAX_BYTES]u8 = undefined;
var used: usize = 0;
var density: f32 = 1.0;
var pending_click: i32 = -1;
var button_count: i32 = 0;

/// Java 侧传入屏幕密度；之后的 dp 坐标都按它换算成像素。
pub fn setDensity(d: f32) void {
    density = if (d > 0.1) d else 1.0;
}

/// Java 命中测试后回传的按钮序号，-1 表示没点中。
pub fn setClick(index: i32) void {
    pending_click = index;
}

/// 本帧的绘制指令（供入口拷贝给 Java）。
pub fn bytes() []const u8 {
    return buf[0..used];
}

/// 开始一帧：清空指令、铺满底色，返回画布。
pub fn begin(w_px: i32, h_px: i32) Ui {
    used = 0;
    button_count = 0;
    var u = Ui{
        .width = dpFromPx(w_px),
        .height = dpFromPx(h_px),
    };
    u.rect(0, 0, u.width, u.height, bg);
    return u;
}

pub const Ui = struct {
    /// 屏幕宽高（dp），布局居中时用。
    width: i32,
    height: i32,
    /// 流式布局的下一个控件顶部 y
    cursor_y: i32 = 0,

    /// 结束这一帧。点击序号只用一次，下一帧恢复为未点击。
    pub fn end(self: *Ui) void {
        _ = self;
        pending_click = -1;
    }

    // ===================== 流式布局（推荐） =====================

    pub fn flow(self: *Ui, top: i32) void {
        self.cursor_y = top;
    }

    pub fn gap(self: *Ui, dp: i32) void {
        self.cursor_y += dp;
    }

    /// 居中一行标题。
    pub fn title(self: *Ui, s: []const u8) void {
        emitText(0, self.cursor_y, self.width, 1, 26, ink, s);
        self.cursor_y += 34 + 24;
    }

    /// 居中一行说明文字。
    pub fn caption(self: *Ui, s: []const u8) void {
        emitText(0, self.cursor_y, self.width, 1, 14, sub, s);
        self.cursor_y += 20 + 16;
    }

    /// 流式按钮：宽度按文字自动撑开，水平居中，这一帧被按下时返回 true。
    pub fn button(self: *Ui, label: []const u8) bool {
        const h: i32 = 40;
        const clicked = self.emitButton(0, self.cursor_y, 0, h, 16, accent, white, label);
        self.cursor_y += h + 24;
        return clicked;
    }

    /// 画一行文字，(x, y) 是这行文字的左上角。
    pub fn text(self: *Ui, s: []const u8, x: i32, y: i32, color: Color) void {
        _ = self;
        emitText(x, y, 0, 0, 16, color, s);
    }

    /// 在 [x, x + width] 这段范围里水平居中画一行文字。
    pub fn centerText(self: *Ui, s: []const u8, x: i32, width: i32, y: i32, color: Color) void {
        _ = self;
        emitText(x, y, width, 1, 16, color, s);
    }

    /// 画一个实心方块（按钮底色、卡片、分割线都用它）。
    pub fn rect(self: *Ui, x: i32, y: i32, w: i32, h: i32, color: Color) void {
        _ = self;
        if (w <= 0 or h <= 0) return;
        if (!fits(4 + 5 * 4)) return;
        putU32(OP_RECT);
        putI32(px(x));
        putI32(px(y));
        putI32(px(w));
        putI32(px(h));
        putU32(color.argb());
    }

    /// 画一个圆角方块（Material 3 卡片 / 胶囊按钮）。radius 超过半高半宽时自动收小。
    pub fn roundRect(self: *Ui, x: i32, y: i32, w: i32, h: i32, radius: i32, color: Color) void {
        if (w <= 0 or h <= 0) return;
        var r = radius;
        if (r > @divTrunc(h, 2)) r = @divTrunc(h, 2);
        if (r > @divTrunc(w, 2)) r = @divTrunc(w, 2);
        if (r <= 0) {
            self.rect(x, y, w, h, color);
            return;
        }
        if (!fits(4 + 6 * 4)) return;
        putU32(OP_ROUND);
        putI32(px(x));
        putI32(px(y));
        putI32(px(w));
        putI32(px(h));
        putI32(px(r));
        putU32(color.argb());
    }

    /// 指定位置的按钮（流式布局不够用时才用）。
    pub fn buttonAt(self: *Ui, label: []const u8, x: i32, y: i32, w: i32, h: i32) bool {
        return self.emitButton(x, y, w, h, 16, accent, white, label);
    }

    /// 自定义底色的胶囊按钮（圆角 = 半高，Material 3 填充按钮样式）。
    pub fn buttonColor(self: *Ui, label: []const u8, x: i32, y: i32, w: i32, h: i32,
        fill: Color, text_color: Color) bool
    {
        return self.emitButton(x, y, w, h, 16, fill, text_color, label);
    }

    fn emitButton(self: *Ui, x: i32, y: i32, w: i32, h: i32, size: i32,
        fill: Color, text_color: Color, label: []const u8) bool
    {
        _ = self;
        const pad = (4 - (label.len & 3)) & 3;
        if (!fits(4 + 8 * 4 + label.len + pad)) return false;
        putU32(OP_BUTTON);
        putI32(px(x));
        putI32(px(y));
        putI32(px(w));
        putI32(px(h));
        putI32(px(size));
        putU32(fill.argb());
        putU32(text_color.argb());
        putI32(@intCast(label.len));
        putBytes(label);
        const idx = button_count;
        button_count += 1;
        return idx == pending_click;
    }
};

// ===================== 指令编码（小端 int32） =====================

fn emitText(x: i32, y: i32, w: i32, alignment: i32, size: i32, color: Color, s: []const u8) void {
    const pad = (4 - (s.len & 3)) & 3;
    if (!fits(4 + 7 * 4 + s.len + pad)) return;
    putU32(OP_TEXT);
    putI32(px(x));
    putI32(px(y));
    putI32(px(w));
    putI32(alignment);
    putI32(px(size));
    putU32(color.argb());
    putI32(@intCast(s.len));
    putBytes(s);
}

fn fits(n: usize) bool {
    return used + n <= buf.len;
}

fn putI32(v: i32) void {
    putU32(@bitCast(v));
}

fn putU32(v: u32) void {
    if (used + 4 > buf.len) return;
    buf[used] = @truncate(v);
    buf[used + 1] = @truncate(v >> 8);
    buf[used + 2] = @truncate(v >> 16);
    buf[used + 3] = @truncate(v >> 24);
    used += 4;
}

/// 写 UTF-8 文本，并补到 4 字节对齐（Java 侧按同样规则跳过）。
fn putBytes(s: []const u8) void {
    @memcpy(buf[used..][0..s.len], s);
    used += s.len;
    while (used % 4 != 0) : (used += 1) buf[used] = 0;
}

// ===================== dp → px =====================

fn px(dp_value: i32) i32 {
    return @intFromFloat(@as(f32, @floatFromInt(dp_value)) * density + 0.5);
}

fn dpFromPx(p: i32) i32 {
    return @intFromFloat(@as(f32, @floatFromInt(p)) / density + 0.5);
}
