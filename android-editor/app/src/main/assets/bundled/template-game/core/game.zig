//! 轻量游戏框架（SDL3 + SDL_ttf）：窗口、60fps 循环、触摸、清屏、矩形、文字。
//!
//! 使用方式（见 app.zig）：
//!   pub fn onFrame(g: *game.Game) void { ... }
//!   entry.zig 里调用 game.run(.{ .title = "游戏", .on_frame = app.onFrame });
//!
//! 坐标单位是 dp（与安卓密度无关），原点在左上角、状态栏下方。
//! g.dt 是距上一帧的秒数（已限制最大值，切后台回来不会一次跳太远）。
//! 触摸：g.touch_down 当前是否按住；g.touch_x / touch_y 最后位置；
//!       g.tapped 本帧松手时为 true（适合做按钮、计分等）。
//!
//! 文字目前是固定 20dp 字号，按整段文本缓存纹理；改文字内容会触发重新栅格化。
//! 需要更复杂的绘制（贴图、旋转、音频）时，在 sdl3_android.zig 里补 SDL 绑定即可。

const std = @import("std");
const sdl = @import("sdl3_android");

const font_bytes = @embedFile("font.ttf");

/// 文字字号（dp）
const text_dp: f32 = 20;
/// 每帧最多推进的秒数，避免切后台回来后物理量一次跳太远
const max_dt: f32 = 0.05;

pub const Color = struct {
    r: u8,
    g: u8,
    b: u8,
    a: u8 = 255,

    pub fn init(r: u8, g: u8, b: u8, a: u8) Color {
        return .{ .r = r, .g = g, .b = b, .a = a };
    }

    fn sdlColor(self: Color) sdl.SDL_Color {
        return .{ .r = self.r, .g = self.g, .b = self.b, .a = self.a };
    }

    fn key(self: Color) u32 {
        return (@as(u32, self.r) << 24) | (@as(u32, self.g) << 16) |
            (@as(u32, self.b) << 8) | @as(u32, self.a);
    }
};

// 常用颜色
pub const black = Color.init(16, 18, 24, 255);
pub const white = Color.init(238, 238, 244, 255);
pub const gray = Color.init(150, 152, 162, 255);
pub const accent = Color.init(103, 80, 164, 255);

pub const FrameFn = *const fn (g: *Game) void;

pub const Options = struct {
    title: [:0]const u8 = "游戏",
    on_frame: FrameFn,
};

var window: *sdl.SDL_Window = undefined;
var renderer: *sdl.SDL_Renderer = undefined;
var font: ?*sdl.TTF_Font = null;

var density: f32 = 1.0;
var inset_top: f32 = 0;
/// 窗口逻辑尺寸（dp，含状态栏区域）
var logical_w: i32 = 400;
var logical_h: i32 = 800;

/// 已呈现帧数：SDLActivity 轮询它，首帧后移除启动遮罩
var frames_rendered: u32 = 0;

/// 触摸状态（游戏坐标：dp、已减去顶部安全区）
var active_finger: ?u64 = null;
var touch_x: f32 = 0;
var touch_y: f32 = 0;
var touch_down = false;

/// 一帧的游戏上下文
pub const Game = struct {
    /// 可用区域宽高（dp）
    width: f32,
    height: f32,
    /// 距上一帧的秒数
    dt: f32 = 0,
    /// 当前触摸位置（dp）
    touch_x: f32 = 0,
    touch_y: f32 = 0,
    /// 当前是否按住
    touch_down: bool = false,
    /// 本帧是否完成一次点击（按下并松手）
    tapped: bool = false,

    /// 用纯色清屏，通常每帧先调它。
    pub fn clear(self: *Game, color: Color) void {
        _ = self;
        _ = sdl.setRenderDrawColor(renderer, color.r, color.g, color.b, color.a);
        _ = sdl.renderClear(renderer);
    }

    /// 画一个实心矩形，(x, y) 是左上角。
    pub fn rect(self: *Game, x: f32, y: f32, w: f32, h: f32, color: Color) void {
        _ = self;
        if (w <= 0 or h <= 0) return;
        var r = sdl.SDL_FRect{
            .x = x * density,
            .y = (y + inset_top) * density,
            .w = w * density,
            .h = h * density,
        };
        _ = sdl.setRenderDrawColor(renderer, color.r, color.g, color.b, color.a);
        _ = sdl.renderFillRect(renderer, &r);
    }

    /// 画一行文字，(x, y) 是文字左上角；字号固定 20dp。
    pub fn text(self: *Game, s: []const u8, x: f32, y: f32, color: Color) void {
        _ = self;
        if (s.len == 0) return;
        const e = textEntry(s, color) orelse return;
        var dst = sdl.SDL_FRect{
            .x = x * density,
            .y = (y + inset_top) * density,
            .w = @floatFromInt(e.w),
            .h = @floatFromInt(e.h),
        };
        _ = sdl.renderTexture(renderer, e.tex.?, null, &dst);
    }
};

// ===================== 文字纹理缓存 =====================

const TextEntry = struct {
    text: [96]u8 = undefined,
    len: usize = 0,
    color: u32 = 0,
    tex: ?*sdl.SDL_Texture = null,
    w: i32 = 0,
    h: i32 = 0,
    used: bool = false,
};

