# 交接说明 — 断点续传 / 进度显示 / MD5 校验 / 文件名清洗

> 最后更新：2026-09-22（第五轮：重审 v3.0.5 的三次代码提交）
>
> **本文件只记录「当前状态与下一步」。逐条问题清单与验证证据见 `CODE_REVIEW_FINDINGS.md`；
> 改动约束见 `AGENTS.md` 的「后续改动必须遵守的约束」。**

---

## 一、当前状态

规划中的四项功能（断点续传、进度显示、MD5 校验、文件名清洗 P4）与两轮审查发现的
全部 P0/P1/P2 问题（仅 P2-6 有意保留）均已实现，改动已提交。

**这是破坏性协议变更：`VERSION_CODE` = 304，手机端必须同步升级 APK**，否则连接时会明确报版本不一致
（旧版行为是控制通道错位死锁）。

**已于 2026-09-15 发布 `v3.0.5`（协议 304，最新）**：一轮代码审查的修复（校验期间控制通道并发写、除零、
文件名按 UTF-8 字节截断、检查点 mtime 守卫、校验心跳、fd/socket/缓冲块泄漏等）+ 对传时的校验开关。
手机端与 PC 端需同时用 v3.0.5（或同时用旧版），不能混。

更早的 `v3.0.4`（协议 303）含断点续传加固、文件名清洗、校验失败文件名清单、读超时看门狗、#113/#84 修复，
不再发 antutu-turbo 变体。

补充修复（第四轮之后，均不在 `core/`，无需双端同步）：

- **#113 长文件名崩溃**：`IOServiceImpl.openReadableFile` / `createAndOpenWriteableFile` 失败返回 null，
  而 `DroidReadFileCall.openFile` / `DroidWriteFileCall.createAndOpenFile` 直接 `pfd.getFileDescriptor()`
  → NPE（报错里连文件名都没有）。改为判空后抛 `IOException("cannot open file for reading/writing: " + path)`。
- **#84 堆外内存 OOM**：`HFXClient.connect` 依赖 `createBuffer` 「失败返回 null」的契约走 `onOOM` 提示，
  但 `JdkHFXClient.createBuffer` 直接放行 `OutOfMemoryError`，整个 JVM 带栈崩掉。加 try/catch 返回 null。
  缓冲区是堆外内存，上限等于 `-Xmx`（除非显式设 `-XX:MaxDirectMemorySize`）。

## 二、验证过的 / 未验证的

已验证：

| 项 | 方式 |
|----|------|
| PC 全量编译 + jar 冒烟（`java -jar -v`） | 本地 javac，且已由 `build.yml` 的 `pc` 任务在每次 push 上自动复查 |
| `core/` 与 `nio/` 双端逐字节一致 | `diff -r`；同样已进 `build.yml` 的 `pc` 任务 |
| Android `core/` 单独编译 | javac（免 SDK） |
| 水位线、truncate、空文件、文件名清洗/去重、看门狗超时、心跳帧、mtime 守卫、cancel 幂等、发送侧 shutdown 幂等 | `HybridFileXfer-PC/test/WatermarkProbe.java` 场景 1–9 全过（退出码 0）；断言有效性的反证也做过；已进 `pc` 任务 |
| 缓冲区块分配失败降级（#84） | `HybridFileXfer-PC/test/BufferOomProbe.java` 2/2 通过；反证：去掉 catch 后该探针以退出码 1 报出泄漏的 `OutOfMemoryError`；已进 `pc` 任务 |
| `-x/--checksum` 参数解析与帮助文案 | `java -cp "libs/annotations-24.0.1.jar;out" top.weixiansen574.hybridfilexfer.Main --checksum -h`（**主类须写全限定名**，写 `Main` 会 `ClassNotFoundException`） |
| `SO_TIMEOUT` 对 NIO 阻塞读无效、`close()` 可解除阻塞 | 两个独立探针实测 |
| 握手字段对称性、协议版本门 | 人工核对（无自动化手段） |
| Android 完整构建（含 `droidcore/`、CMake、R8、lintVital） | `build.yml` 的 `build` 任务，本次已通过 |

**未验证（接手第一件事）**：

1. `droidcore/`（Android 平台层）本地无法验证。
   **Android 侧一律不要本地构建**：不装 SDK/NDK/Gradle、不产 APK，全部交给 GitHub Actions
   （push 自动触发 `build.yml`，手工需要时用 `gh run list` / Actions 页面看结果）。
   本地唯一允许的是**不依赖 SDK 的 `core/` javac 类型检查**（仅编译 `core/**` + `nio/**` 到临时目录，
   不需要 ANDROID_HOME，也不产生任何 Android 产物）。
   已做的人工核对：`Config` 的 import 已补、`deviceId()` 三处覆写签名一致、无遗留旧签名调用。
2. **没有跑过双端真机传输**。需要实测的场景：
   - 传文件夹（握手清单 / 进度分母 / 子文件续传与校验）；
   - 传输中途拔线 → 重连续传（水位线不得越空洞，进度从断点起算）；
   - 同名文件改小后重传（尾部旧数据不得残留）；
   - **换连接方式续传**：`-c adb` 传一半 → 换 `-c <局域网IP>` 重连，应仍命中检查点（稳定设备标识生效）；
   - 含 `:` `?` `*` 等字符的 Android 文件名传到 Windows（不得再失败，且续传可用）；
   - `-x/--checksum` 全链路（含故意改坏接收端文件，确认能列出失败文件名）。
