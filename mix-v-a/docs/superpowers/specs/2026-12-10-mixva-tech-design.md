# mix-v-a 内录音轨合成 App · 技术设计

- 版本：v1.1（设计定稿草案，含评审修订）
- 日期：2026-12-10
- 关联物料：`designs/mic-sync-mobile/MicSync-Mobile-Prototype.html`、`designs/mic-sync-mobile/SQLite-技术实验方案.md`
- 文档权威性：本 spec 为当前权威设计；`SQLite-技术实验方案.md`（v0.1 未定稿）已被本文件取代，如有分歧以本文件为准。
- 交付形态：Android 原生 App（Kotlin + Jetpack Compose），小米 15 真机运行

## 0. 仓库位置说明

本项目位于 `apps/mix-v-a/` 子目录，是独立子项目。Android 工程落在 `mix-v-a/android/`（Gradle 工程），不沿用根目录导航页的「纯前端 / 单 index.html」约定——该约定针对 `apps/` 根导航层工具，不适用于本原生 App 子项目。根导航页不为本项目登记入口。

## 1. 背景与目标

用户用小米 15 + DJI Mic Mini 2S 拍视频，发射端内录音质优于机身原声。工作流：录完把发射端经 USB-C 接到手机导出 WAV，App 按文件名时间戳找到对应 WAV，用波形互相关精修时间偏移，把内录替换进视频并导出，记录入库、打标签、保存到相册。

首版目标（全量闭环）：

1. 选择视频 → 时间戳匹配 WAV → 波形对齐 → 导出 → 入库/标签 → 保存相册。
2. 保存相册幂等：成功一次后按钮锁死，相册恰好一份，私有副本清理。
3. 记录可长期使用不膨胀：提供 5/10 天清理（默认 10 天）。
4. 发射器连接时展示其存储占用，并可逐条勾选删除其上的 WAV。

不在范围：账号体系、云同步、跨设备、视频内容识别、iOS。

## 2. 架构

单 module `app`，包内分层，长任务交给 WorkManager：

```
mix-v-a/android/
└─ app/src/main/java/com/mixva/app/
   ├─ ui/        Compose 屏幕、ViewModel、导航、A 纸白主题
   ├─ domain/    UseCase、对齐算法(纯 Kotlin)、状态机常量
   ├─ data/      Room(records/tags/record_tags/save_ops/cleanup_runs/pending_deletions)、DAO、Repository
   ├─ media/     FFmpegKit 封装、PCM 解码、试听预混；播放用 Media3(ExoPlayer)
   └─ storage/   SAF 发射器访问、MediaStore 相册读写、私有文件
```

- **输出与保存的唯一真相**是 Room 状态机；UI 只观察 `Flow`，冷启动从库恢复 `export_state`/`save_state`，不依赖内存变量。
- **状态归属划分**：从「点开始导出」起，记录、导出状态、保存状态以 Room 为准；之前的向导态（已选视频、候选列表、偏移草稿、试听位置）仅为页面内存态，允许丢失，冷启动不恢复，用户重走选择流程即可。
- **实施里程碑顺序**（便于计划承载）：M1 数据层 + 状态机 + 幂等 → M2a 音视频流水线 + 对齐算法 → M2b 对齐 UI + 手动偏移 + 试听 → M3 清理 + 发射器管理 → M4 UI 打磨。同一交付，分批实现与验收，每个里程碑完成设一次验收检查点再进入下一个。M2 出口条件：锁定时间戳正则 + 置信阈值回归通过。
- **长任务**（导出、写相册、清理）用 WorkManager（unique work），失败后可重试、天然抑制重复入队。导出为「失败后重新执行」，不做断点续传。
- **对齐算法**与 FFmpeg 通过接口隔离，纯 Kotlin 可单测，可替换实现而不动 UI。
- 依赖方向：`ui → domain → data/storage`；domain 定义 `MediaPort`/`PcmPort` 接口，由 `media` 的 `MediaEngine`/`PcmExtractor` 实现，domain 不直接依赖 FFmpegKit。Room `version=1` 并启用 `exportSchema`。

构建配置：

- `minSdk 29`（scoped storage 基线），`targetSdk 35`，`compileSdk 35`。
- 包名 `com.mixva.app`。
- 长任务前台化：长时导出/清理的 Worker 调用 `setForeground`，manifest 声明 `FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_DATA_SYNC`；API 33+ 申请 `POST_NOTIFICATIONS`，未授权时后台仍执行但通知不可见，UI 内保留进度。
- 用 SAF，不申请全盘存储权限（不申请 `MANAGE_EXTERNAL_STORAGE`）。

### 2.1 关键接口边界

