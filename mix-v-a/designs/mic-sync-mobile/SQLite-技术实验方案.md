# 内录音轨合成 · SQLite 本地记录技术实验方案

- 版本：v0.1（实验方案，未定稿）
- 日期：2026-12-10
- 关联原型：`MicSync-Mobile-Prototype.html`（单文件交互原型）
- 运行环境假设：小米 15 / Android，App 本地存储，无云同步、无多用户

## 1. 目标与边界

要落库并验证四件事：

1. 每次合成生成一条记录：文件名、时长、波形精修后的偏移、内录音轨来源、创建时间。
2. 标签支持「新建」与「从已有标签里选」，一条记录可挂多个标签。
3. 「保存到相册」按钮**成功一次后不可再点**；失败允许重试，成功后永久锁定。
4. 保存成功后相册里恰好一份，App 沙箱内不留合成副本。

不在本方案范围：账号体系、跨设备同步、云端标签、视频内容分析。

## 2. 数据模型

三张业务表 + 一张操作日志表。偏移统一用毫秒整数存储，避免浮点比较带来的幂等判断误差。

```sql
PRAGMA foreign_keys = ON;
PRAGMA journal_mode = WAL;

CREATE TABLE records (
  id           INTEGER PRIMARY KEY AUTOINCREMENT,
  file_name    TEXT    NOT NULL,
  duration_ms  INTEGER NOT NULL,
  offset_ms    INTEGER NOT NULL,              -- 波形精修后的偏移
  source_wav   TEXT,                          -- 匹配到的内录文件名
  video_stamp  TEXT,                          -- 纯时间戳键，如 20261210_093045
  local_uri    TEXT,                          -- App 内部临时文件，保存成功后置 NULL
  album_uri    TEXT,                          -- MediaStore 写入后的 Uri
  save_state   TEXT    NOT NULL DEFAULT 'pending'
               CHECK (save_state IN ('pending','saving','saved','failed')),
  created_at   INTEGER NOT NULL               -- epoch ms
);
CREATE UNIQUE INDEX uq_records_album ON records(album_uri) WHERE album_uri IS NOT NULL;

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
  result      TEXT    NOT NULL,               -- ok / duplicate / failed
  started_at  INTEGER NOT NULL,
  finished_at INTEGER
);
CREATE UNIQUE INDEX uq_save_ops ON save_ops(record_id, attempt);
```

`album_uri` 上的唯一索引是「相册一份」的数据库兜底；`save_ops` 用来在实验里数清楚到底执行了几次写入。

## 3. 候选方案对比

| 方案 | 事务与约束 | 并发安全 | 与相册写入集成 | 交付形态 | 结论 |
|---|---|---|---|---|---|
| A. Android Room + SQLite（原生） | 完整事务、CHECK、UNIQUE、外键级联 | WAL + 事务 | 同进程直接配合 MediaStore | 原生 App | **推荐** |
| B. sql.js / SQLite WASM（浏览器原型） | 完整 SQL，无跨进程锁 | 单页面内可控 | 无法直接写系统相册 | 多文件（JS + WASM） | 适合验证 SQL 逻辑，不适合落地 |
| C. JSON 清单 + 文件锁 | 无事务，需自己写原子替换 | 易出现写冲突 | 需自己协调 | 单文件 | 幂等靠约定，可靠性最弱 |
| D. IndexedDB（Web） | 有事务但无 SQL 约束 | 页面级 | 无法写系统相册 | 单页面 | 只适合纯 Web 演示 |

选 A 的理由：幂等保存依赖「条件更新 + 唯一约束 + 事务」三件套，这正是 SQLite 的强项；C/D 需要手写大量并发保护，B 又脱离 Android 的 MediaStore 环境。原型阶段保留 B 的 SQL 语义，但不引入 WASM，避免破坏单文件离线交付。

## 4. 推荐路线

- 真实实现：Room 作为 ORM，SQLite 为存储引擎，DAO 层封装「合成记录写入」「标签关联」「保存状态流转」三个事务边界。
- 原型实现：`localStorage` 保存一份 `{tags, records}` JSON，字段与 `records` / `tags` / `record_tags` 一一对应。渲染层按表语义读写，后续替换成 Room DAO 时不动 UI。
- 两侧共享同一套判定：`save_state === 'saved'` 时按钮禁用，且保存入口直接 return。

## 5. 保存幂等与「相册恰好一份」

### 5.1 状态机

```
pending ──点击──> saving ──成功──> saved（终态，按钮锁死）
   ▲                  │
   └────失败回滚──────┘  failed（允许重试，回到 pending）
```

### 5.2 条件更新占坑

点击后第一件事是用条件更新抢执行权，`changes()` 为 0 说明已有另一次点击或另一个进程在处理，直接返回：

```sql
BEGIN IMMEDIATE;
UPDATE records
   SET save_state = 'saving'
 WHERE id = ? AND save_state = 'pending';
-- 检查 changes() == 1，否则 ROLLBACK 并 return
COMMIT;
```

