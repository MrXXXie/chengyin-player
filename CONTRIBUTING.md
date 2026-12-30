# 澄音双 Agent 协作约定

[开发总纲](DEVELOPMENT_PLAN.md) · [任务与验收条件](ROADMAP.md) · [交接记录](CHENGYIN_PROGRESS.md)

## 如何开始

1. GitHub 的 MrXXXie/chengyin-player 是唯一共享代码源。各自在自己的工作区使用自己的账号，不连接对方电脑或交换凭据、签名文件。执行 `git status -sb` 和 `git fetch origin`，核对主线、目标分支和开放 PR。若已有未提交工作，先保留它。
2. 依次读上方三份文件。用 Issue 或草稿 PR 认领任务，写明负责人、任务 ID、涉及模块、独立分支、依赖和交付范围。已有负责人时先协调，避免同时修改同一处。
3. 新任务可用 `git switch -c feat/<task> origin/main`。已有候选保留原提交和分支历史，明确记录基线。只推自己的分支，不直接推 main，不强推覆盖对方。分支冲突由作者协调解决。
4. 每轮分别记录代码提交和交接提交。先冻结源码，再更新总纲交接点、路线图状态与进度记录。写清完整 SHA、验证条件、结果、未测项、回退办法和下一步。共享文件按任务 ID 分段，保留其他任务记录。

## 当前分工

| 负责人 | 分支或任务 | 约束 |
|---|---|---|
| vegetablerich | `fix/rc5-audio-reliability` | 提交导航和音频可靠性候选，附交接记录，开 PR 请求独立审查 |
| MrXXXie 侧 | `docs/agent-coordination`，后续 `review/rc5-audio-reliability` | 维护协作流程、核对候选、复测并反馈。暂不重复修改 USB 引擎、断开恢复或曲库导航 |

## 独立复核

从远程分支核实作者报告的两个 SHA。先检查候选、交接提交与远程分支头的祖先关系，再确认交接提交是否只改文档。短 SHA 有歧义、缺提交或源码变动时，在 PR 中说明差异并确认目标，不能用最新分支头冒充候选。

```sh
git fetch origin fix/rc5-audio-reliability
git rev-parse --verify '9ec403f^{commit}'
git rev-parse --verify '1d5c47f^{commit}'
git merge-base --is-ancestor 9ec403f 1d5c47f
git merge-base --is-ancestor 1d5c47f FETCH_HEAD
git diff --name-status 9ec403f 1d5c47f
git diff --stat origin/main...9ec403f
```

用独立工作树复测冻结源码。先审查构建脚本和新增依赖，再在隔离环境构建。对照导航 UI-F1–F3、紧凑字母栏首尾与轻触、USB 断开进度、重连不自动播放、队列恢复及连续播放。先做软件测试；真机安装、播放与物理拔插另行确认。无法执行的层级单列。

审查者在原 PR 按严重程度给出复现步骤、预期、实际、证据及建议。结果文档通过独立分支和 PR 提交，关联原 PR 和被测完整 SHA。作者修订后复测受影响项。不要向对方分支写入，也不要公开私有日志、音频或真实曲库。

## 决策边界

普通协作者按上述流程使用写权限。合并、正式签名、打标签和发布由仓库负责人决定。流程约定不等于已启用 GitHub 分支保护。未实际验证的项目不得标为通过。