| 单元 | 职责 | 输入 → 输出 | 依赖 |
|---|---|---|---|
| `MatchUseCase` | 按时间戳从候选文件找 WAV | 视频时间戳 + 候选列表 → 按时间差排序的候选 | 无（纯逻辑） |
| `PcmExtractor` | 仅解码对齐窗口为 PCM | 媒体 uri + 窗口(起止ms) + 采样率 → 窗口 PCM 数组 | `MediaEngine` |
| `AlignUseCase` | 互相关求偏移（算法实现在 `domain/`） | 参考/内录两段窗口 PCM 数组 + 搜索窗口 → `offset_ms` + 置信度 | domain 内纯 Kotlin FFT/相关工具 |
| `ExportUseCase` | 裁内录/补静音 + 换轨重封装 | 视频 + WAV + offset + 编码参数 → 输出文件 | `MediaEngine` |
| `MediaEngine` | FFmpeg 封装 | 命令参数 → 结果/进度/错误 | FFmpegKit |
| `PreviewUseCase` | 生成三档试听短片段 | 对齐点 + 偏移 → 原声/内录/混合短片段 | `MediaEngine` |
| `EmitterRepository` | SAF 访问发射器 | SAF tree URI → 文件清单/大小/删除 | SAF |
| `AlbumRepository` | MediaStore 读写 | 文件 → 相册 Uri；按名查重 | MediaStore |
| `SaveToAlbumUseCase` | 保存编排（占坑/去重/提交/清副本） | recordId → 保存结果 | `AlbumRepository`、`RecordRepository` |
| `CleanupUseCase` | 清理编排（捕获/删库/删文件） | cutoffDays + 勾选 → 清理结果 | `RecordRepository`、`EmitterRepository`、文件 |
| `RecordRepository` | Room 事务与查询 | 状态流转/标签/清理 → Flow | Room DAO |

## 3. 数据模型与状态

六张表。偏移用毫秒整数。`duration_ms` 指源视频时长；`video_stamp` 存视频时间戳键用于列表展示（当前无匹配消费方，重对齐走 `source_uri`），不参与唯一约束；`save_ops.result` 取值 `ok`/`duplicate`/`failed`；`save_ops.attempt` 取该记录现有行数的 `MAX(attempt)+1`（短事务内取号），成功/duplicate/失败各落一行（`failed` 也落库）；`pending_deletions` 承载文件删除重试队列。

```sql
PRAGMA foreign_keys = ON;
PRAGMA journal_mode = WAL;

CREATE TABLE records (
  id               INTEGER PRIMARY KEY AUTOINCREMENT,
  file_name        TEXT    NOT NULL,           -- 合成成片文件名（输出文件与相册 DISPLAY_NAME）
  video_uri        TEXT    NOT NULL,           -- 源视频 URI
  duration_ms      INTEGER NOT NULL,           -- 源视频时长
  offset_ms        INTEGER NOT NULL,           -- 带符号，见 6.2
  source_wav       TEXT,                       -- 匹配到的内录文件名
  source_uri       TEXT,                       -- 发射器 SAF 文档 URI
  video_stamp      TEXT,                       -- 纯时间戳键
  local_uri        TEXT,                       -- App 私有合成文件，存相册后置 NULL
  local_uri_purged_at INTEGER,                 -- 副本被清理的时间（区分废弃草稿与已清理记录）
  album_uri        TEXT,
  export_state     TEXT    NOT NULL DEFAULT 'queued'
                   CHECK (export_state IN ('queued','exporting','exported','failed')),
  export_progress  INTEGER NOT NULL DEFAULT 0, -- 0-100
  export_attempts  INTEGER NOT NULL DEFAULT 0, -- 已开始的导出次数，用于重试上限
  save_state       TEXT    NOT NULL DEFAULT 'pending'
                   CHECK (save_state IN ('pending','saving','saved','failed')),
  emitter_deleted_at INTEGER,                  -- 关联 WAV 已从发射器删除的时间
  created_at       INTEGER NOT NULL
);
CREATE UNIQUE INDEX uq_records_album ON records(album_uri) WHERE album_uri IS NOT NULL;
CREATE INDEX idx_records_created ON records(created_at);
CREATE INDEX idx_records_save_state ON records(save_state);

CREATE TABLE tags (
  id         INTEGER PRIMARY KEY AUTOINCREMENT,
  name       TEXT    NOT NULL UNIQUE,
  created_at INTEGER NOT NULL
);

CREATE TABLE record_tags (
  record_id INTEGER NOT NULL REFERENCES records(id) ON DELETE CASCADE,
  tag_id    INTEGER NOT NULL REFERENCES tags(id)    ON DELETE CASCADE,
  PRIMARY KEY (record_id, tag_id)
);

CREATE TABLE save_ops (
  id          INTEGER PRIMARY KEY AUTOINCREMENT,
  record_id   INTEGER NOT NULL REFERENCES records(id) ON DELETE CASCADE,
  attempt     INTEGER NOT NULL,
  result      TEXT    NOT NULL CHECK (result IN ('ok','duplicate','failed')),
  started_at  INTEGER NOT NULL,
  finished_at INTEGER
);
CREATE UNIQUE INDEX uq_save_ops ON save_ops(record_id, attempt);

CREATE TABLE cleanup_runs (
  id                    INTEGER PRIMARY KEY AUTOINCREMENT,
  cutoff_days           INTEGER NOT NULL,
  deleted_records       INTEGER NOT NULL DEFAULT 0,
  freed_bytes           INTEGER NOT NULL DEFAULT 0,
  emitter_deleted_count INTEGER NOT NULL DEFAULT 0,
  result                TEXT    NOT NULL CHECK (result IN ('ok','partial','failed')),
  started_at            INTEGER NOT NULL,
  finished_at           INTEGER
);

CREATE TABLE pending_deletions (
  id          INTEGER PRIMARY KEY AUTOINCREMENT,
  record_id   INTEGER REFERENCES records(id) ON DELETE SET NULL,
  target      TEXT    NOT NULL CHECK (target IN ('private','emitter')),
  uri         TEXT    NOT NULL,
  attempts    INTEGER NOT NULL DEFAULT 0,
  last_error  TEXT,
  created_at  INTEGER NOT NULL
);
```