3. 校验看门狗的 10 分钟无进展阈值未在真机长传输上验证（正常大文件 MD5 不应触发）。
   本次把应答方自己的看门狗也接上了心跳（`watchdog.touch()` + 发帧），但**没有自动化测试**：
   要测需要可注入的超时阈值（现在写死在 `CHECKSUM_STALL_TIMEOUT_MS`）。
4. 检查点 mtime 守卫（`目标文件 mtime <= entry.timestamp`）在真机上的假阳性：
   两端时钟偏差、强杀/断电后重连、以及「换连接方式续传」是否仍能命中（预期：命不中则全量重传，不损坏数据）。

## 三、仍未做（有意保留）

- P2-6 发送方进度语义（「已读入队列」而非「已发出」，缓冲池有界故滞后有界）；
- P2-4 校验状态只保留最近一次传输（`HFXService.receiverSide` / `transferToSource`），连传两批只能校验后一批；
- P2-8 `core/` 双端逐字节镜像（各约 2600 行），每处修改要改两遍（P15 抽模块才能解决）；
- 校验无逐文件进度（大文件时对话框只有「正在校验文件…」）；
- 服务端无控制通道读循环（P12 双向调度），客户端发起的能力只能挂在现有握手边上；
- P10（日志框架）、P11（暂停/取消、跳过重复文件、传输历史）、P12（PC GUI、TF 卡）、
  P13（分块可配置、双轨性能）、P15（抽模块、Gradle、正式单元测试）。

## 四、已清理 / 待清理

已清理：

- 4 个已废弃的启动器二进制（`HybridFileXfer-PC/start.c`、`start.exe`、`HybridFileXferLauncher.exe`、
  `HybridFileXferLauncher-linux-x64`，共约 4.1 MB）。交互逻辑已在 `5e33b0c` 移植进
  `HybridFileXferLauncher/Program.cs`，CI 从源码构建后命名为 `start.exe` 才入包，这 4 个文件无人引用。
- `release.yml` 的 `pc-linux` 不再用 `curl` 现下 annotations（改用 vendor 的 `libs/`，
  仓库里已无联网构建依赖）；两个 PC 任务都从 tag 自动同步 `-v` 的版本号。

待清理：

- `HybridFileXfer-Android/app/build.gradle` 的 `versionName "3.0.0 - beta"` 仅为本地构建默认值，
  发版时由 `release.yml` 按 tag 覆盖。

## 五、第五轮重审（2026-09-22）

重审对象：`v3.0.5` 的三次代码提交（`2f67b3c` / `697eb49` / `487b2f7`）。
**单个修复的质量是好的**（真问题、有反证、文档同步），但发现**横切一致性不足**——
同类缺陷只修了写侧 / 一半的错误路径。证据见 `CODE_REVIEW_FINDINGS.md` 的「第五轮」。

### 已修（本次，未发版，无协议变更）

| 级别 | 问题 | 位置 | 修法 |
|------|------|------|------|
| P1 | 发送侧缓冲块回收**不幂等且不清空队列** → 池内重复引用 | `ReadFileCall.recycleAllBuffer()` | 加 `buffersRecycled` 幂等标记 + 回收后 `deque.clear()`（`synchronized`）|
| P2 | catch 里判空判错对象 → 标记块/文件夹块触发 NPE，顶掉原始异常并跳过 `shutdownByConnectionBreak()` | `SendFileCall` catch | 判空改为 `fileBlock != null && fileBlock.data != null`；`ReadFileCall.recycleBuffer()` 也补了 null 守卫 |
| P3 | `md5Hex` 注释与实现不符 | `core/Utils.java` | 注释改为「每次 `read()` 返回就回调」并说明小读法的后果（纯注释） |

**反证（两轮实证）**：探针新增场景 9，把「修复前」的 `ReadFileCall` 单独编译后置于 classpath 前段遮蔽修复版 →
自检以退出码 1 报出 4 条 FAIL（`第二次 shutdown 不重复入池（实际 4）`、
`池内无重复引用（2 个实例 / 4 项）`、`队列里不再残留带缓冲块的块（残留 2）`、
`归还 null data 不应抛异常，实际抛了 NullPointerException`）；换回修复版后场景 1–9 全过、退出码 0。

### 仍未修（P3，低影响，留待日后）

| 问题 | 位置 | 备注 |
|------|------|------|
| 错误路径的「在途缓冲块」不回收 | `ReadFileCall.readToDeque()`（`channel.read` 抛错 / 源文件被截断）、`ReceiveFileCall.call()`（EOF/IOException） | 与 `697eb49` #5、`487b2f7` P2-2 同类，但只修了写侧与发送侧。每次失败漏 1 块（Android 为 1MB native） |
| 客户端控制循环 `switch` 无 `default` | `HFXClient.start()` | `2f67b3c` 的提交信息已指出（帧错位后按错误长度一直读下去），未落地；补 `default: throw new IOException(...)` 成本极低 |
| `HFXService.java` 末行无换行 | `core/HFXService.java` | 纯风格 |

**已确认无问题**（人工核对，无自动化手段）：客户端 `writeBoolean(requestChecksumOnTransfer)` 与服务端
`readBoolean()` 在握手流中的位置严格对称（都在 `writeInt(fileSystem)` / `writeUTF(homeDir)` 之后）；
校验心跳的「应答方 `touch()` + 发帧」两侧已一致；`closeAcceptedConnections(accepted)` 显式传参确实修掉了
局部变量遮蔽（三个调用点都在 `this.connections` 赋值之前）。
