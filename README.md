# 软件构造实验

将已有的 Java Windows 桌面版《飞机大战》迁移到 Android，并逐步完成界面、音效、本地排行榜、云端排行榜和双人得分对战。本仓库保存《软件构造实践》课程项目的 Android 源码、实验文档和分阶段提交记录。

**实验一至五已完成。** 从主菜单可选择单机难度、进入双人实时得分对战、查看与同步本地/云端全服排行榜、设置服务端地址或开关音乐与音效。

## 项目要完成什么

最终交付一款可以在 Android 手机或模拟器上运行的飞机大战游戏，完成以下功能：

1. **迁移原有玩法**：保留英雄机、敌机、子弹、碰撞计分、道具及不同射击策略，将桌面绘制与鼠标操作改为 Android 绘制与触屏操作。
2. **完善单机体验**：提供简单、普通、困难三种难度选择，完成开始页面、游戏页面、结束流程、背景音乐和战斗音效。
3. **保存游戏成绩**：按难度记录玩家昵称、分数和时间，支持本地排行榜展示与记录管理。
4. **增加两项网络功能**：实现云端排行榜，以及双人同房间开局、实时交换得分和生命状态、最终比较成绩的对战模式。
5. **完成课程交付**：保留分阶段 Git 记录，整理任务书、AI 使用日志、运行截图和结题报告。

## 实验安排与交付内容

下表按课程实验阶段组织后续开发与交付内容。

| 阶段 | 要做的事情 | 交付内容 | 进度 |
| --- | --- | --- | --- |
| 实验一：项目规划 | 分析 Windows 源码的可复用部分和 Android 适配部分，设计至少两项网络功能，明确分工与预期成果 | 开题任务书 | 已完成 |
| 实验二：代码迁移 | 搭建 Android 工程，迁移图片和游戏模型，使用 `SurfaceView` 绘制，接入触屏控制及完整游戏循环 | 可运行源码、四阶段迁移提交、AI 使用日志 | 已完成 |
| 实验三：界面与音效 | 选择三种难度，切换音乐与音效，进入对应场景并查看本局结算 | 难度菜单、游戏页面、原版配乐与音效 | 已完成 |
| 实验四：本地排行榜 | 录入昵称并保存成绩，按难度查询，支持添加、删除和重启后读取 | `ListView`、自定义 `BaseAdapter` 与 SQLite DAO | 已完成 |
| 实验五：网络功能 | 开发云端排行榜服务及客户端，完成双人房间、同步开局、得分与生命状态交换、胜负结算 | 独立 Java 服务端（HTTP 8080 + Socket 8888）、Android 网络模块、云端全服榜同步与双人实时对战 | 已完成 |
| 实验六：扩展完善 | 整合高级敌机、冰冻道具、强化弹道等已有机制，完善扩展玩法与交互体验 | 扩展功能演示 | 待开发 |
| 实验七：联调与结题 | 完成系统联调，整理操作说明、运行截图、核心设计和提交记录 | 最终工程与结题报告 | 待开发 |

## 当前版本能做什么

从难度菜单进入单局游戏后，可以体验以下功能。

- 滚动背景与游戏画面绘制，显示当前难度、得分和生命值。
- 手指按下或拖动屏幕控制英雄机，移动到画面边缘时保持整架飞机可见。
- 自动射击、敌机生成和移动、碰撞判定、击落计分及出界对象清理。
- 道具掉落与效果处理，保留原项目的敌机工厂、射击策略和道具观察者等结构。
- 生命值归零后显示本局难度和得分。输入昵称保存本局成绩后，会打开对应难度的排行榜。也可以直接再玩一局或返回菜单。
- 切到后台或锁屏时暂停绘制与音频。单机返回前台可继续本局，联机若连接中断会提示重新匹配。
- 切换深色模式不会重开对局。窗口尺寸变化时，背景随画布调整，英雄机、敌机、子弹和道具按比例换算位置，本局得分和血量保留。Boss 贴图宽于窗口时居中显示。