### 3.1 记录生命周期

记录在「导出设置」页点「开始导出」时**插入**（把当前向导偏移写入 `offset_ms`），而不是导出完成后才建——这样导出中途被杀也能冷启动识别并重试。插入时初始 `export_state='queued'` 并立即入队导出 Worker。向导态（视频 uri、候选、偏移草稿、试听位置）在 ViewModel 内存中传递，不落库直到开始导出。重新导出时先删除旧 `local_uri` 文件（失败入 `pending_deletions`），再 `UPDATE records SET offset_ms=?, file_name=?, export_state='queued'`（`file_name` 按新偏移重算）并重新入队。标签可在完成页继续编辑。

### 3.2 导出状态机

```
（向导态，未落库）──开始导出并插入──> queued ──Worker开始──> exporting ──成功──> exported
                                                         │
                                                         └──失败──> failed ──重试──> queued
```

- Worker unique 名：`records/{id}/export`。进度写 `export_progress`。
- 冷启动时若 `export_state IN ('queued','exporting')` 且 WorkManager 查询无活跃 work：`export_attempts < 3` 则自动重新入队，否则置 `failed` 待手动重试并在列表显示。注意「已入队但尚未持久化」存在瞬时窗口，以 WorkManager 查询结果为准并容忍该窗口。
- 仅 `exported` 记录允许进入保存相册流程。

### 3.3 保存幂等状态机

```
pending ──点击──> saving ──成功──> saved（终态，按钮锁死）
   ▲                  │
   └────失败回滚──────┘  failed（允许重试，回到 pending）
```

- 点击第一件事（短事务，立即提交）：`BEGIN IMMEDIATE; UPDATE records SET save_state='saving' WHERE id=? AND save_state='pending';`，`changes()==1` 则 `COMMIT`，否则 `ROLLBACK` 并 return。WorkManager unique 名 `save/{file_name}`（`APPEND_OR_REPLACE`），保证同名文件跨记录保存串行、防止并发重复插入。**不在事务内做 MediaStore I/O**，避免长时间持写锁。
- 相册去重与 duplicate 分支（MediaStore I/O 在事务外，完成后另开短事务提交）：  1. 先按 `DISPLAY_NAME`+`RELATIVE_PATH` 查 MediaStore。
  2. **未命中** → insert，得到 Uri；提交 `save_state='saved'` + `album_uri=新Uri` + `save_ops(result='ok')`。
  3. **命中且该 Uri 未被任何记录占用** → 复用该 Uri；提交 `save_state='saved'` + `album_uri=命中Uri` + `save_ops(result='duplicate')`；不重复 insert。
  4. **命中但 `album_uri` 已被另一记录占用（唯一索引冲突）** → 提交 `album_uri` 遇唯一冲突时放弃本次提交（仅放弃该短事务，不回滚整个保存流程），另开短事务把本条记录置 `save_state='saved'`、`album_uri=NULL`（可接受：相册条目已存在，本条仅表示已保存、不再持有相册指针）、`save_ops(result='duplicate')`；清理本条私有副本。UI 文案显示「已在相册」。
