---
name: read-video
description: >-
  Read and analyze local video / screen recordings (mp4/mov/webm) for UI bugs,
  page transitions, and flow walkthroughs. Use when the user attaches or @-mentions
  a video file, asks to watch/analyze a recording, or describes issues only visible
  in motion (page slide, flicker, jump). Prefer media-context MCP when enabled;
  otherwise extract frames with the bundled OpenCV script and Read the images.
---

# Read Video（本地录屏 / UI 视频）

文本 `Read` 工具不能直接打开 mp4（Cursor / DSH 同理）。本 skill 把视频变成可看的帧序列，再继续改代码。

## 优先顺序（以当前会话实际工具列表为准）

1. **MCP `media-context`（若当前环境已配置）**
   - 工具：`analyze_media`、`check_media_deps`
   - UI 录屏推荐：`mode=filmstrip` 或 `mode=frames`，`detail=high`，`format=png`

2. **Skill `video-understand`（若当前环境已安装）**
   - 有 `GEMINI_API_KEY` / `OPENROUTER_API_KEY` 时走完整视频理解
   - 否则可走 ffmpeg 抽帧（需本机 ffmpeg）

3. **本 skill 本地抽帧（无 API、立即可用，首选保底）**

抽帧脚本就在本 SKILL.md 同目录的 `scripts/extract-frames.py`，**不要拼 `$HOME/.cursor/...` 用户目录路径**。在仓库根目录执行（单行命令）：

```bash
python .cursor/skills/read-video/scripts/extract-frames.py -i "<video-path>" -o "<out-dir>" --max-frames 12 --scene
```

（DSH 环境若已通过同步脚本生成 `.dsh/skills`，则对应脚本路径为 `.dsh/skills/read-video/scripts/extract-frames.py`，内容相同。）

然后对输出的 `frame_*.jpg` 依次 `Read`（图片），按时间顺序描述切换/动效/文案。

## 分析要点（UI 录屏）

- 页面是否 **整页滑入/滑出**（navigateTo 动画）还是 **Tab 瞬间切换**（switchTab 无动画）
- 顶栏、返回键、底栏 Tab 是否在切换中闪动或错位
- 用户指出的问题帧：前后对比说清「从哪到哪」

## 禁止

- 不要声称「已看完视频」却只读了路径、没读任何帧图
- 不要用 Playwright / 第三方浏览器 MCP 代替看录屏