实验三按讲义和两份课程示例实现。`MainActivity` 从 XML 加载难度菜单，用控件监听器响应操作，将音频设置保存到 `SharedPreferences`，通过 `Intent` 传递难度和音频设置。参考 `HandlerDemo(1).rar`，对局结束时，游戏线程通过 `Handler.obtainMessage()` 创建消息并用 `sendToTarget()` 发送。消息的 `what` 标识结束事件，`arg1` 是得分，`obj` 是结束时间戳。静态内部类 `GameHandler` 通过弱引用访问 `GameActivity`，在主线程处理结算。页面恢复前台后显示待处理的结算，销毁时关闭已有弹窗。

按实验三讲义，`public class MyMediaPlayer` 封装普通和 Boss 循环配乐（`playBgm` / `playBossBgm` / `stopBossBgm`），Boss 出场时暂停普通配乐，退场后从暂停处继续。`public class MySoundPool` 参考 `Actvity_SoundPool.zip`，使用 `AudioAttributes` 与 `SoundPool.Builder`（10 路并发）预加载 `res/raw` 音效并通过 `soundPoolMap` 映射样本 ID，加载完成后按优先级播放子弹命中、道具拾取、炸弹爆炸和游戏结束音（对未就绪关键音效提供加载完成补播）。`MusicManager` 显式维护开关、暂停与释放状态，在主线程 `Handler` 上顺序分派请求并在退出时释放资源。

`ImageManager` 缓存原始背景图及已加载的难度，同尺寸时复用缩放结果。`AbstractFlyingObject` 对坐标与存活标志使用 `volatile` 保证跨线程可见性。`Game.draw()` 在 `synchronized (holder)` 中用 `lockCanvas()` 取得画布，用抗锯齿画笔绘制，并在 `finally` 中调用 `unlockCanvasAndPost()` 发布画面。得分和生命值通过 `WindowInsets` 避让系统栏与屏幕缺口。对局结束后，画布就绪时只重绘最后一帧。

## 实验四本地排行榜

- 在主菜单打开**本地排行榜**时先查看简单榜，可切换到普通或困难榜。列表显示名次、昵称、得分和记录时间，并高亮第一名。
- 在排行榜内可使用**添加记录**手动录入昵称和得分，旋转屏幕时保留未提交的输入。行末按钮用于确认删除指定记录。每档按得分降序排列，同分时较新的记录优先。
- `ScoreBoardActivity` 使用 `ListView` 和自定义 `RankAdapter` 复用行视图，记录变更后调用 `notifyDataSetChanged()` 刷新列表。两种存储实现共用 `ScoreDao` 接口，应用使用 `RankDbHelper` 管理私有 SQLite 数据库 `rank.db`。存储操作在后台执行，成绩在应用重启后仍可读取。

## 实验五网络功能（云端全服排行榜同步 + 双人实时得分对战）

严格遵循实验五讲义与 `HTTPDemo`、`SocketDemo` 推荐的 C/S 架构，将独立 Java 服务端与 Android 客户端解耦设计：

### 1. 独立 Java 服务端（`server/`）

- 独立 Gradle Java 项目（含 `:MyServer` Java Module），无需 Android SDK，可在 PC 本机、局域网主机或腾讯云/阿里云服务器直接运行或打包可执行 JAR（`aircraft-war-server-all.jar`）。
- **云端全服排行榜 HTTP 服务（`RankHttpServer`，默认端口 `8080`）**：基于 JDK 自带 `com.sun.net.httpserver.HttpServer`，使用 `SqliteServerRankDao`（SQLite `cloud_rank.db` + `ORDER BY score DESC, played_at DESC, id DESC LIMIT ?` + `round_id UNIQUE` 幂等防重，内置 `JsonFileServerRankDao` 回退实现）。
  - `POST /api/ranks`：上传单条成绩（兼容讲义最小 JSON `{"name":"胡欢欢","score":980}` 及完整 `difficulty`/`playedAt`/`roundId` 字段）。
  - `GET /api/ranks?difficulty=EASY|NORMAL|HARD&limit=50`：按难度从服务端排序返回全服榜单。
  - `POST /api/ranks/sync`：批量幂等同步客户端本地成绩。
  - `GET /api/health`：服务端健康检查与连通性测试。