- 正常路径下，I/O 完成后的**唯一一次短事务**提交 `save_state='saved'` + `album_uri`（或 NULL）+ `save_ops`；唯一冲突分支（上述第 4 种）再补一个短事务。若提交失败（相册已插入、DB 未记），下次重试命中同一相册文件走 duplicate 复用，不产生第二份。提交后删除 `local_uri` 文件并置 NULL；删除失败写入 `pending_deletions(target='private')`，启动时补删，不回滚相册结果。
- 去重范围：`DISPLAY_NAME+RELATIVE_PATH` 去重仅保证本 App 创建的相册条目（未申请跨应用媒体读权限），跨安装或他源同名文件不在保证内。
- 冷启动补偿：扫描 `save_state='saved' AND local_uri IS NOT NULL` 的记录，补删私有副本并置 NULL（兜住「提交 saved 后、删文件前崩溃」的孤儿副本）。
- `saving` 恢复：冷启动扫描 `save_state='saving'` 且无活跃 `save/{file_name}` work 的记录，重置为 `failed`（可重试，保留 `local_uri`），避免卡死在 saving。
- MediaStore 写入使用 `IS_PENDING`：先 insert 为 pending，写完媒体流后清除 pending 标志对外可见；失败则删除该 pending 行，避免相册出现半成品。
- 去重查询只匹配 `IS_PENDING=0` 的已完成条目；每次保存前只删除同 `DISPLAY_NAME`+`RELATIVE_PATH` 且 `DATE_MODIFIED` 早于 10 分钟的**陈旧** `IS_PENDING=1` 行（上次崩溃的半成品），近期活跃 pending 不删，避免误删另一记录正在写入的文件。
- 失败重试：`save_state='failed'` 时**保留 `local_uri` 私有副本**供重试；用户点重试将 `save_state` 重置为 `pending` 并复用同一副本重新入队。失败时同样在短事务写 `save_ops(attempt=MAX+1, result='failed', finished_at)`。
- UI 双保险：按钮 disabled 由 `save_state` 驱动；处理函数开头 `save_state!=='pending'` 直接 return。

## 4. 清理功能

清理页独立路由，默认 **10 天**，可切 **5 天**。

### 4.1 清理范围

1. **App 数据**：删除 `created_at < now - cutoff` 且 `save_state='saved'` 的 `records`，级联删除 `record_tags` 与 `save_ops`；删除清理后无关联的孤立 `tags`；删除私有目录残留副本，以及 `pending_deletions` 中 `target='private'` 且 `record_id` 命中这些记录的项（`record_id` 为 NULL 的按 `uri` 落在私有目录者一并清）。**相册成片不删。**
2. **未完成记录**：`export_state IN ('queued','exporting')` 的在途任务超期**保留不动**；`export_state='exported'` 但 `save_state!='saved'`（导出后长期未存相册）超期时**删除其 `local_uri` 私有文件并置 NULL、写入 `local_uri_purged_at`、记录行保留**，`export_state` 置 `failed`，`save_state` 统一回置 `pending`；`save_state='saving'` 且存在活跃 save work 的记录跳过。`export_state='failed'` 且 `save_state='pending'` 且 `local_uri_purged_at IS NULL`（从未成功导出/保存的废弃草稿）超期则**删除记录行与其私有副本**；已清理过的记录（`local_uri_purged_at` 非空）不再被草稿规则删除。UI 对 `local_uri IS NULL` 的记录隐藏保存入口并提示「原文件已清理，可重新对齐导出」。这些记录在清理页单独列出。
3. **发射器音频**：仅当发射器连接时出现候选 WAV 清单，**逐条勾选删除**，默认全不选；页面提供「一键选已合成素材」辅助按钮（仅预选 `source_uri` 命中且 `save_state='saved'` 的项）。
4. **发射器存储**：连接时展示已用空间与文件数（遍历 `DocumentFile.length()` 累加）；卷可用空间用 `StorageStatsManager` 尽力获取，取不到则降级只显示「已用」。
5. 执行前二次确认；结果写 `cleanup_runs` 审计（v1 仅写不读，清理页只展示本次执行结果，不做历史列表）。
6. 保留策略：`save_ops` 随记录级联删除；`cleanup_runs` 只保留最近 50 条（每次清理后裁剪），避免审计表长期膨胀（用途：排障审计与后续统计，v1 仅写不读）。

### 4.2 执行顺序与一致性

