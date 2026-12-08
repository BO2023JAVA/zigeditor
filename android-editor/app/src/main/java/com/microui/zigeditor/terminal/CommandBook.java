package com.microui.zigeditor.terminal;

import java.util.ArrayList;
import java.util.List;

/**
 * 终端命令速查表：Bash 常用命令 + Zig 常用命令。
 * 只做展示，说明里带上最常用的参数，方便在手机上随手查。
 */
final class CommandBook {

    /** 一条命令：命令写法 + 中文说明。 */
    static final class Entry {
        final String name;
        final String desc;

        Entry(String name, String desc) {
            this.name = name;
            this.desc = desc;
        }
    }

    private CommandBook() { }

    private static void add(List<Entry> list, String name, String desc) {
        list.add(new Entry(name, desc));
    }

    /** Bash / Linux 常用命令。 */
    static List<Entry> bash() {
        List<Entry> l = new ArrayList<>();

        // 目录与文件
        add(l, "ls [选项] [目录]", "列出目录内容：-l 详细信息，-a 含隐藏文件，-h 易读大小");
        add(l, "cd [目录]", "切换目录：cd ~ 回家目录，cd .. 上一级，cd - 回到上一个目录");
        add(l, "pwd", "显示当前所在的完整路径");
        add(l, "mkdir [-p] 目录", "新建目录；-p 自动创建多级目录");
        add(l, "rmdir 目录", "删除空目录");
        add(l, "rm [-rf] 文件或目录", "删除文件；-r 删目录，-f 不提示强制删除（慎用）");
        add(l, "cp [-r] 源 目标", "复制文件；复制目录要加 -r");
        add(l, "mv 源 目标", "移动文件或目录，也可用来重命名");
        add(l, "ln -s 源 链接名", "创建软链接（类似快捷方式）");
        add(l, "touch 文件", "创建空文件，或更新文件修改时间");
        add(l, "find 目录 -name \"*.zig\"", "按名称/类型/大小查找文件，可配合 -exec 执行命令");
        add(l, "tree [-L 2]", "树形显示目录结构；没装可用 apt install tree");
        add(l, "du -sh 目录", "统计目录占用的磁盘空间");
        add(l, "df -h", "查看磁盘剩余空间");
        add(l, "stat 文件", "查看文件大小、时间、权限等详细信息");
        add(l, "file 文件", "判断文件类型（文本、ELF、压缩包等）");
        add(l, "basename 路径 / dirname 路径", "取路径里的文件名 / 目录名");

        // 查看与文本处理
        add(l, "cat 文件", "一次性输出文件全部内容");
        add(l, "less 文件", "分页查看文件；q 退出，/关键词 搜索，空格翻页");
        add(l, "head -n 20 文件", "查看文件前 20 行");
        add(l, "tail -n 20 文件", "查看文件后 20 行；tail -f 实时跟踪日志");
        add(l, "wc -l 文件", "统计行数、单词数、字节数");
        add(l, "grep \"文本\" 文件", "搜索文本：-r 递归目录，-n 显示行号，-i 忽略大小写");
        add(l, "sed 's/旧/新/g' 文件", "替换文本；加 -i 直接改文件");
        add(l, "awk '{print $1}' 文件", "按列处理文本，$1 表示第一列");
        add(l, "sort 文件", "按行排序（-n 按数字，-r 倒序）");
        add(l, "uniq 文件", "去除相邻重复行，通常先 sort 再 uniq");
        add(l, "diff 文件1 文件2", "比较两个文件的差异");
        add(l, "nano 文件", "简单的文本编辑器；没装可用 apt install nano");
        add(l, "vim 文件", "功能强大的编辑器；没装可用 apt install vim");

        // 压缩与解压
        add(l, "tar -czf 包.tar.gz 目录", "打包并用 gzip 压缩（c 创建，z gzip，f 文件名）");
        add(l, "tar -xzf 包.tar.gz", "解压 .tar.gz 到当前目录，加 -C 目录 可指定位置");
        add(l, "tar -tzf 包.tar.gz", "只列出压缩包内容，不解压");
        add(l, "tar -cjf 包.tar.bz2 目录", "打包成 bzip2 格式，解压用 tar -xjf");
        add(l, "zip -r 包.zip 目录", "生成 zip 压缩包，-r 包含子目录");
        add(l, "unzip 包.zip [-d 目标目录]", "解压 zip 文件");
        add(l, "gzip 文件 / gunzip 文件.gz", "单文件 gzip 压缩 / 解压");
        add(l, "xz -z 文件 / xz -d 文件.xz", "高压缩率压缩 / 解压");
        add(l, "zstd 文件 / zstd -d", "速度快的压缩 / 解压；没装可用 apt install zstd");

        // 权限与用户
        add(l, "chmod +x 文件", "增加可执行权限；chmod 755 文件 设置常用权限");
        add(l, "chown 用户:组 文件", "修改文件属主和属组（一般需 root）");
        add(l, "whoami", "显示当前用户名");
        add(l, "id", "显示当前用户的 UID、GID 和所属组");
        add(l, "sudo 命令", "以 root 身份执行命令（本终端默认已是 root）");
        add(l, "passwd", "修改当前用户密码");
        add(l, "umask", "查看或设置新建文件的默认权限");

        // 进程与系统
        add(l, "ps aux", "查看当前所有进程");
        add(l, "top", "实时查看进程、CPU、内存占用；q 退出");
        add(l, "kill PID", "结束指定进程；kill -9 PID 强制结束");
        add(l, "pkill 名称", "按进程名结束进程，如 pkill zig");
        add(l, "free -h", "查看内存和交换分区使用情况");
        add(l, "uptime", "查看运行时长和系统负载");
        add(l, "uname -a", "查看内核和系统架构信息");
        add(l, "date", "显示当前日期时间");
        add(l, "clear", "清屏，也可以按 Ctrl+L");
        add(l, "history", "查看历史命令；!! 重复上一条命令");
        add(l, "which 命令", "查看命令所在的路径");
        add(l, "man 命令", "查看命令手册；没装可用 apt install man-db");
        add(l, "echo 文本", "输出文本或变量，如 echo $HOME");
        add(l, "export 变量=值", "设置环境变量，如 export PATH=$PATH:/opt/zig");
        add(l, "source 脚本", "在当前 shell 中执行脚本（让变量生效）");
        add(l, "alias 别名='命令'", "给命令起别名，如 alias ll='ls -l'");
        add(l, "env", "查看所有环境变量");
        add(l, "sleep 秒", "延时指定秒数");

        // 网络
        add(l, "ping 地址", "测试网络连通性（容器内可能受限）");
        add(l, "curl URL", "请求网页或接口；-O 保存文件，-L 跟随跳转");
        add(l, "wget URL", "下载文件，-O 文件名 指定保存名");
        add(l, "ip addr / ifconfig", "查看网卡和 IP 地址");
        add(l, "ss -tlnp / netstat -tlnp", "查看正在监听的端口");
        add(l, "ssh 用户@主机", "远程登录另一台机器");
        add(l, "scp 文件 用户@主机:路径", "通过 SSH 复制文件到远程");

        // 包管理（Ubuntu）
        add(l, "apt update", "更新软件源索引，安装前建议先执行");
        add(l, "apt install 包名", "安装软件包，如 apt install nano");
        add(l, "apt remove 包名", "卸载软件包");
        add(l, "apt search 关键词", "搜索可安装的软件包");
        add(l, "apt list --installed", "列出已安装的软件包");
        add(l, "dpkg -i 包.deb", "安装本地 .deb 安装包");
        return l;
    }

