//! 应用 APK 的安卓入口（固定文件，一般不用改）。
//!
//! Java 壳 org.libsdl.app.ViewActivity 在 View.onDraw 里调用 nativeFrame：
//!   1. nativeStart 记录屏幕密度；
//!   2. nativeFrame 调 ui.begin → app.onFrame → 把绘制指令拷进 Java 的 byte[]；
//!   3. nativeSetClick 把点击命中的按钮序号交给下一帧。
//! 导出的符号名由 Java 类名决定，改壳类名时这里要同步改。

const std = @import("std");
const ui = @import("ui");
const app = @import("app");

/// JNIEnv 的第一个字段是指向函数表的指针（JNINativeInterface*）。
const JniEnv = extern struct {
    table: [*]const *const anyopaque,
};

/// JNINativeInterface.SetByteArrayRegion 的序号（见 NDK jni.h）。
const JNI_SET_BYTE_ARRAY_REGION = 208;

/// 把一帧指令拷进 Java 的 byte[]。
fn setByteArrayRegion(env: ?*anyopaque, arr: ?*anyopaque, start: c_int, n: c_int, src: [*]const u8) void {
    const e: *const JniEnv = @ptrCast(@alignCast(env.?));
    const call: *const fn (?*anyopaque, ?*anyopaque, c_int, c_int, [*]const u8) callconv(.c) void =
        @ptrCast(@alignCast(e.table[JNI_SET_BYTE_ARRAY_REGION]));
    call(env, arr, start, n, src);
}

/// View 尺寸变化：记下屏幕密度（坐标仍按 dp 写，出口再换算像素）。
export fn Java_org_libsdl_app_ViewActivity_nativeStart(
    env: ?*anyopaque,
    cls: ?*anyopaque,
    w: c_int,
    h: c_int,
    density: f32,
) callconv(.c) void {
    _ = env;
    _ = cls;
    _ = w;
    _ = h;
    ui.setDensity(density);
}

/// 画一帧：返回写入 out 的字节数。
export fn Java_org_libsdl_app_ViewActivity_nativeFrame(
    env: ?*anyopaque,
    cls: ?*anyopaque,
    w: c_int,
    h: c_int,
    out: ?*anyopaque,
) callconv(.c) c_int {
    _ = cls;
    var u = ui.begin(w, h);
    app.onFrame(&u);
    u.end();
    const data = ui.bytes();
    setByteArrayRegion(env, out, 0, @intCast(data.len), data.ptr);
    return @intCast(data.len);
}

/// 点击命中的按钮序号（-1 = 没点中），只在下一帧生效。
export fn Java_org_libsdl_app_ViewActivity_nativeSetClick(
    env: ?*anyopaque,
    cls: ?*anyopaque,
    index: c_int,
) callconv(.c) void {
    _ = env;
    _ = cls;
    ui.setClick(index);
}

// 安卓动态库若不链接 libc，std 会留下一个未定义的 getauxval 强引用，
// dlopen 时报 "cannot locate symbol \"getauxval\"" 直接闪退。
// 这里以弱符号补上实现：共享库没有启动代码填充 auxv，读不到就返回 0
// （与 std 对可执行文件的处理一致；进程里真正的 libc.getauxval 不受影响）。
comptime {
    @export(&getauxvalShim, .{ .name = "getauxval", .linkage = .weak });
}

fn getauxvalShim(index: usize) callconv(.c) usize {
    const auxv = std.os.linux.elf_aux_maybe orelse return 0;
    var i: usize = 0;
    // AT_NULL 就是 0，直接写字面量：std.elf.AT 在 Zig 0.16 里不存在，引用会编译失败
    while (auxv[i].a_type != 0) : (i += 1) {
        if (auxv[i].a_type == index) return auxv[i].a_un.a_val;
    }
    return 0;
}