- 清理走 WorkManager（unique 名 `cleanup/run`），顺序必须是「先捕获、再删库、后删文件」：
  1. **捕获**：查出 `created_at < now - cutoff` 且 `save_state='saved'` 的记录 id 集合；再查 `pending_deletions` 中 `target='private'` 且 `record_id ∈ 集合` 的项，以及 `record_id IS NULL` 且 uri 落在私有目录的项；把这些 uri 读进内存。必须在删记录之前完成，因为 `pending_deletions.record_id` 是 `ON DELETE SET NULL`。
  2. **删库并登记待删**：单事务内删除这些 `records`（级联 `record_tags`/`save_ops`）、清理孤立 `tags`，并把捕获的待删 uri 先写入 `pending_deletions(target='private')`（已存在的 uri 保留原行、不重复插入），再提交——保证「删库后、删文件前」崩溃也不会产生无主文件。
  3. **删文件**：事务外按 `pending_deletions` 中本批次 uri 删除文件，成功则删对应行；失败保留行待重试。发射器 WAV 按用户勾选单独删。
  4. **已导出未保存的副本清理**（§4.1 第 2 条路径）：先短事务提交 `local_uri_purged_at=now`、`export_state='failed'`、`save_state='pending'`，并把原 `local_uri` 写入 `pending_deletions`；提交后再删文件，失败保留 pending 行重试。顺序为「先落库、后删文件」，绝不在落库前删。
- 文件删除失败不回滚数据库，写入 `pending_deletions` 重试；`cleanup_runs.result` 标 `partial`。
- 发射器删除只对用户勾选的 URI 逐个 `DocumentFile.delete()`，任一失败跳过、计数、写 `pending_deletions(target='emitter')`。
- 发射器重试消费：检测到发射器连接时，遍历 `pending_deletions(target='emitter')`，URI 仍可访问则重试删除，成功删除该行，失败累加 `attempts`。
- **已删标记粒度**：属于某记录的 WAV 删除成功后写 `records.emitter_deleted_at`；不属于任何记录、用户手动勾选的 WAV 只计审计数（`cleanup_runs.emitter_deleted_count`），不做逐条持久标记。

### 4.3 发射器连接判定

- 使用 SAF 持久化权限（`takePersistableUriPermission`）保存 tree URI。
- 判定规则：持久化 URI 可读且能列出目录 → 视为已连接；URI 失效/权限丢失/遍历抛异常 → 视为未连接，隐藏发射器区块并提示重新授权。
- 检测触发：冷启动、进入清理页、App 从后台回前台（ON_RESUME）各检查一次；不做轮询。删除/重试完成后刷新存储卡片。
- 不做强物理层判定；误判以「可读=可用」为准，删除前仍逐条确认。

## 5. 音视频流水线

- 引擎（已定死主选）：`com.arthenica:ffmpeg-kit-full:6.0-2`。选 `full` 变体是因为同时需要 MP4 muxer、AAC 编码器、WAV/PCM 解码；体积大已由用户接受。依赖以本地 AAR 形式随仓库镜像，防止 Maven 下架；社区 fork 仅在 AAR 构建失败时应急，不作主选，也不改变调用接口。
- 视频流**始终 `-c:v copy`**，不裁剪视频时间轴，避免非关键帧裁剪导致的花屏/关键帧问题。对齐通过处理音轨实现。
- 编码取舍：v1 内录统一转 AAC 320 kb/s（用户已确认删除「无损 PCM」选项）。这是有意的「体积/通用性优先」取舍；若后续需要更高保真，可新增无损选项而不改现有结构。
- 输入获取：视频用 SAF `ACTION_OPEN_DOCUMENT`（`video/*`）+ 持久授权；FFmpeg 优先用 `openFileDescriptor` 的 `/proc/self/fd/{fd}` 作为输入路径，不可用时回退拷贝到私有缓存，导出后删。发射器 WAV 先拷贝到私有缓存再解码 PCM（SAF 只读流，避免 FFmpeg 直接处理 U 盘句柄的不确定性）；该缓存副本在导出成功/失败/取消（重导出时的 `cancelUniqueWork`）后删除，冷启动扫描无记录引用的缓存副本一并清理。

### 5.1 换轨命令（含正负偏移）

约定 `offset_ms`：内录在视频时间轴上的起点相对视频起点的偏移，带符号。`D` 为源视频时长（秒）。

输出**统一以视频时长为准**：用 `-t <D>` 限长，音轨不足时用 `apad` 补尾静音，**不使用 `-shortest`**（否则音轨短于视频时会截短视频）。视频流始终 `-c:v copy`。所有命令附加 `-ar 48000 -ac 2` 做音频归一化（内录多为 48kHz 单声道、视频多为立体声），保证成品音轨一致。

- `offset_ms == 0`：

```
ffmpeg -i video.mp4 -i mic.wav -map 0:v:0 -map 1:a:0 \
  -c:v copy -c:a aac -b:a 320k -ar 48000 -ac 2 -af "apad" -t <D> out.mp4
```

- `offset_ms > 0`（内录更晚开始、缺视频开头）：前导补静音：

```
ffmpeg -i video.mp4 -i mic.wav -map 0:v:0 -map 1:a:0 \
  -c:v copy -c:a aac -b:a 320k -ar 48000 -ac 2 \
  -af "adelay=<offset_ms>:all=1,apad" -t <D> out.mp4
```

