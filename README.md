# CampusFlow

学校里的通知经常散落在 QQ, 微信和钉钉里, 重要时间和材料要求很容易被后续消息盖住. CampusFlow 是一个 Android 校园通知整理工具, 负责把这些内容转成带截止时间, 所需材料和办理动作的待办事项.

主要功能都在手机端完成. Android 客户端可以直接调用 OpenAI 兼容接口, 任务和原始采集内容保存在本机. 需要账号和同步能力时, 也可以启用仓库中的 FastAPI 服务.

<p align="center">
  <img src="docs/images/home.webp" width="30%" alt="今日任务">
  <img src="docs/images/sources.webp" width="30%" alt="消息来源">
  <img src="docs/images/settings.webp" width="30%" alt="模型设置">
</p>

## 已实现

- 从 Android 系统通知接收 QQ, 微信和钉钉消息, 只有白名单中的会话会进入后续处理.
- 用户打开聊天页面后, 可用无障碍读取和屏幕 OCR 补采当前可见内容.
- Android 端可直连 OpenAI 兼容接口, 从 `/v1/models` 获取模型列表并提取任务.
- 模型会整理消息中的标题, 截止时间, 所需材料和办理动作, 再写入本地任务列表.
- Room 负责保存来源, 采集事件和任务. 采集正文, API Key 与登录令牌使用 Android Keystore 管理的密钥加密.
- 可选服务端提供 FastAPI 接口, PostgreSQL 数据库, Alembic 迁移, Worker, Caddy 和 OpenAPI 合约.

## 数据流

```text
Android 通知 ----> 应用白名单 ----> 加密事件 ----> LLM 提取 ----> 本地任务
                       ^                              |
可见聊天页面 -> 无障碍 / OCR ------------------------+
```

通知是默认入口. 无障碍和 OCR 不会后台读取聊天软件数据库, 只在用户授权并主动进入对应页面时补充当前可见内容.

## 技术栈

| 部分 | 主要技术 |
| --- | --- |
| Android | Kotlin, Jetpack Compose, Room, WorkManager, Retrofit, ML Kit |
| Agent | OpenAI 兼容 Chat Completions, 本地任务提取与重试队列 |
| Backend | Python 3.12, FastAPI, SQLAlchemy, PostgreSQL, Alembic, LangGraph |
| Contract | OpenAPI 3.1, OpenAPI Generator |
| Test | JUnit, Robolectric, MockWebServer, Pytest, Testcontainers |

## 目录

```text
android/       Android 客户端
backend/       API, Worker 和数据库迁移
contracts/     Android 与服务端共用的 OpenAPI 合约
testdata/      通知, 可见聊天和 Agent 流程测试数据
docs/          设计记录与真机截图
```

## 构建 Android 客户端

环境要求:

- JDK 17
- Android SDK 35
- Android 10 或更高版本的测试设备

Windows:

```powershell
cd android
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug
```

macOS 或 Linux:

```bash
cd android
./gradlew :app:testDebugUnitTest :app:assembleDebug
```

默认 APK 路径为 `android/app/build/outputs/apk/debug/app-debug.apk`.

如果不希望构建产物放在项目目录, 可以设置 `CAMPUSFLOW_BUILD_DIR` 指向外部目录.

## 可选服务端

服务端不是手机本地 Agent 的前置条件. 需要账号同步或集中处理时, 先复制环境变量示例并替换其中的占位密钥:

```powershell
Copy-Item .env.example .env
docker compose up --build
```

`CAMPUSFLOW_DOMAIN` 需要填写能够签发 HTTPS 证书的域名. 不要在生产环境继续使用示例密钥.

## 测试

Android 单元测试:

```powershell
cd android
.\gradlew.bat :app:testDebugUnitTest
```

服务端测试:

服务端测试使用 Testcontainers, 运行前需要启动 Docker.

```powershell
cd backend
python -m pip install -e ".[dev]"
python -m pytest
```

## 当前限制

- 普通 Android 应用无法读取 QQ, 微信或钉钉的内部消息数据库. 当聊天软件没有产生系统通知时, CampusFlow 只能等用户打开会话后再通过无障碍或 OCR 补采可见内容.
- 会话白名单目前主要依赖通知标题以及系统公开的 `shortcut_id`, `locus_id` 和 `notification_tag`. QQ 群号和 QQ 号通常不会直接出现在通知元数据中, 因此不能保证仅凭号码完成匹配.
- 聊天软件升级后可能调整通知格式或页面结构, 对应适配器需要重新验证.
- 当前版本是个人项目原型, 尚未发布到应用商店.
