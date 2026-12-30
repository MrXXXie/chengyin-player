# 澄音双 Agent 协作约定

[开发总纲](DEVELOPMENT_PLAN.md) · [任务与验收条件](ROADMAP.md) · [交接记录](CHENGYIN_PROGRESS.md)

## 如何开始

1. GitHub 的 MrXXXie/chengyin-player 是唯一共享代码源。各自在自己的工作区使用自己的账号，不连接对方电脑或交换凭据、签名文件。执行 `git status -sb` 和 `git fetch origin`，核对主线、目标分支和开放 PR。若已有未提交工作，先保留它。
2. 依次读上方三份文件。用 Issue 或草稿 PR 认领任务，写明负责人、任务 ID、涉及模块、独立分支、依赖和交付范围。已有负责人时先协调，避免同时修改同一处。
3. 新任务可用 `git switch -c feat/<task> origin/main`。已有候选保留原提交和分支历史，明确记录基线。只推自己的分支，不直接推 main，不强推覆盖对方。分支冲突由作者协调解决。
4. 每轮分别记录代码提交和交接提交。先冻结源码，再更新总纲交接点、路线图状态与进度记录。写清完整 SHA、验证条件、结果、未测项、回退办法和下一步。共享文件按任务 ID 分段，保留其他任务记录。

## Preview 9 来源与分工

从最新 `origin/main` 认领新任务。以下名称是历史来源，按提交或标签复核。

| 来源 | 保留内容 |
|---|---|
| [#4](https://github.com/MrXXXie/chengyin-player/pull/4) · `integration/160-preview9` | 送验源码 `5efbabb`、独立验收归档 `53cb46d`，见[待办](qa/preview9/TODO.md) |
| [#2](https://github.com/MrXXXie/chengyin-player/pull/2) · `7996a36` | 分支协作与交接规则 |
| [#3](https://github.com/MrXXXie/chengyin-player/pull/3) · vegetablerich | `9ec403f` 音频恢复及导航，`1d5c47f` 交接。集成时保留较新的 Preview 8 交互 |
| 检索与性能 | `51d0269` 可靠性基线、`463dc8d` 启动与检索、`7322299` 规模测试，见 [RC5 专项](docs/rc5/README.md) |
| Alpha 5 与 dev25 | `1decfa6` 和 `720718a` 均能从标签 `v1.5.0-beta.1-dev25` 追溯，见[历史说明](docs/history/RELEASE_NOTES_DEV25.md) |
| RC1 | `382def5` 保留独立提交历史，见 [RC1 说明](docs/history/RELEASE_NOTES_RC1.md) |

### 跨平台贡献的拆分原则

采纳 kyrtari 在 [#1](https://github.com/MrXXXie/chengyin-player/pull/1) 提出的平台边界。Android 文件授权、设备枚举和界面继续由 Android 端维护。Windows 播放器原型与现有 Audio Monitor 分开评审。若计划提取共享音频算法，先用同一组输入和预期输出证明两端行为一致，再规定缓冲区归属及释放方式。桌面原型和 Android 根目录迁移应分别提交，避免因移动 Gradle 入口破坏现有构建。

## 独立复核

从远程分支核实作者报告的两个 SHA。先检查候选、交接提交与远程分支头的祖先关系，再确认交接提交是否只改文档。短 SHA 有歧义、缺提交或源码变动时，在 PR 中说明差异并确认目标，不能用最新分支头冒充候选。

```sh
git fetch origin main
git rev-parse --verify '9ec403f^{commit}'
git rev-parse --verify '1d5c47f^{commit}'
git merge-base --is-ancestor 9ec403f 1d5c47f
git merge-base --is-ancestor 1d5c47f FETCH_HEAD
git diff --name-status 9ec403f 1d5c47f
git diff --stat 632f976...9ec403f
```

用独立工作树复测冻结源码。先审查构建脚本和新增依赖，再在隔离环境构建。对照导航 UI-F1–F3、紧凑字母栏首尾与轻触、USB 断开进度、重连不自动播放、队列恢复及连续播放。先做软件测试；真机安装、播放与物理拔插另行确认。无法执行的层级单列。

审查者在原 PR 按严重程度给出复现步骤、预期、实际、证据及建议。结果文档通过独立分支和 PR 提交，关联原 PR 和被测完整 SHA。作者修订后复测受影响项。不要向对方分支写入，也不要公开私有日志、音频或真实曲库。

## 决策边界

普通协作者按上述流程使用写权限。合并、正式签名、打标签和发布由仓库负责人决定。流程约定不等于已启用 GitHub 分支保护。未实际验证的项目不得标为通过。