- **双人实时得分对战 TCP Socket 服务（`BattleSocketServer`，默认端口 `8888`）**：基于原生 `ServerSocket`，每客户端独立线程，采用 UTF-8 `println` / `readLine` 换行分帧 JSON 协议（`BattleMatchmaker` + `BattleRoom` + `PlayerSession`）。
  - **配对开局**：支持同难度快速匹配队列与指定房间号配对，凑齐 2 人后同步广播 `START`。
  - **实时转发**：接收 `STATE`（分数、生命值、存活状态）并即时转发 `OPPONENT_STATE` 给对手。
  - 一方先阵亡后可继续观战，查看对手的实时得分。一方中途断线时，服务端保留其最后上报的得分，另一方可继续游戏。双方均结束后按分数判定 `WIN` / `LOSE` / `DRAW`，向在线玩家发送 `GAME_OVER`。

### 2. Android 客户端（`edu.hitsz.network` 与页面集成）

- 在 `AndroidManifest.xml` 中声明 `INTERNET`、`ACCESS_WIFI_STATE`、`ACCESS_LOCAL_NETWORK` 权限并配置 `android:usesCleartextTraffic="true"`；在 Android 17（API 37+）访问局域网服务器前通过 `LocalNetworkPermission` / `LanPermissionHelper` 动态申请局域网访问权限。
- **服务端地址配置**默认连接 `10.0.2.2`（模拟器访问宿主机），HTTP 端口 `8080`、Socket 端口 `8888`。「测试连接」会按设置页当前填写的地址和端口，分别显示云排行榜和对战的连接结果。设置与探测由 `ServerConfig` 和 `ServerSettingsDialog` 实现。
- **云端全服排行榜同步（`CloudRankClient` + `ScoreBoardActivity` + `GameActivity`）**：全局复用单例 `OkHttpClient` 经 `enqueue()` 异步请求、`Gson` 解析并在主线程刷新 `ListView`。单机与对战成绩先写入本地 SQLite，再上传云端（离线或拒权时平滑降级保留本地记录），排行榜页支持「本地排行榜 / 云端全服榜」双标签切换及按每批 100 条自动分片将全部本地成绩幂等同步到云端。
- **双人实时得分对战（`BattleSocketClient` + `BattleSessionHolder` + `BattleLobbyActivity` + `Game` + `GameActivity`）**：子线程建连与阻塞 `readLine()` 收帧、独立写线程 `println()` 发帧、主线程 `Executor` 刷新界面。游戏画布右上角实时显示对手昵称、得分与生命状态，分数或血量变化即时同步并约每 500ms 维持心跳；本方先阵亡时弹窗实时追踪对手分数直至双方结束并展示权威结算结果。

等待对手时重建页面会恢复本方阵亡状态和对手最新分数。结算后，画面、弹窗与上传成绩使用同一份服务端结果。保存中断后，页面重建会沿用原昵称和局号继续提交。云端未确认成功时，成绩仍保留在本地，可在排行榜中手动补传。

### 3. 启动独立服务端与联调

在 `AircraftWar2026/server` 目录执行：

```powershell
# 方式一：直接运行（同时监听 HTTP 8080 与 Socket 8888）
.\gradlew.bat :MyServer:run

# 方式二：打包独立可执行 JAR 并运行（适合上传云服务器）
.\gradlew.bat :MyServer:fatJar
java -jar MyServer\build\libs\aircraft-war-server-all.jar
```

