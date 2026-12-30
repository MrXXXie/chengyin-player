# 澄音仓库开发指令

1. 接手开发、修复或独立验收前，必须先读根目录 [DEVELOPMENT_PLAN.md](DEVELOPMENT_PLAN.md)，从“当前交接点”确认阶段和任务 ID。再读 [ROADMAP.md](ROADMAP.md) 对应断言和 [CHENGYIN_PROGRESS.md](CHENGYIN_PROGRESS.md) 的相关证据。
2. 遵守[双 Agent 协作约定](CONTRIBUTING.md)，先抓取远端更新并核对认领情况。使用独立分支和 PR 交叉审查，不直接推送 main。核对最新提交、分支与工作区，保护现有修改。历史计划和旧候选不能替代当前源码。若本次用户另有优先事项，记录调整及影响。
3. 按任务分开记录实现、构建、软件、模拟器、真机及物理证据。只勾选验收通过的断言。交接前同步计划顶部、路线图和进度台账，写明下一步。
4. 不上传私有测试数据、密钥和原始音乐。不得静默降低音质。发布前检查 [发布清单](docs/RELEASE_CHECKLIST.md)，不得把 QA 包当成正式升级包。