- `offset_ms < 0`（内录更早开始）：裁掉内录开头 `abs(offset_ms)`，尾部补静音到视频时长：

```
ffmpeg -i video.mp4 -ss <abs(offset_ms)/1000> -i mic.wav -map 0:v:0 -map 1:a:0 \
  -c:v copy -c:a aac -b:a 320k -ar 48000 -ac 2 -af "apad" -t <D> out.mp4
```

- **导出唯一落点**：先写 App 私有目录文件（记录到 `records.local_uri`），不直接写相册。「保存到相册」时才拷贝/移动进 MediaStore `Movies/MixVA` 并写 `album_uri`；保存成功后删私有文件。这样导出与保存语义不重叠，也保证验证 F（保存后私有目录零副本）成立。
- 命名：`file_name = <源视频基名>_mic_<p|n><abs(offset_ms)>ms.mp4`（如 `VID_20261210_093045_mic_p12486ms.mp4`，`n` 表示负偏移，`offset_ms==0` 记作 `p0ms`）；相册 `DISPLAY_NAME=file_name`、`RELATIVE_PATH=Movies/MixVA`。同记录同偏移重复保存→同名→去重命中；不同偏移→不同名，允许并存。
- 不回写相册原件。
- 进度通过 FFmpegKit statistics 回调映射到 `export_progress`；失败分类为可重试（IO/空间）与不可重试（参数/编解码不支持）。
- 重试策略：以 `records.export_attempts` 持久化计数（Worker 开始时自增），可重试错误自动重试上限 **3 次**（指数退避），并参考 WorkManager `runAttemptCount`；达到上限或不可重试错误置 `failed`，不自动重试，但用户可在首页记录项手动重试（重置 `queued`、归零 `export_attempts` 并重新入队）。冷启动把 `queued/exporting` 置 `failed` 后，若 `export_attempts < 3` 可自动重新入队，否则保持 failed 等手动重试。
- 异常→可重试初版映射：**可重试** = IO 异常、磁盘/空间不足、超时、临时文件名冲突、SAF URI 临时不可访问（发射器断开/权限瞬时失效）；**不可重试** = 参数错误、编解码器不支持、源文件确认损坏或已删除。URI 失效先按可重试处理，重试仍失败再提示重新连接发射器。计划阶段据此实现并校准。
- 产物校验：Worker 在置 `exported` 前用 ffprobe 校验输出存在、可解析、时长约等于源视频时长；不通过置 `failed`，不进入保存流程。

## 6. 匹配与对齐

### 6.1 时间戳匹配

- 仅依据文件名时间戳；剥 `VID_` 前缀与扩展名。初始正则草案（联调期用真实样本锁定）：

```
^(?:VID[_-]?)?(\d{4})(\d{2})(\d{2})[_-]?(\d{2})(\d{2})(\d{2})?(?:[_-].*)?$
```

秒位缺失时按 `00` 处理；该正则同时覆盖带秒与不带秒两种格式。

- 解析规则封装为可配置函数 + 单测；上线前用 2–3 个真实文件名样本锁定（样本属联调输入，不阻塞开发）。
- 多候选按时间差升序列表，默认选最接近者，可改选（对应原型）。
- 零匹配：候选为空时显示「未找到匹配音频」，允许用户手动从 SAF 选一个 WAV 继续（进入波形精修，`offset_ms` 默认 0，不做自动互相关），或返回重选视频/目录。
- `source_wav` 存文件名匹配结果，`source_uri` 存实际 SAF 文档 URI。

### 6.2 波形对齐

- 只解码对齐**窗口**（视频起点附近 + 内录对应段，默认 ±90 秒）为 PCM，不整段解码，避免长视频 OOM。窗口内做归一化互相关：1kHz 降采样粗定位 → 16kHz 局部细化，输出带符号毫秒偏移与置信度；分块处理，内存峰值受窗口长度约束。
- **符号定义**：内录在视频时间轴上的起点减去视频起点；正=内录晚开始，负=内录早开始。
- **置信度** `confidence ∈ [0,1]`，为归一化互相关峰值。
- **分级阈值**：
  - `≥ 0.80` 高：自动采用，可继续。
  - `0.55 ~ 0.80` 中：自动填入偏移，提示「建议试听/微调」。
  - `< 0.55` 低：强制进入「波形精修」，禁止直接导出。
