# 沙发精读 Sofa Reading

给 TCL 安卓电视（Android 11 / 32 位 armeabi-v7a）做的原生精读 App。
左侧原文、右侧本地 AI 拆解，遥控器上下键跳句。

## 交互

| 按键 | 作用 |
|---|---|
| ↑ / ↓ | 上一句 / 下一句（段尾自动进下一段） |
| ← / → | 切换右侧 翻译 / 拆解 / 扩展 |
| OK | 朗读当前句 |
| 长按 OK | 标记难句 |
| 返回 | 回书架 |

进度自动保存，打开直接继续上次那一句。

## AI

- 调用 Mac 上 Ollama 的 `/api/chat` 流式接口，每句一次，带段落上下文
- 地址和模型是打包默认值，改 `Config.java` 两行重新打包即可，App 内不用设置
- 生成结果缓存在电视本地 SQLite；当前句生成完自动预取下一句
- 快速跳句时自动取消旧请求，只生成停留的那句

## 文章

第一版把 3 篇已下载的精读文章打包在 `app/src/main/assets/articles.json`
（由 Obsidian 笔记解析：段落 + 句子切分）。后续版本从 Mac 同步 Obsidian 文件夹。

## 编译

本地（需要 JDK 17 + Android SDK 34）：

```bash
./gradlew assembleDebug
# APK: app/build/outputs/apk/debug/app-debug.apk
```

GitHub Actions：push 到 main 自动编译，APK 在 Actions 的 Artifacts 里下载。
工作流文件在 `.github/workflows/build.yml`。
