//! 游戏 APK 的安卓入口（固定文件，一般不用改）。
//!
//! SDLActivity 加载 libmicrozig.so 后调用这里导出的 SDL_main，
//! 再由 core/game.zig 跑主循环：每帧调用 app.onFrame。
//! 业务代码写在 app.zig。

const std = @import("std");
const game = @import("game");
const app = @import("app");

export fn SDL_main(argc: c_int, argv: [*][*:0]u8) c_int {
    _ = argc;
    _ = argv;
    game.run(.{
        .title = "游戏",
        .on_frame = app.onFrame,
    });
    return 0;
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