- 算法纯 Kotlin 实现，输入 PCM 数组、输出 offset + confidence，可脱离 Android 单测。
- 异常边界：`abs(offset_ms) ≥ 视频时长` 视为对齐失败，提示「内录与视频时间不重叠/晚于视频结束」，不导出；源视频无音轨时无法互相关，报错「源视频无音轨，无法自动对齐」，`offset_ms` 默认 0 并进入波形精修手动调整。
- 解码失败：内录 WAV 损坏/不可解码、或任一 PCM 提取失败时，提示「音频无法解码，请换一个文件」，允许重新选择 WAV，不进入对齐。
- 手动路径：零匹配手动选 WAV、或源视频无音轨时，`offset_ms` 默认 0，直接进入「波形精修」。
- 精修门控：`confidence < 0.55` 进入「波形精修」，用户可拖动内录轨/输入偏移/试听；点「采用当前偏移」后门控解除、允许继续导出。

## 7. 试听

- 对齐屏提供三档切换：**原声 / 内录 / 混合**。
- 实现：取对齐点附近 10–15 秒，用 FFmpeg 生成三份短片段（原声、内录、按当前偏移混音）；Media3 播放，播放头随波形滚动。
- 偏移调整后 debounce（约 300ms）重建片段；播放中切换档位保持播放位置近似。
- 临时片段生命周期：只保留当前三份（原声/内录/混合）于 App 缓存目录，重建时覆盖旧的；离开对齐屏或导出开始时清理该记录的全部试听片段。
- 混合用于判断是否对齐、有无回声/重影；原声/内录用于人工确认偏差方向。

## 8. UI 与导航

- 视觉照原型 **A 纸白克制**，Compose 主题实现（颜色、字号层级、留白、圆角）。
- 主流程 5 步 + 清理入口：

```
首页(记录列表) → 选择视频 → 自动匹配 → 波形对齐 → 导出设置 → 完成
                                      ↘ 清理页(5/10天 · 发射器存储 · 候选勾选)
```

- 选择视频：系统 SAF `ACTION_OPEN_DOCUMENT`（`video/*`）并 `takePersistableUriPermission` 持久授权，选中即进入自动匹配。
- 选择取消/失败：用户取消则停留选择页、无副作用；持久授权失败时退化为本次临时授权并提示「重启后可能需重新选择」；uri 失效时提示重新选择视频。
- 波形精修：作为「波形对齐」屏的精修模式（同路由）；低置信度/手动路径时展示双轨波形、可拖动内录轨或用 +/- 微调偏移、三档试听，点「采用当前偏移」解除导出门控。
- 重新导出：**仅对 `save_state != 'saved'` 的记录开放**（saved 记录相册已锁定，不可重导出；如需改已保存成片，只能新起一条流程）。重导出前先取消该记录在途的 export（`records/{id}/export`）与 save（`save/{file_name}`）unique work（若取消时处于 `saving`，回滚 `save_state='failed'` 并保留 `local_uri`），再从未保存记录项进入精修屏；采用后先删除旧 `local_uri` 文件（失败入 `pending_deletions`），再 `UPDATE offset_ms`、按新偏移**重算 `file_name`**、`export_state='queued'`，重新导出。
- 首页：合成记录列表，每条含标签 chips、导出状态、保存状态；点击展开改标签；导出中显示进度、失败可重试。`emitter_deleted_at` 非空的记录显示「源 WAV 已从发射器删除」；重新对齐时若 `source_uri` 失效，提示重选 WAV。
- 导出设置：展示源视频、内录文件、偏移、派生文件名与预计大小；编码固定 AAC 320k、偏移只读（要改回对齐屏），唯一主操作是「开始导出」。
- 发射器授权：首次在清理页点「连接发射器」触发 SAF tree 选择并持久授权，之后自动识别，不在主流程中强制。
- 导出导航：点「开始导出」进入「导出中」态（进度环）；Worker 完成自动跳完成页；用户中途离开则停留在首页，对应记录项显示进度，点击可回到导出中/完成页。
- 完成页：标签编辑（已有 chips 多选 + 新建）+「保存到相册」（saved 后禁用锁死）。
- 清理页：天数切换、将删除记录数/可回收空间预览、未完成记录提示、发射器存储卡片、候选 WAV 勾选、执行前二次确认。

## 9. 验证计划