    /** Zig 常用命令。 */
    static List<Entry> zig() {
        List<Entry> l = new ArrayList<>();
        add(l, "zig version", "显示当前使用的 Zig 版本");
        add(l, "zig init", "在当前目录生成 build.zig、build.zig.zon 和 src/main.zig 模板");
        add(l, "zig build", "按 build.zig 执行默认构建步骤，产物在 zig-out/");
        add(l, "zig build run", "构建并运行 build.zig 里的 run 步骤（原生项目常用）");
        add(l, "zig build test", "构建并运行测试步骤");
        add(l, "zig build -Doptimize=ReleaseFast", "指定优化模式：Debug / ReleaseSafe / ReleaseFast / ReleaseSmall");
        add(l, "zig build -Dtarget=aarch64-linux", "交叉编译到指定目标平台");
        add(l, "zig build --summary all", "构建结束后打印各步骤耗时和缓存命中情况");
        add(l, "zig build-exe src/main.zig", "不经过 build.zig，直接把源文件编译成可执行文件");
        add(l, "zig build-lib -dynamic src/main.zig", "编译动态库；配合 -femit-bin=libxxx.so 指定输出");
        add(l, "zig run src/main.zig", "编译单个文件并立即运行");
        add(l, "zig test src/main.zig", "编译并运行文件里的测试");
        add(l, "zig fmt 文件或目录", "格式化 Zig 源码（--check 只检查不改）");
        add(l, "zig env", "显示 Zig 的安装路径、缓存目录、目标平台等环境信息");
        add(l, "zig targets", "列出支持的目标平台和 CPU 特性");
        add(l, "zig cc 文件.c", "用 Zig 自带的 clang 编译 C（可交叉编译）");
        add(l, "zig c++ 文件.cpp", "用 Zig 自带的 clang++ 编译 C++");
        add(l, "zig translate-c 头文件.h", "把 C 头文件翻译成 Zig 代码");
        add(l, "zig fetch --save URL", "下载依赖并写入 build.zig.zon");
        add(l, "zig ast-check 文件.zig", "只做语法和 AST 检查，不生成代码");
        return l;
    }
}