- **本机双模拟器联调**：先启动服务端，在两个模拟器中保持默认地址 `10.0.2.2`（HTTP `8080` / Socket `8888`）即可完成云榜跨端同步与双人实时对战。
- **局域网真机联调**：真机与 PC 连接同一 Wi-Fi，在 App 主菜单「服务器设置」中填入服务端启动时打印的本机局域网 IP，并放行 PC 防火墙 `8080` 与 `8888` 端口。

## 两项网络功能怎么做

| 功能 | 玩家能做什么 | 实现思路 | 完成时要验证什么 |
| --- | --- | --- | --- |
| 云端排行榜 | 游戏结束后上传昵称、分数、难度和时间，在排行榜页面查看相应难度的云端成绩 | 使用 HTTP + JSON；服务端提供成绩提交和排行榜查询接口，Android 在后台线程请求并回到主线程更新界面 | 一台设备上传的成绩可以在另一台设备查询，并按对应难度正确排序 |
| 双人实时得分对战 | 两名玩家进入同一房间并同步开局，查看对手得分和生命状态，双方结束后比较分数 | 使用 TCP Socket 连接房间服务端；约每 500ms 交换分数、生命值和结束状态，由服务端协调开局及结算 | 两台设备成功配对开局，能看到对手状态变化，最终结算结果一致 |

## 如何运行

### 开发环境

| 项目 | 当前配置 |
| --- | --- |
| Android 工程名 / 应用包名 | `AircraftWar2026` / `edu.hitsz` |
| 设备最低版本 | Android 11（API 30） |
| 编译 / 目标 SDK | API 37 / API 37 |
| SDK Build Tools | `36.0.0` |
| Java 源码级别 | Java 17 |
| Android Gradle Plugin / Gradle | `9.5.1` / `9.6.0` |
| 已验证的构建 JDK | Android Studio 内置 JBR 25 |

### 在 Android Studio 中运行

1. 将仓库克隆到本机。

   ```powershell
   git clone https://gitee.com/zhu-jinpeng/software-construction-lab.git C:\Projects\AircraftWar2026
   ```

2. 在 Android Studio 中打开 `C:\Projects\AircraftWar2026`，选择包含 `settings.gradle` 的工程根目录。
3. 安装上表中的 SDK 和 Build Tools，使用 Android Studio 内置 JBR 25 同步 Gradle。SDK 路径由本机的 `local.properties` 保存。
4. 启动 API 30 或以上的模拟器，或连接已开启 USB 调试的 Android 手机。
5. 选择 `app` 运行配置并点击 **Run**。在菜单中设置音频并选择难度，进入游戏后拖动屏幕控制英雄机。射击自动进行。

### 命令行构建

在工程根目录执行：

```powershell
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:lintDebug :app:lintRelease --warning-mode fail
```

在 Windows 的中文目录下从命令行构建时，将 `JAVA_HOME` 指向 Android Studio 内置的 JBR 25。工程以 UTF-8 编译 Java 源码。本地生成的调试安装包位于 `app/build/outputs/apk/debug/app-debug.apk`，单元测试报告位于 `app/build/reports/tests/testDebugUnitTest/index.html`，Debug 与 Release Lint 报告位于 `app/build/reports/lint-results-debug.html` 和 `app/build/reports/lint-results-release.html`。

## 代码与文档在哪里

```text
AircraftWar2026/
├── app/src/
│   ├── main/
│   │   ├── AndroidManifest.xml       # 应用入口与 Activity 配置
│   │   ├── java/edu/hitsz/
│   │   │   ├── MainActivity.java     # 难度选择与音频开关
│   │   │   ├── GameActivity.java     # 游戏入口、前后台切换、GameHandler 与结算
│   │   │   ├── ScoreBoardActivity.java # 分难度排行榜与记录管理
│   │   │   ├── BattleLobbyActivity.java # 双人匹配和房间选择
│   │   │   ├── network/              # 服务器设置、云榜请求和对战连接
│   │   │   ├── application/          # 游戏循环、绘制、图片缓存、触控与难度规则
│   │   │   ├── aircraft/             # 飞机模型
│   │   │   ├── bullet/               # 子弹模型
│   │   │   ├── supply/               # 道具
│   │   │   ├── observer/             # 道具效果通知
│   │   │   ├── factory/              # 敌机与道具创建
│   │   │   ├── strategy/             # 射击策略
│   │   │   └── music/                # MusicManager、MyMediaPlayer 与 MySoundPool
│   │   └── res/                      # Android 图片、布局、音频与样式资源
│   └── test/java/edu/hitsz/          # JUnit 4 游戏逻辑与网络测试
├── docs/                             # 实验二 AI 使用日志与备用素材
├── server/MyServer/                  # HTTP 云榜和 Socket 对战服务端及测试
└── gradle/                           # Gradle Wrapper
```