var text_cache: [16]TextEntry = @splat(.{});
var cache_next: usize = 0;

/// 找到（或生成）一段文字的纹理；超过 96 字节的文字不缓存也不绘制。
fn textEntry(s: []const u8, color: Color) ?*TextEntry {
    if (s.len > 96) return null;
    const key = color.key();
    for (&text_cache) |*e| {
        if (e.used and e.len == s.len and e.color == key and
            std.mem.eql(u8, e.text[0..e.len], s)) return e;
    }
    const fnt = font orelse return null;
    const surf = sdl.ttf_render_text_blended(fnt, s.ptr, s.len, color.sdlColor()) orelse return null;
    defer sdl.destroySurface(surf);
    const tex = sdl.createTextureFromSurface(renderer, surf) orelse return null;
    _ = sdl.setTextureBlendMode(tex, sdl.SDL_BLENDMODE_BLEND);
    _ = sdl.setTextureScaleMode(tex, sdl.SDL_SCALEMODE_NEAREST);

    const e = &text_cache[cache_next % text_cache.len];
    cache_next +%= 1;
    if (e.tex) |old| sdl.destroyTexture(old);
    e.len = s.len;
    @memcpy(e.text[0..s.len], s);
    e.color = key;
    e.tex = tex;
    e.w = surf.w;
    e.h = surf.h;
    e.used = true;
    return e;
}

// ===================== 启动与主循环 =====================

/// 启动游戏主循环，直到窗口关闭。
pub fn run(opt: Options) void {
    if (!sdl.init(sdl.SDL_INIT_VIDEO)) return;

    var win: ?*sdl.SDL_Window = null;
    var rr: ?*sdl.SDL_Renderer = null;
    if (!sdl.createWindowAndRenderer(opt.title.ptr, 0, 0, 0, &win, &rr)) return;
    window = win.?;
    renderer = rr.?;
    density = sdl.getWindowDisplayScale(window);
    if (!(density >= 1.0)) density = 1.0;
    if (density > 4.0) density = 4.0;
    syncMetrics();

    if (sdl.ttf_init()) {
        const io = sdl.ioFromConstMem(font_bytes, font_bytes.len);
        if (io) |stream| {
            font = sdl.ttf_open_font_io(stream, true, text_dp * density);
        }
    }

    var last = sdl.getTicks();
    while (true) {
        var tapped = false;
        var e: sdl.SDL_Event = undefined;
        while (sdl.pollEvent(&e)) {
            switch (e.type) {
                sdl.SDL_EVENT_QUIT => return,
                sdl.SDL_EVENT_FINGER_DOWN => {
                    active_finger = e.finger.finger_id;
                    touch_down = true;
                    setTouch(e.finger.x, e.finger.y);
                },
                sdl.SDL_EVENT_FINGER_MOTION => {
                    const f = active_finger orelse continue;
                    if (f != e.finger.finger_id) continue;
                    setTouch(e.finger.x, e.finger.y);
                },
                sdl.SDL_EVENT_FINGER_UP => {
                    if (active_finger == null) continue;
                    active_finger = null;
                    touch_down = false;
                    tapped = true;
                    setTouch(e.finger.x, e.finger.y);
                },
                else => {},
            }
        }

        const now = sdl.getTicks();
        var dt: f32 = @as(f32, @floatFromInt(now - last)) / 1000.0;
        last = now;
        if (dt > max_dt) dt = max_dt;
        syncMetrics();

        var g = Game{
            .width = @floatFromInt(logical_w),
            .height = @as(f32, @floatFromInt(logical_h)) - inset_top,
            .dt = dt,
            .touch_x = touch_x,
            .touch_y = touch_y,
            .touch_down = touch_down,
            .tapped = tapped,
        };
        opt.on_frame(&g);

        _ = sdl.renderPresent(renderer);
        frames_rendered +%= 1;
        sdl.delay(16);
    }
}

/// 同步窗口逻辑尺寸与顶部安全区（旋转 / 状态栏变化时更新）。
fn syncMetrics() void {
    var pw: c_int = 0;
    var ph: c_int = 0;
    if (!sdl.getWindowSize(window, &pw, &ph) or ph <= 0) return;
    logical_w = @intFromFloat(@round(@as(f32, @floatFromInt(pw)) / density));
    logical_h = @intFromFloat(@round(@as(f32, @floatFromInt(ph)) / density));

    var safe = sdl.SDL_Rect{ .x = 0, .y = 0, .w = 0, .h = 0 };
    if (sdl.getWindowSafeArea(window, &safe)) {
        inset_top = @as(f32, @floatFromInt(safe.y)) / density;
    }
}

/// 归一化触摸坐标（0..1）→ 游戏坐标（dp，已减去顶部安全区）。
fn setTouch(nx: f32, ny: f32) void {
    touch_x = nx * @as(f32, @floatFromInt(logical_w));
    touch_y = ny * @as(f32, @floatFromInt(logical_h)) - inset_top;
}

/// SDLActivity 轮询首帧是否已呈现（0 = 还没，1 = 已有）。
export fn Java_org_libsdl_app_SDLActivity_nativeFrameCount(env: ?*anyopaque, thiz: ?*anyopaque) c_int {
    _ = env;
    _ = thiz;
    return if (frames_rendered > 0) 1 else 0;
}