### 5.3 相册去重

1. 按 `DISPLAY_NAME` + `RELATIVE_PATH` 先查 MediaStore，命中已有条目则复用其 Uri，不再 insert。
2. 未命中才执行 insert，拿到 Uri 后写回 `records.album_uri`。
3. `uq_records_album` 兜底：若并发下仍插入重复 Uri，约束冲突即视为 duplicate，复用既有记录。

> 具体列名与分区存储行为以目标 Android 版本官方文档为准；Android 10 以下需走 `MediaStore.Video.Media` 的旧路径兼容分支。

### 5.4 清理本地副本

保存成功、Uri 落库后，删除 `local_uri` 指向的 App 内部文件，并把该列置 NULL。判定「相册恰好一份」的标准是：

- MediaStore 中 `DISPLAY_NAME` 匹配的行数 = 1
- `records.save_state = 'saved'` 且 `records.local_uri IS NULL`
- App 私有目录下不存在同名合成文件

删除本地副本与状态落库放在同一个事务里做状态提交，文件删除放事务提交后；若删除失败，记录为待清理任务，下次启动补删，不回滚相册结果。

### 5.5 UI 层双保险

- 按钮文案与 disabled 状态由 `save_state` 驱动，冷启动从库里恢复，不依赖内存变量。
- 点击处理函数开头判断 `save_state !== 'pending'` 直接 return。
- 成功后写 `save_ops`，即便按钮被绕过（无障碍点击、快捷方式），数据库层仍然拦得住。

## 6. 实验设计

| 编号 | 实验 | 方法 | 观测点 | 通过标准 |
|---|---|---|---|---|
| A | 表结构与约束 | 建库、插入重复 `album_uri`、插入非法 `save_state` | SQLite 错误码 | 两类违规都被拒绝，合法数据可写入 |
| B | 连点幂等 | 合成完成后 500 ms 内连点保存 10 次 | `save_ops` 行数、MediaStore 行数、按钮状态 | `save_ops` 仅 1 条 `ok`，相册 1 份，按钮变「已保存到相册」且不可点 |
| C | 多入口并发 | 按钮 + 通知栏快捷动作同时触发 | `changes()` 返回值 | 只有一方进入 `saving`，另一方直接 return |
| D | 中途失败 | 写入相册过程中杀进程 / 模拟磁盘写满 | 重启后 `save_state` | 状态可恢复到可重试，不产生第二份相册条目；失败时按钮仍可点 |
| E | 标签关联 | 新建标签、复用已有标签、同记录挂 3 个标签、删标签 | `tags` / `record_tags` 行数 | 标签名唯一，多对多正确，删除级联不留孤儿行 |
| F | 本地副本清理 | 保存成功后遍历 App 私有目录 | 文件数、`local_uri` 列 | 目录内零副本，列为 NULL |
| G | 版本迁移 | v1 建库 → 升级 v2 加 `video_stamp` 列 | Room Migration 测试 | 旧数据不丢，新列有默认值 |

实验 B、C、D 是这轮的重点，对应「按钮只能成功点击一次」和「相册只保留一份」两条硬要求。

## 7. 原型与真实实现的对应关系

| 原型里的做法 | 真实实现 |
|---|---|
| `localStorage` 存 `{tags, records}` JSON | Room + SQLite 四张表 |
| `records[].saved` 布尔 | `save_state` 四态 + `save_ops` 日志 |
| `addTag` / `toggleTag` 操作内存数组 | `INSERT INTO tags` + `record_tags` 事务，唯一约束保证标签不重复 |
| `saveToAlbum()` 改文案并禁用按钮 | 条件更新 + MediaStore 去重查询 + 本地文件删除 |
| 首页记录列表 `renderRecords()` | Room `Flow<List<RecordWithTags>>` 驱动列表 |
| 完成页标签 chips | 同一张 `tags` 表的查询与关联写入 |

原型没有实现的部分：真实文件写入、MediaStore 查询、跨进程并发、失败重试、Migration。这些留给实验 B/C/D/G 验证。

## 8. 待决问题

1. **时间戳解析规则**：匹配只依据文件名里的时间戳，`VID_` 前缀与 `.mp4` / `.WAV` 扩展名都要剥掉。需要拿到手机上 2–3 个真实文件名，确定分隔符、是否带秒、是否有时区或序号后缀，再定正则。
2. **同一时间段多条候选**：时间戳接近时出现多条内录，是按匹配度取最高，还是强制用户确认？
3. **失败后的按钮**：当前设计是失败可重试、成功后锁死。若产品要求「点过一次就锁死，失败也不再给点」，需把 `failed` 也设为终态并给手动恢复入口。
4. **相册去重的键**：只按 `DISPLAY_NAME` 还是叠加文件哈希 / 时长？重名文件是否允许共存。
5. **`save_ops` 保留期**：长期累积会膨胀，需要定清理策略（保留最近 N 条或按时间归档）。