| 文档 | 用途 |
| --- | --- |
| [实验二 AI 使用日志](docs/实验二AI使用日志.md) | 查看迁移过程中使用 AI 的情况、实际修改和验证记录 |

## 验证与提交记录

2026-12-14 在两台 API 37 模拟器上验证了双人匹配、实时得分、先阵亡等待和双方结算。等待时切换深色模式、调整系统字号后仍能收到最新比分，结算后重建页面仍可上传。另验证了断网保存、恢复联网后重复同步去重，以及本地排行榜录入时旋转屏幕保留草稿。Android 端 28 项、服务端 14 项测试全部通过，Debug 和 Release 离线 Lint 均未报告问题。

2026-12-01 的实验一至四版本构建出调试 APK，**12 项 JUnit 4 单元测试全部通过**（`HeroAircraftTest` 7 项、`GameCoreLogicTest` 5 项，0 失败、0 跳过），Debug 和 Release 的 **Android Lint 均为 0 错误、0 警告**。2026-11-30 在 API 37 模拟器上另行验收了菜单、游戏操作、成绩录入及排行榜持久化。

实验二已有构建和运行记录：构建与 Lint 检查通过；在 API 37 模拟器上验证了启动、触控边界、射击计分、道具掉落、游戏结束、锁屏与前后台切换，以及动态分辨率调整和横竖屏旋转。具体操作和结果见 [AI 使用日志](docs/实验二AI使用日志.md)。

2026-11-24 的实验一至三版本通过 `.\gradlew.bat clean testDebugUnitTest assembleDebug lintDebug --offline --no-daemon`。该次构建通过 **12 项 JUnit 4 单元测试**（`HeroAircraftTest` 7 项、`GameCoreLogicTest` 5 项，0 失败、0 跳过），生成 `10,692,823` 字节的调试 APK，Lint 报告记录了 0 错误、26 条警告，涉及原图资源、视图构造函数和备份规则。在 `emulator-5554` 模拟器完成全流程实测，覆盖三档难度按钮与音频开关 `SharedPreferences` 持久化、`HardGame` 中的 `MediaPlayer`（`looping=true`）与 `SoundPool`（`USAGE_GAME`）、边缘触屏夹紧、锁屏休眠与 Home/最近任务切换成对启停 `GameThread`、分辨率缩放（`1080×2400 -> 720×1600 -> 1080×2400`）与横竖屏旋转（`2400×1080 -> 1080×2400`）后位置按比例换算并保留得分和血量、结算弹窗显示期间尺寸变化只重绘、再玩一局、返回菜单和静音模式。该次运行的 Logcat 中没有 `FATAL EXCEPTION`、`ANR` 或 `WindowLeaked` 条目。

Git 历史保留四个迁移阶段：**空 Android 工程 → 图片资源与游戏模型 → SurfaceView 渲染 → 触屏与完整游戏循环**；实验三新增难度选择菜单、`GameActivity` 结算流程以及 `MediaPlayer`/`SoundPool` 音频系统提交。实验四新增 SQLite 本地排行榜。

仓库地址：Gitee [软件构造实验](https://gitee.com/zhu-jinpeng/software-construction-lab) ｜ GitHub [software-construction-lab](https://github.com/monesy231/software-construction-lab)。