| 编号 | 验证项 | 方法 | 通过标准 |
|---|---|---|---|
| A | 表结构与约束 | 插重复 `album_uri`、非法 `save_state`/`export_state` | 违规被拒，合法可写 |
| B | 连点幂等 | 500ms 内连点保存 10 次 | `save_ops` 仅 1 条 ok，相册 1 份，按钮锁死 |
| C | 双入口并发 | 完成页按钮 + 首页记录行同时触发同一记录保存 | 仅一方进入 saving，另一方 return；相册 1 份 |
| D | 中途失败 | 写相册中杀进程/磁盘满 | 重启可重试，不产生第二份相册条目 |
| E | 标签关联 | 新建/复用/多标签/删标签 | 名唯一、多对多正确、级联无孤儿 |
| F | 本地副本清理 | 保存后遍历私有目录 | 零副本，`local_uri` 为 NULL |
| G | Room schema 导出 | 构建启用 exportSchema | schema 文件生成，供未来迁移参考 |
| H | 对齐精度与分级 | 合成已知偏移信号回读 | 误差 ≤ ±5ms；≥0.80 / 0.55–0.80 / <0.55 分级正确 |
| I | 清理 | 造 5/10 天前记录，含 saved / 未完成 | 仅清对应 saved 记录，成片保留，未完成保留，审计正确 |
| J | 发射器存储/删除 | 真机 OTG 连发射器 | 大小/文件数准确，勾选项删除成功，未勾选不动，失败入队 |
| K | 试听 | 三档切换、调偏移 | 混合可判断对齐，片段重建无明显延迟 |
| L | 导出恢复 | 导出中杀进程后冷启动 | 记录置 failed 可重试，不卡死 |
| M | 负偏移时长 | 内录早于视频且裁头后短于视频 | 视频时长不被截断，尾部补静音 |
| N | duplicate 分支（复用） | 相册已有同名文件且未被其它记录占用，再保存 | 相册仅 1 条，状态 saved/duplicate 正确 |
| O | duplicate 分支（唯一冲突） | 两条记录先后保存同一相册文件 | 相册 1 条，后者 saved/duplicate 且 album_uri 为 NULL，无崩溃 |
| P | 清理未保存导出 | exported+pending 记录超期，并连续执行两次清理 | 私有副本删除、save_state 回 pending、保存入口隐藏、记录保留；第二次清理不误删该行 |
| Q | 重试上限 | 可重试错误连续失败 | 3 次后不再自动重试，`export_attempts=3`，可手动归零重试 |
| R | 手动/无音轨路径 | 零匹配手动选 WAV、无音轨视频 | 进入精修、offset 默认 0、可导出 |
| S | 发射器重试消费 | 删除失败入队后重连发射器 | 连接时自动重试删除成功并清队列 |

重点 H（对齐精度）、B/C/D/L（幂等与恢复）、I/J（清理与发射器）。

## 10. 风险与对策

| 风险 | 影响 | 对策 |
|---|---|---|
| FFmpegKit 归档/下架 | 无法依赖拉取 | 锁 `6.0-2` 版本 + 本地 AAR 镜像；社区 fork 备选 |
| 小米 15 OTG + SAF 写 U 盘删除兼容性 | 发射器删除失败 | 真机验证；失败逐条跳过并入队，不阻断清理 |
| USB 卷可用空间取不到 | 存储卡片信息不全 | 真机确认 `StorageStatsManager` 对 OTG 卷可行性；取不到则降级只显示已用/文件数 |
| 大文件/长视频内存压力 | OOM | 流式解码 PCM、分块互相关、处理在 Worker |
| 时间戳格式未知 | 匹配失败 | 初始正则草案 + 真实样本联调锁定 |
| 杀进程致状态不一致 | 重复相册条目 / 导出卡死 | 状态机 + 唯一索引 + `pending_deletions` + 冷启动恢复 |

## 11. 已确认决策

1. 交付：Android 原生（Kotlin + Compose）。
2. 引擎：FFmpegKit；编码 AAC 320 kb/s（已删除无损 PCM）。
3. 范围：全量一次做完。
4. WAV 来源：USB-C 发射器，SAF 选目录/文件。
5. 视觉：A 纸白克制。
6. 架构：路线 2（分层 + WorkManager）。
7. 清理：默认 10 天，可切 5 天；清 App 记录 + 私有副本，相册成片保留；未完成记录保留；发射器 WAV 逐条勾选删（默认全不选）。
8. 发射器连接时展示存储占用。
9. 试听：三档（原声/内录/混合）。
10. 构建：`minSdk 29` / `targetSdk 35`，包名 `com.mixva.app`。
11. 工程位置：`mix-v-a/android/`。

## 12. 联调输入与校准任务（非阻塞）

联调输入：

- 2–3 个真实内录 WAV 文件名样本，用于锁定时间戳解析正则。
- 一个真实视频 + 对应 WAV，用于验证对齐精度与 OTG 存储/删除行为。

显式校准任务（进入实施计划，作为可验收项，不写死在代码魔法数里）。开发可先用草案值推进；M2 验收需真实样本回归，缺样本时以合成信号回归兜底，真实样本到位后补验：

- 时间戳正则：用真实样本锁定，覆盖带/不带 `VID_`、带/不带秒、不同分隔符。
- 置信阈值：用真实样本回归，确认 0.80 / 0.55 分级是否合适，必要时调参并记录。
- 试听预混片段时长（10–15 秒）与 debounce（300ms）：真机体验后定值。
